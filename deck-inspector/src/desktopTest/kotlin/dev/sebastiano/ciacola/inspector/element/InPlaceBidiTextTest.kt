package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.TextRangeEdit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The in-place editor in right-to-left and mixed-direction text, and with an input method's
 * composition (#162). Every check reads a real text layout, as the stage renderer makes it.
 */
@OptIn(InternalComposeUiApi::class)
class InPlaceBidiTextTest {
    init {
        registerSkikoComposeImplementation() // A plain test has no Compose UI to register the text implementation.
    }

    /** A layout whose paragraph direction comes from its first strong letter, as in a deck's text. */
    private fun measure(text: String): TextLayoutResult =
        TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)
            .measure(text, TextStyle(fontSize = 40.sp, textDirection = TextDirection.Content))

    private val hebrew = "שלום עולם"
    private val arabic = "مرحبا بالعالم"

    /** Latin, then Hebrew, then Latin: the Hebrew word runs right to left inside a left-to-right line. */
    private val mixed = "abc שלום def"

    @Test
    fun aRightToLeftLineIsDetectedFromItsText() {
        assertEquals(ResolvedTextDirection.Rtl, measure(hebrew).getParagraphDirection(0))
        assertEquals(ResolvedTextDirection.Rtl, measure(arabic).getParagraphDirection(0))
        assertEquals(ResolvedTextDirection.Ltr, measure(mixed).getParagraphDirection(0))
    }

    @Test
    fun theVisualLineEdgesAreTheLogicalEndsTurnedAroundInRightToLeftText() {
        for (text in listOf(hebrew, arabic)) {
            val layout = measure(text)
            assertEquals(text.length, InPlaceTextGeometry.lineEdge(layout, 2, InPlaceTextGeometry.LineEdge.Left), "⌘← goes to the left edge, the end of $text")
            assertEquals(0, InPlaceTextGeometry.lineEdge(layout, 2, InPlaceTextGeometry.LineEdge.Right), "⌘→ goes to the right edge, the start of $text")
            assertEquals(0, InPlaceTextGeometry.lineEdge(layout, 2, InPlaceTextGeometry.LineEdge.Start), "Home goes to the logical start")
            assertEquals(text.length, InPlaceTextGeometry.lineEdge(layout, 2, InPlaceTextGeometry.LineEdge.End), "End goes to the logical end")
        }
        val ltr = measure(mixed)
        assertEquals(0, InPlaceTextGeometry.lineEdge(ltr, 5, InPlaceTextGeometry.LineEdge.Left), "a left-to-right line keeps ⌘← at its start")
        assertEquals(mixed.length, InPlaceTextGeometry.lineEdge(ltr, 5, InPlaceTextGeometry.LineEdge.Right))
    }

    @Test
    fun aPressOnAGlyphInRightToLeftTextPlacesTheCaretByTheDrawnGlyph() {
        val layout = measure(hebrew)
        // The first logical letter is drawn at the right edge of the line.
        val first = layout.getBoundingBox(0)
        assertTrue(first.left > layout.getBoundingBox(hebrew.length - 1).left, "Hebrew runs right to left")
        val onRightHalf = Offset(first.right - first.width * 0.2f, first.center.y)
        assertEquals(0, InPlaceTextGeometry.offsetAt(layout, onRightHalf, { it }), "the right half of the first letter is before it")
        val onLeftHalf = Offset(first.left + first.width * 0.2f, first.center.y)
        assertEquals(1, InPlaceTextGeometry.offsetAt(layout, onLeftHalf, { it }), "its left half is after it")
    }

    @Test
    fun aPressInsideTheHebrewWordOfAMixedLineHitsTheHebrewLetter() {
        val layout = measure(mixed)
        val shin = mixed.indexOf('ש')
        val box = layout.getBoundingBox(shin)
        val press = Offset(box.right - box.width * 0.2f, box.center.y)
        val hit = InPlaceTextGeometry.offsetAt(layout, press, { it })
        // Inside a right-to-left run the caret goes to an edge of the pressed letter, wherever the
        // run sits in the line: it never jumps to the Latin text around it.
        assertTrue(hit == shin || hit == shin + 1, "a press on ש lands next to it, got $hit")
        val caret = layout.getCursorRect(hit!!).left
        assertTrue(caret >= box.left - 1f && caret <= box.right + 1f, "the caret is drawn at ש, x=$caret, box $box")
        val d = mixed.indexOf('d')
        val dBox = layout.getBoundingBox(d)
        assertEquals(d, InPlaceTextGeometry.offsetAt(layout, Offset(dBox.left + 1f, dBox.center.y), { it }), "Latin after it still runs left to right")
    }

    @Test
    fun aSelectionAcrossADirectionChangeCoversTheDrawnGlyphs() {
        val layout = measure(mixed)
        // "c ש": the last Latin letter, the space, and the first Hebrew letter.
        val range = TextRange(2, mixed.indexOf('ש') + 1)
        val bounds = layout.getPathForRange(range.min, range.max).getBounds()
        val c = layout.getBoundingBox(2)
        val shin = layout.getBoundingBox(range.max - 1)
        assertTrue(bounds.left <= c.left + 0.5f && bounds.right >= shin.right - 0.5f, "the selection reaches both drawn glyphs")
    }

    @Test
    fun aCompositionInsideRightToLeftTextIsUnderlinedUnderItsGlyphs() {
        val layout = measure(mixed)
        val start = mixed.indexOf('ש')
        val composition = TextRange(start, start + 4)
        val segments = InPlaceComposition.underline(layout, composition)

        assertEquals(1, segments.size, "one word is one underline")
        val glyphs = (start until start + 4).map(layout::getBoundingBox)
        assertEquals(glyphs.minOf { it.left }, segments.single().from.x, 0.5f)
        assertEquals(glyphs.maxOf { it.right }, segments.single().to.x, 0.5f)
        assertTrue(segments.single().from.y > layout.getLineBaseline(0), "the underline sits under the baseline")
    }

    @Test
    fun aCompositionAcrossADirectionChangeGetsAPieceForEachDrawnRun() {
        val layout = measure("שלום abc")
        // "ום a": two Hebrew letters at the left end of the Hebrew word, then a space and "a" after it.
        val segments = InPlaceComposition.underline(layout, TextRange(2, 6))
        val covered = segments.sumOf { (it.to.x - it.from.x).toDouble() }
        val glyphs = (2 until 6).sumOf { layout.getBoundingBox(it).width.toDouble() }
        assertEquals(glyphs, covered, 1.0, "the underline covers the drawn glyphs and nothing between them")
    }

    @Test
    fun endingASessionDuringACompositionDropsTheComposedText() {
        val dropped = InPlaceComposition.dropped("Initialにほ", TextRange(7, 9))

        assertEquals("Initial", dropped?.text)
        assertEquals(TextRangeEdit(7, 2, ""), dropped?.edit)
        assertNull(InPlaceComposition.dropped("Initial", null), "no composition, nothing to drop")
        assertNull(InPlaceComposition.dropped("Initial", TextRange(3)), "an empty composition, nothing to drop")
    }

    @Test
    fun anInputMethodThatReplacesTheWholeTextRecordsOnlyWhatChanged() {
        val whole = TextRangeEdit(0, "Initial world".length, "Initialに world")

        assertEquals(TextRangeEdit(7, 0, "に"), InPlaceComposition.narrowed(whole, "Initial world"))
        assertEquals(TextRangeEdit(2, 1, "x"), InPlaceComposition.narrowed(TextRangeEdit(0, 4, "abxd"), "abcd"))
        // A character typed twice in a row stays one insertion, at the end of the run.
        assertEquals(TextRangeEdit(3, 0, "l"), InPlaceComposition.narrowed(TextRangeEdit(0, 3, "Hell"), "Hel"))
        val emoji = "a\uD83D\uDE00b"
        val narrowed = InPlaceComposition.narrowed(TextRangeEdit(0, emoji.length, "a\uD83D\uDE01b"), emoji)
        assertEquals(TextRangeEdit(1, 2, "\uD83D\uDE01"), narrowed, "a surrogate pair is never split")
    }
}
