package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.MarkEdits
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeSpec

/**
 * The Add Highlight and Add Underline actions: each adds a `mark` node over a text element, with a
 * `draw` enter on the current build step, and selects it.
 */
object DocumentMarkOps {

    /** The text node a mark would be added to: the single selected element, when it is a text that the active build shows. */
    fun markTarget(controller: DocumentElementInspectorController): NodeSpec? {
        if (controller.store.isReadOnly) return null
        val id = controller.selectedNodeIds.singleOrNull()?.takeIf { it in DocumentElementArrangeOps.presentTargetIds(controller) } ?: return null
        return findNode(controller.activeSlideNodes(), id)?.takeIf { it.text != null }
    }

    fun canAddMark(controller: DocumentElementInspectorController): Boolean = markTarget(controller) != null

    /**
     * Adds a [style] mark over `[start, end)` of text node [textNodeId] (the selected text when
     * `null`), or over the whole text when the range is empty. Returns the new mark's id.
     */
    fun addMark(
        controller: DocumentElementInspectorController,
        style: String,
        textNodeId: String? = null,
        start: Int = 0,
        end: Int? = null,
    ): String? {
        if (controller.store.isReadOnly) return null
        val slide = controller.activeSlide() ?: return null
        val targetId = textNodeId ?: markTarget(controller)?.id ?: return null
        val wholeText = end == null || end <= start
        var createdId: String? = null
        val label = if (style == MarkStyles.HIGHLIGHTER) "Add highlight" else "Add underline"
        val ok = controller.applyMutation(label, useActiveGesture = false) { doc ->
            val result = MarkEdits.addMark(
                document = doc,
                slideId = slide.id,
                textNodeId = targetId,
                style = style,
                start = if (wholeText) 0 else start,
                end = if (wholeText) null else end,
                beat = controller.activeBeat,
            ) ?: return@applyMutation doc
            createdId = result.second
            result.first
        }
        val id = createdId
        if (!ok || id == null) return null
        if (controller.activeSlide()?.id == slide.id) controller.selectNode(id)
        return id
    }

    private fun findNode(nodes: List<NodeSpec>, id: String): NodeSpec? {
        for (n in nodes) {
            if (n.id == id) return n
            findNode(n.children, id)?.let { return it }
        }
        return null
    }
}
