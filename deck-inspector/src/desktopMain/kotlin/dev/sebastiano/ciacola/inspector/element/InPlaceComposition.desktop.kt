package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import dev.sebastiano.ciacola.document.TextRangeEdit

/**
 * An input method's composition in the in-place editor: the text a Japanese, Chinese or Korean
 * input method, or the macOS accent popup, shows before the user confirms it.
 *
 * The stage draws the composed text and underlines it from the renderer's own layout. The text is
 * not final until the input method commits it. The editor keeps a checkpoint of the session from
 * before the composition began ([InPlaceTextSession.Checkpoint]): a session that ends, or any other
 * action taken, during a composition rolls back to it, so the deck and the undo history are as if
 * the composition never began. A committed composition becomes one plain edit, and so does the text
 * that the input method committed before the part it still composes ([committedPart]).
 */
internal object InPlaceComposition {
    /** One straight underline piece, in the text's own space. */
    data class Segment(val from: Offset, val to: Offset)

    /** How far below the baseline the underline sits, in the text's own units. */
    private const val UNDERLINE_GAP = 2f

    /**
     * The edit that turned [before] into [after], placed from what the field knew before it: [region]
     * is the composition, or the selection when nothing was composed. An input method replaces the
     * whole text at each step, so the field's own change covers everything. A diff of the two strings
     * would only guess where the change is, and it guesses wrong in repeated text such as `日日`.
     *
     * The edit is checked, not guessed: the text before and after it must be unchanged. It is either
     * [region] replaced (typing, a composition step, a commit, a paste), or a deletion at a collapsed
     * [region] (Backspace or Delete, told apart by [caretAfter]). `null` when neither gives [after],
     * which leaves the location unknown.
     */
    fun located(before: CharSequence, after: CharSequence, region: TextRange, caretAfter: TextRange): TextRangeEdit? {
        val growth = after.length - before.length
        val candidates = buildList {
            add(TextRangeEdit(region.min, region.length, ""))
            // A deletion at a caret: the caret after it says which side went. Backspace leaves it at
            // the start of what it removed, before the caret; Delete leaves it where it was.
            if (region.collapsed && growth < 0 && caretAfter.collapsed) {
                if (caretAfter.min == region.min + growth) add(TextRangeEdit(region.min + growth, -growth, ""))
                if (caretAfter.min == region.min) add(TextRangeEdit(region.min, -growth, ""))
            }
        }
        for (c in candidates) {
            val insertedLength = c.removedLength + growth
            if (c.start < 0 || c.oldEnd > before.length || insertedLength < 0) continue
            val edit = TextRangeEdit(c.start, c.removedLength, after.subSequence(c.start, c.start + insertedLength).toString())
            if (matches(before, after, edit)) return edit
        }
        return null
    }

    /**
     * One edit with the same effect as [edits], applied in order to a text that became [after]. Each
     * edit is in the coordinates of the text as the edits before it left it. The result spans from
     * the first changed character to the last one; nothing is compared, so repeated text cannot move it.
     */
    fun combined(edits: List<TextRangeEdit>, after: CharSequence): TextRangeEdit? {
        var start = -1
        var oldEnd = 0
        var newEnd = 0
        for (e in edits) {
            if (e.removedLength == 0 && e.insertedText.isEmpty()) continue
            if (start < 0) {
                start = e.start
                oldEnd = e.oldEnd
                newEnd = e.start + e.insertedText.length
                continue
            }
            // Characters of this edit past the changed span are still at their old place, shifted.
            if (e.oldEnd > newEnd) {
                oldEnd += e.oldEnd - newEnd
                newEnd = e.oldEnd
            }
            // Before the span, both texts are the same, so the span just starts earlier.
            if (e.start < start) start = e.start
            newEnd += e.insertedText.length - e.removedLength
        }
        if (start < 0) return null
        return TextRangeEdit(start, oldEnd - start, after.subSequence(start, newEnd).toString())
    }

    /**
     * The part of [edit] that the input method committed, when it still composes the end of it at
     * [composition]. [edit] is everything since the composition began ([combined]). `null` when nothing
     * is committed, or when the composition is not the end of the edit.
     */
    fun committedPart(edit: TextRangeEdit?, composition: TextRange): TextRangeEdit? {
        if (edit == null || composition.min <= edit.start || composition.max != edit.start + edit.insertedText.length) return null
        return edit.copy(insertedText = edit.insertedText.take(composition.min - edit.start))
    }

    private fun matches(before: CharSequence, after: CharSequence, edit: TextRangeEdit): Boolean {
        val tail = before.length - edit.oldEnd
        for (i in 0 until edit.start) if (before[i] != after[i]) return false
        for (i in 1..tail) if (before[before.length - i] != after[after.length - i]) return false
        return true
    }

    /**
     * The underline under [composition], one piece for each run of adjacent glyphs on each
     * rendered line. It follows the glyphs themselves, so a composition inside text of the other
     * direction (Hebrew or Arabic around Latin, or the reverse) is underlined where it is drawn.
     */
    fun underline(layout: TextLayoutResult, composition: TextRange): List<Segment> {
        val text = layout.layoutInput.text.text
        val start = composition.min.coerceIn(0, text.length)
        val end = composition.max.coerceIn(0, text.length)
        if (start >= end) return emptyList()
        val out = ArrayList<Segment>()
        for (line in layout.getLineForOffset(start)..layout.getLineForOffset(end - 1)) {
            val from = maxOf(start, layout.getLineStart(line))
            val to = minOf(end, layout.getLineEnd(line))
            val spans = ArrayList<ClosedFloatingPointRange<Float>>()
            var i = from
            while (i < to) {
                val box = layout.getBoundingBox(i)
                if (box.width > 0f) spans += box.left..box.right
                i += if (Character.isHighSurrogate(text[i]) && i + 1 < to) 2 else 1
            }
            val y = layout.getLineBaseline(line) + UNDERLINE_GAP
            for (run in merged(spans)) out += Segment(Offset(run.start, y), Offset(run.endInclusive, y))
        }
        return out
    }

    /** [spans] sorted and joined where they touch, so a run of glyphs gets one line. */
    private fun merged(spans: List<ClosedFloatingPointRange<Float>>): List<ClosedFloatingPointRange<Float>> {
        if (spans.isEmpty()) return emptyList()
        val sorted = spans.sortedBy { it.start }
        val out = ArrayList<ClosedFloatingPointRange<Float>>()
        var current = sorted.first()
        for (span in sorted.drop(1)) {
            current = if (span.start <= current.endInclusive + 0.5f) {
                current.start..maxOf(current.endInclusive, span.endInclusive)
            } else {
                out += current
                span
            }
        }
        out += current
        return out
    }
}
