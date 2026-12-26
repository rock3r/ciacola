package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionPathEnds
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.document.snapHalfUnit
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps.FrameDelta
import kotlin.math.round
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Moves one property of a node by an amount on every build. It also gets the beats that other nodes' builds refer to. */
private typealias NodeOffset = (node: NodeSpec, delta: Double, anchorBeats: Set<Int>) -> NodeSpec

/**
 * An arrow step or a label drag of [property] with **All builds** on a later build: the value moves by
 * the same amount on every build, as a stage nudge moves the position, so an animation of it stays. A
 * typed value is another edit: it is the same on every build.
 *
 * It keeps the elements, the slide, the build and the stage's bounds from when the step or the drag
 * started. Each build keeps to the limits of the property by itself, and a drag always counts from the
 * document at its start, so a drag past a limit and back gives the start values again.
 */
internal class GridPropertyOffset private constructor(
    private val controller: DocumentElementInspectorController,
    private val property: GridProperty,
    private val at: NodeEditTarget,
    private val offsets: Map<String, NodeOffset>,
    /** The key path on each node, which tells whether its text can need a taller frame. */
    private val keyPaths: Map<String, List<String>>,
) {
    /** Moves the value by [delta] from the start, in one undo step or in the open gesture. */
    fun apply(delta: Double, useActiveGesture: Boolean): Boolean {
        if (offsets.isEmpty()) return false
        return controller.applyMutation(property.undoLabel, useActiveGesture) { doc -> offset(doc, delta) }
    }

    private fun offset(doc: DeckDocument, delta: Double): DeckDocument {
        val slide = doc.slides.firstOrNull { it.id == at.slideId }
        if (slide == null || delta == 0.0) return doc
        return offsets.entries.fold(doc) { acc, (id, offsetNode) ->
            val anchorBeats = JsonMergePatch.referencedNodeAnchorBeats(slide, id)
            var stored: NodeSpec? = null
            val edited = DocumentThemeResolver.updateNodeInSlide(acc, at.slideId, id) { node ->
                // The other values of the default card of code must stay, so the card is stored first.
                val ofCodeSurface = keyPaths.getValue(id).take(2) == CODE_SURFACE
                val start = if (ofCodeSurface) withStoredCodeCard(node, controller.defaultCodeCard(at.slideId, doc), null, anchorBeats) else node
                val offset = offsetNode(start, delta, anchorBeats).takeUnless { showsTheSameOnEachBuild(start, it) } ?: return@updateNodeInSlide node
                if (start !== node) stored = start
                offset
            }
            val patch = JsonMergePatch.nestedPatch(keyPaths.getValue(id), JsonPrimitive(delta))
            val grown = controller.growFrameAfterTextEdit(acc, edited, at.slideId, id, at.beat, allBuilds = true, patch)
            stored?.let { withReturnCodeSurfaces(acc, grown, at.slideId, it, setOf(keyPaths.getValue(id).last())) } ?: grown
        }
    }

    companion object {
        /** The offset of [property] on [targets], as the document has them now, or `null` when an edit goes to one build only. */
        fun of(controller: DocumentElementInspectorController, property: GridProperty, targets: List<EditTarget>): GridPropertyOffset? {
            // An element without a value (for example a line height of Auto) keeps none.
            val withValue = targets.filter { property.read(controller, it) != null }
            val at = controller.nodeEditTarget(withValue.map { it.id })?.takeIf { it.allBuilds } ?: return null
            val offsets = property.frameOffset?.let { frameOffsets(controller, withValue, it) }
                ?: withValue.associate { it.id to (property.offsetNode ?: valueOffset(controller, property)) }
            return GridPropertyOffset(controller, property, at, offsets, withValue.associate { it.id to property.keyPathOn(it) })
        }
    }
}

/** A step that ends on the same values (a small one that rounds away, or one at a limit) must not write them again. */
internal fun showsTheSameOnEachBuild(node: NodeSpec, edited: NodeSpec): Boolean {
    fun shown(spec: NodeSpec) = spec.eachBuildState().map { it.copy(builds = emptyList()) }
    return shown(node) == shown(edited)
}

/** Moves a value that [property] reads from the node on each build, and writes with one patch. */
private fun valueOffset(controller: DocumentElementInspectorController, property: GridProperty): NodeOffset = { node, delta, anchorBeats ->
    editEachBuild(node, anchorBeats) { was, now, _ ->
        fun read(shown: NodeSpec) = property.read(controller, EditTarget(node.id, node, shown))
        val old = read(was) ?: return@editEachBuild null
        val patch = property.patchFor(controller, property.range.offset(old, delta), EditTarget(node.id, node, was))
        if (!isPatchCompatible(now, patch.keys)) return@editEachBuild null
        val written = JsonMergePatch.applyEditAtBeat(now.copy(builds = emptyList()), 0, patch)
        // A build that takes the new value from the build before it needs no value of its own.
        patch.takeIf { read(written) != read(now) }
    }
}

/**
 * Moves or resizes the frame of each of [targets] by what [deltaOf] gives, as a nudge and a resize on
 * the stage do. A position goes only to the elements that a nudge can move, and not to one inside
 * another of them, which carries it along. A height goes only where the text is not a text box.
 */
private fun frameOffsets(
    controller: DocumentElementInspectorController,
    targets: List<EditTarget>,
    deltaOf: (Double) -> FrameDelta,
): Map<String, NodeOffset> {
    val ops = DocumentElementArrangeOps
    val slide = controller.activeSlide() ?: return emptyMap()
    val beat = controller.activeBeat
    val one = deltaOf(1.0)
    val changesHeight = one.dh != 0.0
    val movable = if (one.dx == 0.0 && one.dy == 0.0) {
        targets.map { it.id }.toSet()
    } else {
        ops.topMostIds(slide, targets.map { it.id }.filterTo(LinkedHashSet()) { ops.canMove(controller, it) })
    }
    val offsets = LinkedHashMap<String, NodeOffset>()
    for (target in targets) {
        val id = target.id
        if (id !in movable || (changesHeight && target.resolved.isTextBoxHere)) continue
        val parentOrigin = ops.parentContentStageOrigin(controller, id)
        // Measured now: during a drag the stage shows the moved element.
        val bounds = ops.nodeFrameBounds(controller, id)?.translate(-parentOrigin.x, -parentOrigin.y) ?: continue
        val space = ContainerSpace.of(slide, beat, id)
        offsets[id] = if (changesHeight && target.base.eachBuildState().any { it.isTextBoxHere }) {
            { node, delta, anchorBeats -> withAreaHeights(node, deltaOf(delta).dh, bounds.height.toDouble(), space::snap, anchorBeats) }
        } else {
            { node, delta, _ -> withFrameOffset(node, ops.offsetFrameAcrossAllBuilds(node, deltaOf(delta), bounds, beat, space::snap)) }
        }
    }
    return offsets
}

private val NodeSpec.isTextBoxHere: Boolean get() = text?.isTextBox == true

/**
 * [moved], the moved [node], with its motion paths ending on its frames: each build rounds its own
 * position, which can change how far a build moves. The move itself already does this for an element
 * that its container aligns on some build.
 */
private fun withFrameOffset(node: NodeSpec, moved: NodeSpec): NodeSpec {
    val aligned = node.frame.explicitPosition == null || node.eachBuildState().any { it.frame.explicitPosition == null }
    return if (aligned) moved else MotionPathEnds.follow(node, moved)
}

/** Changes the height by [delta] on each build where the text is an area. A text box is as high as its text. */
private fun withAreaHeights(
    node: NodeSpec,
    delta: Double,
    measured: Double,
    snap: (Double) -> Double,
    anchorBeats: Set<Int>,
): NodeSpec = editEachBuild(node, anchorBeats) { was, now, _ ->
    if (was.isTextBoxHere) return@editEachBuild null
    val height = snap((was.frame?.h ?: measured) + delta).coerceAtLeast(1.0)
    JsonMergePatch.nestedPatch(listOf("frame", "h"), JsonPrimitive(height)).takeIf { now.frame?.h != height }
}

/**
 * Turns [node] by [delta] on every build. A build that aligns to its motion path ends as much further
 * as it starts, without rounding to half degrees, and its angle to the path turns too. So the element
 * still follows the path, and still ends in the pose that the path gives it.
 *
 * [snap] rounds the new angle of the other builds, to half degrees by default.
 */
internal fun turnedOnEachBuild(node: NodeSpec, delta: Double, snap: (Double) -> Double = ::snapHalfUnit): NodeSpec {
    val changes = node.builds.indices.filter { node.builds[it] is Build.Change }.sortedBy { node.builds[it].beat }
    return changes.fold(node.copy(rotation = snap(node.rotation + delta))) { result, index ->
        val build = result.builds[index] as Build.Change
        val aligns = build.alignToPath && build.path != null
        val startTurn = JsonMergePatch.resolveNodeBeforeBuild(result, index).rotation - JsonMergePatch.resolveNodeBeforeBuild(node, index).rotation
        val was = JsonMergePatch.resolveNodeAfterBuild(node, index).rotation
        val end = if (aligns) roundToHundredths(was + startTurn) else snap(was + delta)
        val turned = build.copy(
            set = if ("rotation" in build.set) JsonObject(build.set + ("rotation" to JsonPrimitive(end))) else build.set,
            alignOffset = if (aligns) build.alignOffset?.let { roundToHundredths(it + startTurn) } else build.alignOffset,
        )
        result.copy(builds = result.builds.toMutableList().also { it[index] = turned })
    }
}

/**
 * [value] plus [delta], kept inside this range. A value that is outside it already (a scale of 0, for an
 * element that grows from nothing) can stay there or come closer, but it does not jump to the limit.
 */
internal fun ClosedFloatingPointRange<Double>.offset(value: Double, delta: Double): Double =
    // Six decimals: 0.1 + 0.2 must not store 0.30000000000000004.
    (round((value + delta) * 1e6) / 1e6).coerceIn(minOf(start, value), maxOf(endInclusive, value))

internal fun roundToHundredths(degrees: Double): Double = round(degrees * 100.0) / 100.0
