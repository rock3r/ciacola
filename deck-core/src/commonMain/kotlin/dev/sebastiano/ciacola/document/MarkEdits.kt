package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Edits for `mark` nodes: adding a mark over a range of a text node, and keeping marks on the same
 * characters when their text is edited.
 */
object MarkEdits {

    /** Above this many pairs of words, two texts are compared as one edit, to keep typing fast. */
    private const val MAX_WORD_PAIRS = 1_000_000L

    /**
     * Adds a [style] mark over `[start, end)` of text node [textNodeId] on [slideId], with a `draw`
     * enter build on [beat]. A highlighter goes just before the text's top-level element, so it
     * draws under the glyphs. When the text, one of its containers or an element behind it in a group
     * has a fill on any step, that fill would cover it, so it goes just after the element and tints
     * the glyphs. The other styles
     * go after the element, and after the highlighters of this text that follow it, so they draw over
     * both. Where a later step changes the text, the mark gets a `change` build that keeps it on the
     * same words ([followTextChanges]). A range over the whole text, or no [end], covers new text at the
     * end too. Returns the new document and the mark's id, or `null` when [textNodeId] is not a text
     * node there.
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
        val textNode = findNode(slide.nodes, textNodeId)?.takeIf { it.text != null } ?: return null
        // The selection comes from the text shown on [beat], which a later step can change.
        val shown = if (beat > 0) JsonMergePatch.resolveNodeAtBeat(textNode, beat).text ?: textNode.text!! else textNode.text!!
        val length = shown.value.plainText.length
        val s = start.coerceIn(0, length)
        // Only a mark over the whole text has an open end. On the last words, an open end would take in new words after them.
        val e = end?.coerceIn(s, length)?.takeUnless { s == 0 && it == length }
        val used = HashSet<String>().also { ids -> collectIds(slide.nodes, ids) }
        val base = "$textNodeId-${if (style == MarkStyles.HIGHLIGHTER) "highlight" else style}"
        val id = if (base !in used) base else generateSequence(2) { it + 1 }.map { "$base-$it" }.first { it !in used }
        val mark = NodeSpec(
            id = id,
            mark = MarkPayload(anchor = textNodeId, start = s, end = e, style = style.takeIf { it != MarkStyles.HIGHLIGHTER }),
            builds = listOf(Build.Enter(beat = beat.coerceAtLeast(0), effect = MarkStyles.DRAW_EFFECT)),
        )
        val index = when {
            style != MarkStyles.HIGHLIGHTER -> {
                // Marks of other texts in the same container can lie between the highlighters of this one.
                val marksAfter = slide.nodes.drop(topIndex + 1).takeWhile { it.mark != null }
                topIndex + 1 + marksAfter.indexOfLast { isHighlighterOf(it, textNodeId) } + 1
            }
            hasFillAround(slide.nodes[topIndex], textNodeId) -> topIndex + 1
            else -> topIndex
        }
        return DeckStructureEdits.insertNode(document, slideId, followTextChanges(mark, textNode, beat.coerceAtLeast(0)), index) to id
    }

    /**
     * The new [node], a mark over [textNode] as shown on [beat], with its range moved on each later step
     * that changes the text. Each step moves the range from the step before it, as when the text is
     * edited step by step after the mark was added. A text that comes back gets the range it had before,
     * also when the marked words were gone in between. A mark over the whole text stays over all of it.
     *
     * The steps before [beat] get no change: the mark is not on the slide there.
     */
    private fun followTextChanges(node: NodeSpec, textNode: NodeSpec, beat: Int): NodeSpec {
        var range = node.mark?.takeUnless { it.start == 0 && it.end == null } ?: return node
        var text = plainTextAt(textNode, beat) ?: return node
        val rangeByText = hashMapOf(text to range)
        return changeBeats(textNode).filter { it > beat }.sorted().fold(node) { current, step ->
            val next = plainTextAt(textNode, step) ?: return@fold current
            val moved = rangeByText.getOrPut(next) { remapBetween(range, text, next) }
            val same = moved.start == range.start && moved.end == range.end
            text = next
            range = moved
            if (same) current else JsonMergePatch.applyEditAtBeat(current, step, rangePatch(moved))
        }
    }

    /**
     * The ids of the [style] marks on [slideId] anchored to text node [textNodeId] that overlap
     * `[start, end)` of its text, as shown on [beat]. An empty range stands for the whole text, so
     * it finds every [style] mark on that text. A mark with no style is a highlighter. A mark that
     * draws nothing on [beat], for example because its words were deleted, is not found. Nor is one
     * that is not on the slide on [beat], because it enters later or has left.
     */
    fun marksOver(document: DeckDocument, slideId: String, textNodeId: String, style: String, start: Int, end: Int, beat: Int = 0): List<String> {
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return emptyList()
        val text = findNode(slide.nodes, textNodeId)?.let { JsonMergePatch.resolveNodeAtBeat(it, beat).text } ?: return emptyList()
        val length = text.value.plainText.length
        val out = ArrayList<String>()
        fun visit(nodes: List<NodeSpec>) {
            for (node in nodes) {
                if (!JsonMergePatch.isNodePresentAtBeat(node, beat)) continue
                visit(node.children)
                val mark = (if (node.mark == null) null else JsonMergePatch.resolveNodeAtBeat(node, beat).mark) ?: continue
                if (mark.anchor != textNodeId || (mark.style ?: MarkStyles.HIGHLIGHTER) != style) continue
                // On an empty text no mark draws, and the toggle must still find the one it added.
                if (length > 0 && mark.clampedRange(length) == null) continue
                val markEnd = mark.end ?: length
                if (start >= end || (mark.start < end && markEnd > start)) out += node.id
            }
        }
        visit(slide.nodes)
        return out
    }

    /**
     * Turns [style] on or off over `[start, end)` of text node [textNodeId], as a toolbar toggle
     * does. [on] adds one mark over the range (the whole text when it is empty). Off removes every
     * [style] mark on [beat] that overlaps the range ([marksOver]), with what points to it. Returns `null`
     * when nothing changes.
     */
    fun setMark(document: DeckDocument, slideId: String, textNodeId: String, style: String, start: Int, end: Int, on: Boolean, beat: Int = 0): DeckDocument? {
        if (on) {
            val whole = start >= end
            return addMark(document, slideId, textNodeId, style, if (whole) 0 else start, if (whole) null else end, beat)?.first
        }
        val ids = marksOver(document, slideId, textNodeId, style, start, end, beat).ifEmpty { return null }
        return ids.fold(document) { doc, id -> DeckStructureEdits.deleteNode(doc, slideId, id, removeReferences = true) }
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
     * (`end == null`) stays open. A range that covers no characters, because its text was deleted,
     * never takes in new text.
     */
    fun remap(mark: MarkPayload, edit: TextRangeEdit): MarkPayload {
        val s = edit.start
        val oldEnd = edit.oldEnd
        val inserted = edit.insertedText.length
        val end = mark.end
        if (end != null && end <= mark.start) {
            // Both ends move by the same rule, so the range cannot open around the inserted text.
            fun moved(at: Int): Int = when {
                at <= s -> at
                at >= oldEnd -> at + edit.deltaLength
                else -> s
            }
            return mark.copy(start = moved(mark.start), end = moved(end))
        }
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

    /**
     * [mark]'s range after its text changes from [oldText] to [newText], when only the two texts are
     * known. Words that both texts have in the same order stay as they are, so a mark on them does
     * not grow over text added before and after it. The text between two such words is one edit each.
     */
    private fun remapBetween(mark: MarkPayload, oldText: String, newText: String): MarkPayload {
        if (oldText == newText) return mark
        val same = sameWords(oldText, newText)
        // From the end, so that an edit does not move the places of the edits that are still to come.
        var range = mark
        for (i in same.size downTo 0) {
            val oldStart = if (i == 0) 0 else same[i - 1].first.last + 1
            val newStart = if (i == 0) 0 else same[i - 1].second.last + 1
            val oldEnd = if (i == same.size) oldText.length else same[i].first.first
            val newEnd = if (i == same.size) newText.length else same[i].second.first
            val edit = diff(oldText.substring(oldStart, oldEnd), newText.substring(newStart, newEnd)) ?: continue
            range = remap(range, edit.copy(start = oldStart + edit.start))
        }
        return range
    }

    /** The most words that are in both texts in the same order, as their place in each text. */
    private fun sameWords(oldText: String, newText: String): List<Pair<IntRange, IntRange>> {
        val old = wordsOf(oldText)
        val new = wordsOf(newText)
        if (old.size.toLong() * new.size > MAX_WORD_PAIRS) return emptyList()
        val oldWords = old.map(oldText::substring)
        val newWords = new.map(newText::substring)
        fun same(i: Int, j: Int) = oldWords[i] == newWords[j]
        // common[i][j]: how many words the texts share from old word i and new word j on.
        val common = Array(old.size + 1) { IntArray(new.size + 1) }
        for (i in old.indices.reversed()) for (j in new.indices.reversed()) {
            common[i][j] = if (same(i, j)) common[i + 1][j + 1] + 1 else maxOf(common[i + 1][j], common[i][j + 1])
        }
        val out = ArrayList<Pair<IntRange, IntRange>>()
        var i = 0
        var j = 0
        while (i < old.size && j < new.size) {
            when {
                same(i, j) -> out += old[i++] to new[j++]
                common[i + 1][j] >= common[i][j + 1] -> i++
                else -> j++
            }
        }
        return out
    }

    /** The place of each run of letters and digits in [text]. */
    private fun wordsOf(text: String): List<IntRange> {
        val out = ArrayList<IntRange>()
        var start = -1
        for (i in 0..text.length) {
            val inWord = i < text.length && text[i].isLetterOrDigit()
            if (inWord && start < 0) start = i
            if (!inWord && start >= 0) {
                out += start until i
                start = -1
            }
        }
        return out
    }

    /**
     * [after] with every mark anchored to [textNodeId] kept on the same characters after an edit of
     * that text. [before] is the slide before the edit. The text and each mark can change on any
     * step, so the range is worked out again on every step where either one changes. On a step
     * whose text did not change, the mark keeps its range. On a step whose text changed, the range
     * moves through that step's edit: [knownEdit] when it turns the old text into the new one,
     * otherwise the edits inferred from the two texts ([remapBetween]). On a step where the mark is anchored to
     * another text, it keeps its range. A mark with an open end over an empty text also keeps it, so it
     * covers the text that is typed there.
     */
    fun remapMarksForTextEdit(before: SlideSpec, after: SlideSpec, textNodeId: String, knownEdit: TextRangeEdit?): SlideSpec {
        val textBefore = findNode(before.nodes, textNodeId) ?: return after
        val textAfter = findNode(after.nodes, textNodeId) ?: return after
        if (textBefore == textAfter) return after
        val textBeats = changeBeats(textBefore) + changeBeats(textAfter) + 0
        var changed = false
        fun rewrite(node: NodeSpec): NodeSpec {
            val children = node.children
            val newChildren = if (children.isEmpty()) children else children.map(::rewrite)
            val withChildren = if (newChildren == children) node else node.withChildren(newChildren)
            if (node.mark == null) return withChildren
            val beats = (textBeats + changeBeats(node)).toSortedSet()
            // A change build can move the mark to another text, so the anchor is checked per step.
            val marks = beats.associateWith { JsonMergePatch.resolveNodeAtBeat(node, it).mark }
            if (marks.values.none { it?.anchor == textNodeId }) return withChildren
            val preserved = JsonMergePatch.referencedNodeAnchorBeats(after, node.id)
            var current = withChildren
            for (beat in beats) {
                val was = marks[beat] ?: continue
                val old = plainTextAt(textBefore, beat)
                val new = plainTextAt(textAfter, beat)
                // A mark over the whole of an empty text takes in the text typed there: [remap] would leave it behind that text.
                val waitsForText = old.isNullOrEmpty() && was.start == 0 && was.end == null
                val want = if (was.anchor != textNodeId || old == null || new == null || old == new || waitsForText) {
                    was
                } else {
                    val edit = knownEdit?.takeIf { it.oldEnd <= old.length && it.applyTo(old) == new }
                    if (edit != null) remap(was, edit) else remapBetween(was, old, new)
                }
                val now = JsonMergePatch.resolveNodeAtBeat(current, beat).mark ?: continue
                if (now.start == want.start && now.end == want.end) continue
                current = JsonMergePatch.applyEditAtBeat(current, beat, rangePatch(want), preserved)
            }
            if (current != node) changed = true
            return current
        }
        val nodes = after.nodes.map(::rewrite)
        return if (changed) after.copy(nodes = nodes) else after
    }

    private fun plainTextAt(node: NodeSpec, beat: Int): String? = JsonMergePatch.resolveNodeAtBeat(node, beat).text?.value?.plainText

    private fun changeBeats(node: NodeSpec): Set<Int> = node.builds.filterIsInstance<Build.Change>().mapTo(HashSet()) { it.beat }

    private fun rangePatch(mark: MarkPayload): JsonObject = JsonObject(
        mapOf("mark" to JsonObject(mapOf("start" to JsonPrimitive(mark.start), "end" to (mark.end?.let { JsonPrimitive(it) } ?: JsonNull)))),
    )

    private fun isHighlighterOf(node: NodeSpec, textNodeId: String): Boolean =
        node.mark?.let { it.anchor == textNodeId && MarkStyles.styleOf(it) == MarkStyles.HIGHLIGHTER } == true

    /** Whether text node [textNodeId], a container that holds it in [node] or an element behind it there has a fill on any step. */
    private fun hasFillAround(node: NodeSpec, textNodeId: String): Boolean {
        if (node.id != textNodeId && !contains(node, textNodeId)) return false
        if ((changeBeats(node) + 0).any { hasFill(JsonMergePatch.resolveNodeAtBeat(node, it)) }) return true
        if (node.id == textNodeId) return false
        return hasFillBehind(node, textNodeId) || node.children.any { hasFillAround(it, textNodeId) }
    }

    /** Whether [container] is a stack with a filled element that draws before [textNodeId] and can lie behind it. */
    private fun hasFillBehind(container: NodeSpec, textNodeId: String): Boolean {
        val children = container.stack?.children ?: return false
        val holder = children.firstOrNull { it.id == textNodeId || contains(it, textNodeId) } ?: return false
        return children.takeWhile { it.id != holder.id }.any { sibling ->
            drawsFill(sibling) && (changeBeats(sibling) + changeBeats(holder) + 0).any {
                canOverlap(JsonMergePatch.resolveNodeAtBeat(sibling, it), JsonMergePatch.resolveNodeAtBeat(holder, it))
            }
        }
    }

    private fun drawsFill(node: NodeSpec): Boolean =
        node.image != null || node.zoom != null || node.children.any(::drawsFill) ||
            (changeBeats(node) + 0).any { step ->
                val shown = JsonMergePatch.resolveNodeAtBeat(node, step)
                hasFill(shown) || shown.shape?.fill != null || shown.code?.surface?.fill != null
            }

    /** False only when the frames of the two elements show that they are apart. */
    private fun canOverlap(a: NodeSpec, b: NodeSpec): Boolean {
        if (listOf(a, b).any { it.rotation != 0.0 || it.scale != null || it.offset != null }) return true
        val from = a.frame.explicitPosition ?: return true
        val to = b.frame.explicitPosition ?: return true
        // A size that the document does not give is taken as endless.
        fun apart(startA: Double, sizeA: Double?, startB: Double, sizeB: Double?) =
            (sizeA != null && startA + sizeA <= startB) || (sizeB != null && startB + sizeB <= startA)
        return !apart(from.x, a.frame?.w, to.x, b.frame?.w) && !apart(from.y, a.layoutFrameHeight, to.y, b.layoutFrameHeight)
    }

    private fun hasFill(node: NodeSpec): Boolean =
        (node.text?.surface ?: node.stack?.surface ?: node.row?.surface ?: node.column?.surface)?.fill != null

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
