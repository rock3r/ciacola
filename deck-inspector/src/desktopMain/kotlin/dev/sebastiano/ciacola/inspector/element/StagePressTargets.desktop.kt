package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.inspector.StageDrawnLine

/** A [node] under the pointer. [bounds] is its box on the stage, [quad] its turned frame, and a higher [order] is drawn later. */
internal class StagePressHit(val node: NodeSpec, val bounds: Rect, val quad: StageQuad?, val order: Int) {
    fun contains(point: Offset, slack: Float): Boolean = quad?.contains(point, slack) ?: bounds.inflate(slack).contains(point)
}

/**
 * The node of [hits] that a press takes: the smallest one, and of two equal ones the one drawn later.
 *
 * The box of a connector is its whole container, so its size says nothing about its line. A line that is
 * drawn over the smallest node, and lies all inside it, is the smaller thing there: the press takes the
 * connector. This is a line on a background panel. A line that only ends at a node, or passes under a label,
 * leaves the press to that node. [lineOf] gives the line of a connector, and [slack] is in stage units.
 */
internal fun pressedNode(hits: List<StagePressHit>, slack: Float, lineOf: (String) -> StageDrawnLine?): NodeSpec? {
    val smallest = hits.minWithOrNull(compareBy<StagePressHit> { it.bounds.width * it.bounds.height }.thenByDescending { it.order }) ?: return null
    if (smallest.node.connector != null) return smallest.node
    val lineOnTop = hits.filter { hit ->
        hit.node.connector != null && hit.order > smallest.order &&
            lineOf(hit.node.id)?.isAllIn { smallest.contains(it, slack) } == true
    }.maxByOrNull { it.order }
    return (lineOnTop ?: smallest).node
}

/**
 * The text that a double-click on [hit] edits: [hit] itself, or the text that a mark covers on this
 * step. [nodes] are the nodes on stage, resolved on that step, so a mark that a step moves to another
 * text gives that text. `null` for any other node, and for a mark whose anchor is missing, is not a
 * text or keeps its own presses. Such a mark is pressed like any other node.
 */
internal fun stageTextOf(hit: NodeSpec, nodes: List<NodeSpec>): NodeSpec? {
    val mark = hit.mark ?: return hit.takeIf { it.text != null }
    return nodes.firstOrNull { it.id == mark.anchor && it.text != null && it.interactive == null }
}

/**
 * The node that a drag from [hit] moves. A mark has no place of its own, so its text moves. A node that is
 * not selected, inside a selected container, moves that container: this is how an author moves a row or a
 * column whose children leave no free area. [nodes] are the nodes on stage, resolved on this step.
 *
 * When the returned node is part of the selection, the whole selection moves with it.
 */
internal fun stageDragNodeId(controller: DocumentElementInspectorController, hit: NodeSpec, nodes: List<NodeSpec>): String {
    val grabbed = (if (hit.mark != null) stageTextOf(hit, nodes) else null)?.id ?: hit.id
    val selected = controller.selectedNodeIds
    if (grabbed in selected) return grabbed
    val containers = controller.activeSlide()?.let { DocumentElementArrangeOps.findAncestorChain(it.nodes, grabbed) }.orEmpty().dropLast(1)
    return containers.lastOrNull { container -> container.id in selected && nodes.any { it.id == container.id } }?.id ?: grabbed
}
