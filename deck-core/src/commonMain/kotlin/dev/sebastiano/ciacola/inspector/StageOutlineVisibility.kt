package dev.sebastiano.ciacola.inspector

import dev.sebastiano.ciacola.document.NodeSpec

/**
 * Studio draws a node's outline in the "not visible now" style when the node's alpha at the
 * playhead is at or below this value: the node has not entered yet, or it has fully exited.
 */
const val STAGE_NOT_VISIBLE_ALPHA: Float = 0.01f

/** How Studio draws a node outline on the stage. The outline always stays on the node's rest frame. */
enum class StageOutlineStyle {
    /** The node draws something at the playhead. */
    Visible,

    /** The node draws nothing at the playhead, so its outline frames empty stage. */
    NotVisibleNow,
}

/** The outline style for a node whose alpha at the playhead is [alpha]. */
fun stageOutlineStyleFor(alpha: Float): StageOutlineStyle =
    if (alpha <= STAGE_NOT_VISIBLE_ALPHA) StageOutlineStyle.NotVisibleNow else StageOutlineStyle.Visible

/**
 * The alpha that [elementId] shows at the playhead: its own live alpha times the alpha that each id
 * in [ancestorIds] applies to its children ([StageInspectionRegistry.contentAlphaOf]). An ancestor
 * that fades out hides its children too. Ids that are not registered count as fully opaque.
 *
 * Call it from a draw scope: the live alpha providers read animation state, so a draw-scope read
 * redraws the outline during playback without recomposing.
 */
fun StageInspectionRegistry.visibleAlphaOf(elementId: String, ancestorIds: List<String> = emptyList()): Float {
    var alpha = effectiveAlphaOf(elementId)
    for (id in ancestorIds) {
        if (alpha <= 0f) break
        alpha *= contentAlphaOf(id)
    }
    return alpha.coerceIn(0f, 1f)
}

/**
 * The ids of the nodes that contain [nodeId] in [nodes], outermost first, or an empty list.
 *
 * A loupe is included. [visibleAlphaOf] reads its content alpha, which is the loupe's opacity and
 * not its lens: a child of a loupe whose entrance has not played yet still draws, but a child of a
 * loupe at opacity 0 does not.
 */
fun stageAncestorIdsOf(nodes: List<NodeSpec>, nodeId: String): List<String> {
    fun walk(level: List<NodeSpec>, path: List<String>): List<String>? {
        for (node in level) {
            if (node.id == nodeId) return path
            if (node.children.isNotEmpty()) {
                walk(node.children, path + node.id)?.let { return it }
            }
        }
        return null
    }
    return walk(nodes, emptyList()).orEmpty()
}
