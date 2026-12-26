package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.NodeSpec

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
