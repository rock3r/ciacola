package dev.sebastiano.ciacola.document

/**
 * Lint for `mark` nodes. A mark that fails one of these checks draws nothing; the slide still
 * loads and plays.
 *
 * - `MARK_UNKNOWN_ANCHOR`: no node on the slide has the anchor id.
 * - `MARK_ANCHOR_NOT_TEXT`: the anchor is not a `text` node.
 * - `MARK_RANGE_INVALID`: the range is empty or inverted, or runs past the end of the text. A range
 *   that only runs past the end is clamped and still draws.
 * - `MARK_UNKNOWN_STYLE` / `MARK_UNKNOWN_SHAPE`: a style or shape this version does not know.
 * - `MARK_IN_FLOW_CONTAINER`: the mark sits in a `row` or `column`, where it takes a slot of the
 *   flow like any other child. Put marks at the slide's top level or in a `stack`.
 */
internal object DeckMarkValidation {

    fun validate(node: NodeSpec, mark: MarkPayload, slide: SlideSpec, address: String, issues: MutableList<DocumentIssue>) {
        val addr = "$address/mark"
        val parent = parentOf(slide.nodes, null, node.id)
        if (parent?.row != null || parent?.column != null) {
            issues += warning(
                "MARK_IN_FLOW_CONTAINER",
                address,
                "A mark in a row or column takes a slot of the flow; put it at the slide's top level or in a stack.",
            )
        }
        if (MarkStyles.styleOf(mark) == null) {
            issues += warning("MARK_UNKNOWN_STYLE", "$addr/style", "Unknown mark style '${mark.style}'; expected one of ${MarkStyles.ALL}.")
        }
        if (MarkStyles.shapeOf(mark) == null) {
            issues += warning("MARK_UNKNOWN_SHAPE", "$addr/shape", "Unknown mark shape '${mark.shape}'; expected one of ${MarkStyles.SHAPES}.")
        }
        val anchor = findNode(slide.nodes, mark.anchor)
        if (anchor == null) {
            issues += warning("MARK_UNKNOWN_ANCHOR", "$addr/anchor", "No node '${mark.anchor}' on this slide; the mark draws nothing.")
            return
        }
        val text = anchor.text
        if (text == null) {
            issues += warning("MARK_ANCHOR_NOT_TEXT", "$addr/anchor", "Node '${mark.anchor}' is not a text node; the mark draws nothing.")
            return
        }
        val length = text.value.plainText.length
        val end = mark.end ?: length
        when {
            mark.start < 0 || mark.start >= end || mark.start >= length ->
                issues += warning(
                    "MARK_RANGE_INVALID",
                    addr,
                    "Range [${mark.start}, $end) marks nothing in a text of $length characters; the mark draws nothing.",
                )
            end > length ->
                issues += warning(
                    "MARK_RANGE_INVALID",
                    "$addr/end",
                    "Range end $end is past the end of the text ($length characters); the mark stops at the end.",
                )
        }
    }

    private fun parentOf(nodes: List<NodeSpec>, parent: NodeSpec?, id: String): NodeSpec? {
        for (n in nodes) {
            if (n.id == id) return parent
            parentOf(n.children, n, id)?.let { return it }
        }
        return null
    }

    private fun findNode(nodes: List<NodeSpec>, id: String): NodeSpec? {
        for (n in nodes) {
            if (n.id == id) return n
            findNode(n.children, id)?.let { return it }
        }
        return null
    }

    private fun warning(code: String, address: String, message: String) = DocumentIssue(IssueSeverity.LintWarning, code, address, message)
}
