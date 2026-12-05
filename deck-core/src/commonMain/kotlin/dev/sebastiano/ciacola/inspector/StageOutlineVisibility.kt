package dev.sebastiano.ciacola.inspector

import dev.sebastiano.ciacola.document.NodeKind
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
 * The alpha that [elementId] shows at the playhead: its own live alpha times the live alpha of each
 * id in [ancestorIds]. An ancestor that fades out hides its children too. Ids that are not
 * registered count as fully opaque.
 *
 * Call it from a draw scope: the live alpha providers read animation state, so a draw-scope read
 * redraws the outline during playback without recomposing.
 */
fun StageInspectionRegistry.visibleAlphaOf(elementId: String, ancestorIds: List<String> = emptyList()): Float {
    var alpha = effectiveAlphaOf(elementId)
    for (id in ancestorIds) {
        if (alpha <= 0f) break
        alpha *= effectiveAlphaOf(id)
    }
    return alpha.coerceIn(0f, 1f)
}

/**
 * The ids of the nodes that contain [nodeId] in [nodes] and whose alpha also fades [nodeId],
 * outermost first, or an empty list.
 *
 * A loupe is left out. Its registered alpha is the visibility of its lens, which its own build
 * drives, and the stage does not apply that alpha to the loupe's children. So a child of a loupe
 * whose entrance has not played yet still draws, and keeps its normal outline.
 */
fun stageAncestorIdsOf(nodes: List<NodeSpec>, nodeId: String): List<String> {
    fun walk(level: List<NodeSpec>, path: List<String>): List<String>? {
        for (node in level) {
            if (node.id == nodeId) return path
            if (node.children.isNotEmpty()) {
                val childPath = if (node.kind == NodeKind.Loupe) path else path + node.id
                walk(node.children, childPath)?.let { return it }
            }
        }
        return null
    }
    return walk(nodes, emptyList()).orEmpty()
}
