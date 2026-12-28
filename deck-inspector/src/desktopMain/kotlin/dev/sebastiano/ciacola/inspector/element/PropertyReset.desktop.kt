package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionPathEnds
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** The key path that this property has on [target]. */
internal fun GridProperty.keyPathOn(target: EditTarget): List<String> = keyPathFor?.invoke(target) ?: keyPath

/**
 * Whether Reset can do something. A property with a default can always go back to it. One without a
 * default ([GridProperty.resetAtBase] is false) can only lose what the changes of a later build set.
 */
internal fun GridProperty.canReset(controller: DocumentElementInspectorController, targets: List<EditTarget>): Boolean {
    if (resetAtBase) return true
    if (controller.activeBeat == 0) return false
    val onlyBeat = controller.activeBeat.takeUnless { controller.editAllBuilds }
    return targets.any { isSetByAChange(it.base, keyPathOn(it), onlyBeat) }
}

/** Resets this property on [targets], and on no other selected element, in one undo step. */
internal fun GridProperty.resetOn(controller: DocumentElementInspectorController, targets: List<EditTarget>): Boolean {
    val undoLabel = "Reset $label"
    reset?.let { return it(controller, undoLabel, targets.map(EditTarget::id)) }
    val keyPaths = targets.associate { it.id to keyPathOn(it) }
    return if (resetAtBase) controller.resetValues(undoLabel, keyPaths) else controller.removeChangesOf(undoLabel, keyPaths)
}

/**
 * Resets the value at the key path of each node in [keyPaths], by its id, to its default, in one undo
 * step: on this build, or on the element and every build with **All builds**.
 */
internal fun DocumentElementInspectorController.resetValues(label: String, keyPaths: Map<String, List<String>>): Boolean {
    val card = defaultCodeCard()
    return editNodesForReset(label, keyPaths) { node, at, keyPath, anchorBeats ->
        val ofCodeSurface = keyPath.take(2) == CODE_SURFACE
        val onlyBeat = at.beat.takeUnless { at.allBuilds }
        if (ofCodeSurface && hasStoredCodeCard(node, onlyBeat)) {
            return@editNodesForReset resetCodeCardValue(
                node, card, onlyBeat, keyPath.last(), anchorBeats,
                keepCard = hasReturnCodeSurface(store.document, at.slideId, node.id),
            )
        }
        val reset = when {
            !isPatchCompatible(node, keyPath.take(1)) -> node
            at.allBuilds -> JsonMergePatch.applyToAllBeats(node, JsonMergePatch.nestedPatch(keyPath, JsonNull), anchorBeats)
            else -> withLaterFills(node, resetOnBuild(node, at.beat, keyPath, anchorBeats), at.beat)
        }
        if (ofCodeSurface) withoutEmptyCodeSurface(node, reset, onlyBeat ?: 0, keyPath, anchorBeats) else reset
    }
}

/**
 * [reset], the code [node] after a Reset of [keyPath] on [beat], without a surface when no value is left
 * in it. Code without a surface draws the default card, but code with an empty one draws no card.
 */
private fun withoutEmptyCodeSurface(node: NodeSpec, reset: NodeSpec, beat: Int, keyPath: List<String>, anchorBeats: Set<Int>): NodeSpec {
    // The Reset changed nothing: a surface that is empty already stays, as the deck has it.
    if (reset == node) return node
    if (beat == 0) {
        val code = reset.code ?: return reset
        return if (code.surface == SurfaceSpec()) reset.copy(code = code.copy(surface = null)) else reset
    }
    fun surfaceHere(spec: NodeSpec) = JsonMergePatch.resolveNodeAtBeat(spec, beat).code?.surface
    if (surfaceHere(reset) != SurfaceSpec()) return reset
    // Without the value in its changes, the build shows the default card again if the build before it does.
    val removed = JsonMergePatch.removeFromChanges(node, keyPath, beat, anchorBeats)
    return if (surfaceHere(removed) == null) removed else JsonMergePatch.resetAtBeat(node, beat, CODE_SURFACE, anchorBeats)
}

/**
 * Removes the key path of each node in [keyPaths], by its id, from the changes of this build, or of
 * every build after the first with **All builds**, in one undo step. The value of the element itself stays, so the
 * element shows again what it showed before those changes.
 */
internal fun DocumentElementInspectorController.removeChangesOf(label: String, keyPaths: Map<String, List<String>>): Boolean {
    if (activeBeat == 0) return false
    return editNodesForReset(label, keyPaths) { node, at, keyPath, anchorBeats ->
        val onlyBeat = at.beat.takeUnless { at.allBuilds }
        if (isSetByAChange(node, keyPath, onlyBeat)) withoutChangesOf(node, keyPath, onlyBeat, anchorBeats) else node
    }
}

private fun DocumentElementInspectorController.editNodesForReset(
    label: String,
    keyPaths: Map<String, List<String>>,
    edit: (node: NodeSpec, at: NodeEditTarget, keyPath: List<String>, anchorBeats: Set<Int>) -> NodeSpec,
): Boolean {
    if (keyPaths.isEmpty()) return false
    val at = nodeEditTarget(keyPaths.keys.toList()) ?: return false
    return applyMutation(label, useActiveGesture = false) { doc ->
        val slide = doc.slides.firstOrNull { it.id == at.slideId }
        keyPaths.entries.fold(doc) { acc, (id, keyPath) ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            val edited = DocumentThemeResolver.updateNodeInSlide(acc, at.slideId, id) { edit(it, at, keyPath, anchorBeats) }
            growFrameAfterTextEdit(acc, edited, at.slideId, id, at.beat, at.allBuilds, JsonMergePatch.nestedPatch(keyPath, JsonNull))
        }
    }
}

/**
 * Resets [keyPath] of [node] on build [beat] only. A build that does not set it, and shows its default
 * already, gets no change. When several changes on the build set it, it is reset in all of them.
 */
internal fun resetOnBuild(node: NodeSpec, beat: Int, keyPath: List<String>, anchorBeats: Set<Int>): NodeSpec {
    if (beat > 0 && !isKeyPatchedAtBeat(node, beat, keyPath)) {
        // Resetting a value inside an object that is not there would add the object, empty.
        val shown = jsonPathValue(JsonMergePatch.resolveNodeJsonAtBeat(node, beat), keyPath)
        if (shown == null || shown is JsonNull) return node
        return JsonMergePatch.resetAtBeat(node, beat, keyPath, anchorBeats).takeUnless { showsTheSame(node, it, beat) } ?: node
    }
    val reset = JsonMergePatch.resetAtBeat(node, beat, keyPath, anchorBeats)
    if (beat == 0 || !isKeyPatchedAtBeat(reset, beat, keyPath)) return reset
    // The reset goes to the last change of the build. An earlier one still sets the value.
    return resetOnBuild(JsonMergePatch.removeFromChanges(node, keyPath, beat, anchorBeats), beat, keyPath, anchorBeats)
}

/** The builds whose changes a Reset takes away: [onlyBeat], or all but the first, where a change is how the element starts. */
private fun NodeSpec.beatsToReset(onlyBeat: Int?): List<Int> =
    if (onlyBeat != null) listOf(onlyBeat) else builds.map(Build::beat).filter { it > 0 }.distinct()

/** Whether a `change` of [node] sets [keyPath] on [onlyBeat], or on any build after the first when it is `null`. */
private fun isSetByAChange(node: NodeSpec, keyPath: List<String>, onlyBeat: Int?): Boolean =
    node.beatsToReset(onlyBeat).any { isKeyPatchedAtBeat(node, it, keyPath) }

/**
 * [node] without [keyPath] in its changes on [onlyBeat], or on every build after the first when it is `null`.
 *
 * An element that its container aligns has no X and Y until a build moves it, and that build then sets
 * both. With only one of them left, the other would be 0. So a reset of one takes both away, and the
 * container aligns the element again.
 */
private fun withoutChangesOf(node: NodeSpec, keyPath: List<String>, onlyBeat: Int?, anchorBeats: Set<Int>): NodeSpec {
    val before = JsonMergePatch.resolveNodeAtBeat(node, (onlyBeat ?: 1) - 1)
    fun NodeSpec.without(path: List<String>) =
        beatsToReset(onlyBeat).fold(this) { acc, beat -> JsonMergePatch.removeFromChanges(acc, path, beat, anchorBeats) }
    if (keyPath !in POSITION_KEY_PATHS || before.frame.explicitPosition != null) return node.without(keyPath)
    val aligned = POSITION_KEY_PATHS.fold(node) { acc, path -> acc.without(path) }
    return if (onlyBeat == null) aligned else withWholePositionsAfter(node, aligned, onlyBeat)
}

/**
 * [edited] with both X and Y in each change after [beat] that now has only one of them. Such a change
 * took the other one from [beat], and keeps the place it had in [original], also when a second change
 * on its step moves the element on.
 */
private fun withWholePositionsAfter(original: NodeSpec, edited: NodeSpec, beat: Int): NodeSpec {
    // The edit changes no build after [beat], so the same change is at the same position in both.
    val before = original.changesAfter(beat)
    val whole = edited.changesAfter(beat).foldIndexed(edited) { position, acc, index ->
        val change = acc.builds[index] as Build.Change
        val now = JsonMergePatch.resolveNodeAfterBuild(acc, index).frame
        val was = JsonMergePatch.resolveNodeAfterBuild(original, before[position]).frame
        val (axis, value) = when {
            now.explicitPosition == null -> return@foldIndexed acc
            now?.x == null -> "x" to was?.x
            now.y == null -> "y" to was?.y
            else -> return@foldIndexed acc
        }
        if (value == null) return@foldIndexed acc
        val set = JsonMergePatch.composeSetPatch(change.set, JsonMergePatch.nestedPatch(listOf("frame", axis), JsonPrimitive(value)))
        acc.copy(builds = acc.builds.toMutableList().also { it[index] = change.copy(set = set) })
    }
    return if (whole === edited) edited else MotionPathEnds.follow(edited, whole)
}

private val POSITION_KEY_PATHS = listOf(listOf("frame", "x"), listOf("frame", "y"))
