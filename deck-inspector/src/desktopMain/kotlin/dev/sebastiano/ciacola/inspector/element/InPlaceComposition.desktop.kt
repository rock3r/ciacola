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
 * not final until the input method commits it, so a session that ends during a composition drops
 * the composed text instead of writing it to the deck.
 */
internal object InPlaceComposition {
    /** The text without its [composition], and the edit that removes it. */
    data class Dropped(val text: String, val edit: TextRangeEdit)

    /** One straight underline piece, in the text's own space. */
    data class Segment(val from: Offset, val to: Offset)

    /** How far below the baseline the underline sits, in the text's own units. */
    private const val UNDERLINE_GAP = 2f

    /**
     * [edit] of [original] without the characters it puts back unchanged at its start and end. An
     * input method replaces the whole text at each composing step, and that would move every mark
     * on the text. Only the characters that really changed move the marks after them.
     */
    fun narrowed(edit: TextRangeEdit, original: CharSequence): TextRangeEdit {
        val removed = original.subSequence(edit.start.coerceIn(0, original.length), edit.oldEnd.coerceIn(0, original.length))
        val inserted = edit.insertedText
        var prefix = 0
        val max = minOf(removed.length, inserted.length)
        while (prefix < max && removed[prefix] == inserted[prefix]) prefix++
        // Never split a surrogate pair.
        if (prefix > 0 && Character.isHighSurrogate(inserted[prefix - 1])) prefix--
        var suffix = 0
        while (suffix < max - prefix && removed[removed.length - 1 - suffix] == inserted[inserted.length - 1 - suffix]) suffix++
        if (suffix > 0 && Character.isLowSurrogate(inserted[inserted.length - suffix])) suffix--
        if (prefix == 0 && suffix == 0) return edit
        return TextRangeEdit(edit.start + prefix, removed.length - prefix - suffix, inserted.substring(prefix, inserted.length - suffix))
    }

    /** What dropping [composition] from [text] leaves, or `null` when nothing is being composed. */
    fun dropped(text: String, composition: TextRange?): Dropped? {
        composition ?: return null
        val start = composition.min.coerceIn(0, text.length)
        val end = composition.max.coerceIn(0, text.length)
        if (start == end) return null
        return Dropped(text.removeRange(start, end), TextRangeEdit(start, end - start, ""))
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
