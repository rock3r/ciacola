package dev.sebastiano.ciacola.document

/**
 * Edits for `mark` nodes: adding a mark over a range of a text node, and keeping marks on the same
 * characters when their text is edited.
 */
object MarkEdits {

    /**
     * Adds a [style] mark over `[start, end)` of text node [textNodeId] on [slideId], with a `draw`
     * enter build on [beat]. A highlighter goes just before the text's top-level element, so it
     * draws under the glyphs; the other styles go just after it, so they draw over them. Returns
     * the new document and the mark's id, or `null` when [textNodeId] is not a text node there.
     */
    fun addMark(
        document: DeckDocument,
        slideId: String,
        textNodeId: String,
        style: String,
        start: Int = 0,
        end: Int? = null,
        beat: Int = 0,
    ): Pair<DeckDocument, String>? {
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return null
        val topIndex = slide.nodes.indexOfFirst { it.id == textNodeId || contains(it, textNodeId) }
        if (topIndex < 0) return null
        val text = findNode(slide.nodes, textNodeId)?.text ?: return null
        val length = text.value.plainText.length
        val s = start.coerceIn(0, length)
        val e = end?.coerceIn(s, length)?.takeIf { it < length }
        val used = HashSet<String>().also { ids -> collectIds(slide.nodes, ids) }
        val base = "$textNodeId-${if (style == MarkStyles.HIGHLIGHTER) "highlight" else style}"
        val id = if (base !in used) base else generateSequence(2) { it + 1 }.map { "$base-$it" }.first { it !in used }
        val mark = NodeSpec(
            id = id,
            mark = MarkPayload(anchor = textNodeId, start = s, end = e, style = style.takeIf { it != MarkStyles.HIGHLIGHTER }),
            builds = listOf(Build.Enter(beat = beat.coerceAtLeast(0), effect = MarkStyles.DRAW_EFFECT)),
        )
        val index = if (style == MarkStyles.HIGHLIGHTER) topIndex else topIndex + 1
        return DeckStructureEdits.insertNode(document, slideId, mark, index) to id
    }

    /**
     * The single edit that turns [oldText] into [newText]: the text between their common prefix and
     * common suffix. `null` when the texts are equal.
     */
    fun diff(oldText: String, newText: String): TextRangeEdit? {
        if (oldText == newText) return null
        var prefix = 0
        val maxPrefix = minOf(oldText.length, newText.length)
        while (prefix < maxPrefix && oldText[prefix] == newText[prefix]) prefix++
        var suffix = 0
        val maxSuffix = minOf(oldText.length, newText.length) - prefix
        while (suffix < maxSuffix && oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]) suffix++
        return TextRangeEdit(
            start = prefix,
            removedLength = oldText.length - prefix - suffix,
            insertedText = newText.substring(prefix, newText.length - suffix),
        )
    }

    /**
     * [mark]'s range after [edit] changes its text. Text inserted right at either end of the range
     * stays outside it; text that replaces part of the range becomes part of it. An open end
     * (`end == null`) stays open.
     */
    fun remap(mark: MarkPayload, edit: TextRangeEdit): MarkPayload {
        val s = edit.start
        val oldEnd = edit.oldEnd
        val inserted = edit.insertedText.length
        val newStart = when {
            mark.start < s -> mark.start
            mark.start >= oldEnd -> mark.start + edit.deltaLength
            else -> s
        }
        val newEnd = mark.end?.let { e ->
            when {
                e <= s -> e
                e >= oldEnd -> e + edit.deltaLength
                else -> s + inserted
            }
        }
        return if (newStart == mark.start && newEnd == mark.end) mark else mark.copy(start = newStart, end = newEnd)
    }

    /** [slide] with every mark anchored to [textNodeId] remapped through [edit]. */
    fun remapMarks(slide: SlideSpec, textNodeId: String, edit: TextRangeEdit): SlideSpec {
        var changed = false
        fun rewrite(node: NodeSpec): NodeSpec {
            val mark = node.mark
            val remapped = if (mark != null && mark.anchor == textNodeId) remap(mark, edit) else mark
            val children = node.children
            val newChildren = if (children.isEmpty()) children else children.map(::rewrite)
            if (remapped === mark && newChildren == children) return node
            changed = true
            val withMark = if (remapped !== mark) node.copy(mark = remapped) else node
            return if (newChildren == children) withMark else withMark.withChildren(newChildren)
        }
        val nodes = slide.nodes.map(::rewrite)
        return if (changed) slide.copy(nodes = nodes) else slide
    }

    private fun contains(node: NodeSpec, id: String): Boolean = node.children.any { it.id == id || contains(it, id) }

    private fun findNode(nodes: List<NodeSpec>, id: String): NodeSpec? {
        for (n in nodes) {
            if (n.id == id) return n
            findNode(n.children, id)?.let { return it }
        }
        return null
    }

    private fun collectIds(nodes: List<NodeSpec>, out: MutableSet<String>) {
        for (n in nodes) {
            out += n.id
            collectIds(n.children, out)
        }
    }
}
