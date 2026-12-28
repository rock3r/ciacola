package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The document change that [DocumentElementInspectorController.applyPatchesToNodes] makes, without
 * making it: [prepare], then each patch on its node at the active build (or [at]). `null` when there
 * is nothing to patch, so a caller can fold the change into an edit of its own, in one undo step.
 *
 * A patch that makes the text need more room also grows the frame, as typing does.
 */
fun DocumentElementInspectorController.patchNodesTransform(
    patches: Map<String, JsonObject>,
    at: NodeEditTarget? = null,
    prepare: (DeckDocument) -> DeckDocument = { it },
): ((DeckDocument) -> DeckDocument)? {
    if (patches.isEmpty()) return null
    val slideId = at?.slideId ?: activeSlide()?.id ?: return null
    val beat = at?.beat ?: activeBeat
    val allBuilds = at?.allBuilds ?: (editAllBuilds && beat > 0)
    return { doc ->
        val slide = doc.slides.firstOrNull { it.id == slideId }
        val card by lazy { defaultCodeCard(slideId, doc) }
        patches.entries.fold(prepare(doc)) { acc, (id, patch) ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            var stored: NodeSpec? = null
            val patched = DocumentThemeResolver.updateNodeInSlide(acc, slideId, id) { node ->
                // One value in the surface of code would hide the rest of its default card, so the card is stored first.
                val start = if (editsCodeSurface(patch)) withStoredCodeCard(node, card, beat.takeUnless { allBuilds }, anchorBeats) else node
                val patchedNode = when {
                    !isPatchCompatible(node, patch.keys) -> node
                    allBuilds -> JsonMergePatch.applyToAllBeats(start, patch, anchorBeats)
                    beat == 0 -> JsonMergePatch.applyEditAtBeat(start, beat, patch, anchorBeats)
                    else -> JsonMergePatch.applyEditAtBeat(start, beat, patch, anchorBeats).takeUnless { showsTheSame(start, it, beat) } ?: start
                }
                val edited = if (allBuilds) patchedNode else withLaterFills(start, patchedNode, beat)
                if (start !== node && drawsTheSameCard(node, edited, card)) return@updateNodeInSlide node
                if (start !== node) stored = start
                edited
            }
            val grown = growFrameAfterTextEdit(acc, patched, slideId, id, beat, allBuilds, patch)
            stored?.let { withReturnCodeSurfaces(acc, grown, slideId, it, (jsonPathValue(patch, CODE_SURFACE) as JsonObject).keys) } ?: grown
        }
    }
}

/**
 * Whether [edited] shows the same as [node] on build [beat]. Such an edit (picking the value a row
 * already shows) must not add a change to the build. The caller then keeps [node] as it is, so a
 * change that sets the same value as the base stays.
 */
internal fun showsTheSame(node: NodeSpec, edited: NodeSpec, beat: Int): Boolean {
    fun shown(spec: NodeSpec) = JsonMergePatch.resolveNodeAtBeat(spec, beat).copy(builds = emptyList())
    return try {
        shown(edited) == shown(node)
    } catch (_: IllegalArgumentException) {
        false // A patch that does not decode: the store refuses the edit and says why.
    }
}

/**
 * Where a choice row writes [picked]: the nodes [ids], by default those [applyPatchAtCurrentBeat]
 * edits. With `This build` on a later build, it leaves out the nodes that already show [picked].
 *
 * [patchNodesTransform] skips a patch that changes nothing, but it cannot know the default a row
 * shows for a value the deck leaves out. [shown] reads that: what the row shows for a node.
 */
internal fun <T> DocumentElementInspectorController.choiceTarget(
    picked: T,
    ids: List<String> = targetsFor(null),
    shown: (NodeSpec) -> T?,
): NodeEditTarget? {
    if (editAllBuilds || activeBeat == 0) return nodeEditTarget(ids)
    val slide = activeSlide() ?: return null
    return nodeEditTarget(
        ids.filter { id ->
            val node = DocumentThemeResolver.findNode(slide.nodes, id) ?: return@filter false
            shown(JsonMergePatch.resolveNodeAtBeat(node, activeBeat)) != picked
        },
    )
}

private val SURFACE_KINDS = setOf(NodeKind.Text, NodeKind.Code, NodeKind.Stack, NodeKind.Row, NodeKind.Column)

/** The kind of an element that can have a surface, or `null`. The surface is stored under this kind's payload key. */
internal val NodeSpec.surfaceKind: NodeKind? get() = kind?.takeIf { it in SURFACE_KINDS }

/** Sets the surface fill of every selected element that can have one, or clears it with `null`. One undo step. */
internal fun DocumentElementInspectorController.setSurfaceFill(color: String?, useActiveGesture: Boolean = false): Boolean {
    // Clear on an element without a surface must not add an empty one to this build.
    val card = defaultCodeCard()
    val at = choiceTarget<Any?>(color) { node -> shownSurfaceOf(node, card)?.fill.let { (it as? Fill.Solid)?.color ?: it } } ?: return false
    val nodes = activeSlide()?.nodes ?: return false
    val value = color?.let(::JsonPrimitive) ?: JsonNull
    // Each kind stores its surface under its own key, so each element gets a patch of its own.
    val patches = at.nodeIds.mapNotNull { id ->
        DocumentThemeResolver.findNode(nodes, id)?.surfaceKind?.let { id to JsonMergePatch.nestedPatch(listOf(it.payloadKey, "surface", "fill"), value) }
    }.toMap()
    return applyPatchesToNodes("Edit surface fill", patches, useActiveGesture, at)
}

/**
 * Resets the surface value [key] of each node in [nodeIds] that can have a surface, in one undo step:
 * on this build, or on every build with **All builds**.
 */
internal fun DocumentElementInspectorController.resetSurfaceValue(
    label: String,
    key: String,
    nodeIds: List<String> = targetsFor(null),
): Boolean {
    val nodes = activeSlide()?.nodes ?: return false
    // Each kind stores its surface under its own key.
    val keyPaths = nodeIds.mapNotNull { id ->
        DocumentThemeResolver.findNode(nodes, id)?.surfaceKind?.let { id to listOf(it.payloadKey, "surface", key) }
    }.toMap()
    return resetValues(label, keyPaths)
}

/**
 * Multi-selection guard: a patch touching a payload key (`text`, `shape`, `specimen`, …) only
 * applies to nodes that already carry that payload, so mixed selections never gain a second payload.
 */
internal fun isPatchCompatible(node: NodeSpec, keys: Collection<String>): Boolean =
    keys.none { key -> key in PAYLOAD_KEYS && node.payloadKinds.none { it.payloadKey == key } }

private val PAYLOAD_KEYS: Set<String> = NodeKind.entries.mapTo(HashSet()) { it.payloadKey }
