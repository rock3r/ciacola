package dev.sebastiano.ciacola.document

/**
 * Lint for `mark` nodes. A mark that fails one of these checks draws nothing; the slide still
 * loads and plays.
 *
 * - `MARK_UNKNOWN_ANCHOR`: no node on the slide has the anchor id.
 * - `MARK_ANCHOR_NOT_TEXT`: the anchor is not a `text` node.
 * - `MARK_RANGE_INVALID`: the range is empty or inverted, or runs past the end of the text, on every
 *   step that shows the mark. A range that only runs past the end is clamped and still draws.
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
        val shown = shownOn(node, mark, text, slide)
        // The mark can sit over a text that only a later step shows: one step where it fits is enough.
        if (shown.any { it.fits }) return
        val clamped = shown.firstOrNull { it.draws }
        if (clamped != null) {
            issues += warning(
                "MARK_RANGE_INVALID",
                "$addr/end",
                "Range end ${clamped.end} is past the end of the text (${clamped.length} characters); the mark stops at the end.",
            )
            return
        }
        val first = shown.first()
        issues += warning(
            "MARK_RANGE_INVALID",
            addr,
            "Range [${first.start}, ${first.end}) marks nothing in a text of ${first.length} characters; the mark draws nothing.",
        )
    }

    /** A mark's range and the length of its text on one step. */
    private class Shown(val start: Int, val end: Int, val length: Int) {
        val draws: Boolean get() = start in 0 until minOf(end, length)
        val fits: Boolean get() = draws && end <= length
    }

    /**
     * What [node] marks on each step where it or its text changes and the mark is on the slide. A step can
     * move the mark to another text; a step that moves it to no text draws nothing and is left out. A mark
     * that is never over a text on the slide is checked as it is stored, over [text]. Never empty.
     */
    private fun shownOn(node: NodeSpec, mark: MarkPayload, text: TextPayload, slide: SlideSpec): List<Shown> {
        fun shown(m: MarkPayload, t: TextPayload): Shown {
            val length = t.value.plainText.length
            return Shown(m.start, m.end ?: length, length)
        }
        // A change that does not decode has its own error (`SET_INVALID_PATCH`).
        fun markAt(beat: Int) = runCatching { JsonMergePatch.resolveNodeAtBeat(node, beat).mark }.getOrNull()
        val ownBeats = (listOf(0) + node.builds.map { it.beat }).filter { it >= 0 }.distinct()
        val anchors = ownBeats.mapNotNull { markAt(it)?.anchor }.distinct().mapNotNull { findNode(slide.nodes, it) }.associateBy { it.id }
        val beats = (ownBeats + anchors.values.flatMap { anchor -> anchor.builds.map { it.beat } }).filter { it >= 0 }.distinct().sorted()
        return beats.filter { JsonMergePatch.isNodePresentAtBeat(node, it) }.mapNotNull { beat ->
            val m = markAt(beat) ?: return@mapNotNull null
            val anchor = anchors[m.anchor] ?: return@mapNotNull null
            runCatching { JsonMergePatch.resolveNodeAtBeat(anchor, beat).text }.getOrNull()?.let { shown(m, it) }
        }.ifEmpty { listOf(shown(mark, text)) }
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
