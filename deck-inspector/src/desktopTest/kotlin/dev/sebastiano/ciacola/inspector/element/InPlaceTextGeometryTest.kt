package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The in-place editor's caret hit test reads the renderer's own layout through the stage zoom and
 * the node's draw transform, so a press lands on the glyph that is drawn under it (#162).
 */
class InPlaceTextGeometryTest {
    private val text = "Hello world\nsecond line"

    private val layout: TextLayoutResult = testTextMeasurer()
        .measure(text, TextStyle(fontSize = 40.sp))

    /** A node turned by 30° about its top-left corner, placed at (300, 120), at a 0.5 stage zoom. */
    private val angle = Math.toRadians(30.0).toFloat()
    private val zoom = 0.5f
    private val origin = Offset(300f, 120f)

    private fun toEditor(local: Offset): Offset {
        val x = local.x * cos(angle) - local.y * sin(angle)
        val y = local.x * sin(angle) + local.y * cos(angle)
        return Offset(origin.x + x * zoom, origin.y + y * zoom)
    }

    private fun toLocal(editor: Offset): Offset {
        val x = (editor.x - origin.x) / zoom
        val y = (editor.y - origin.y) / zoom
        return Offset(x * cos(angle) + y * sin(angle), -x * sin(angle) + y * cos(angle))
    }

    @Test
    fun aPressOnARotatedZoomedGlyphPlacesTheCaretBeforeIt() {
        val w = text.indexOf('w')
        val box = layout.getBoundingBox(w)
        val press = toEditor(Offset(box.left + box.width * 0.25f, box.center.y))

        assertEquals(w, InPlaceTextGeometry.offsetAt(layout, press, ::toLocal))
    }

    @Test
    fun aPressOnTheSecondLineHitsTheSecondLine() {
        val l = text.lastIndexOf('l')
        val box = layout.getBoundingBox(l)
        val press = toEditor(Offset(box.right - box.width * 0.2f, box.center.y))

        assertEquals(l + 1, InPlaceTextGeometry.offsetAt(layout, press, ::toLocal))
    }

    @Test
    fun aPressFarOutsideTheTextIsLeftToTheStage() {
        val outside = toEditor(Offset(layout.size.width + 200f, layout.size.height + 200f))

        assertNull(InPlaceTextGeometry.offsetAt(layout, outside, ::toLocal))
    }

    /** The word that a double-click selects at [share] of the width of the letter at [index] of [text]. */
    private fun wordAtLetter(text: String, index: Int, share: Float): String {
        val layout = testTextMeasurer().measure(text, TextStyle(fontSize = 40.sp))
        val box = layout.getBoundingBox(index)
        val press = toEditor(Offset(box.left + box.width * share, box.center.y))
        val word = assertNotNull(InPlaceTextGeometry.wordUnder(layout, press, ::toLocal))
        return text.substring(word.min, word.max)
    }

    @Test
    fun aDoubleClickAnywhereOnALetterSelectsItsWord() {
        for (share in listOf(0.2f, 0.8f)) {
            assertEquals("Hello", wordAtLetter("Hello, world", index = 4, share), "on the last letter before a comma, at $share")
            assertEquals("world", wordAtLetter("Hello, world", index = 7, share), "on the first letter, at $share")
            assertEquals("world", wordAtLetter("Hello, world", index = 11, share), "on the last letter of the text, at $share")
        }
        assertEquals("world", wordAtLetter("Hello world", index = 5, share = 0.8f), "on the second half of a space")
    }

    @Test
    fun downAndUpFollowTheRenderedLines() {
        val down = InPlaceTextGeometry.verticalMove(layout, offset = 2, lines = 1)
        assertEquals(1, layout.getLineForOffset(down), "Down moves to the next rendered line")
        assertEquals(text.length, InPlaceTextGeometry.verticalMove(layout, offset = down, lines = 1), "Down on the last line goes to the end")
        assertEquals(0, InPlaceTextGeometry.verticalMove(layout, offset = 2, lines = -1), "Up on the first line goes to the start")
    }

    @Test
    fun theAffineMatrixMatchesTheMapping() {
        val matrix = assertNotNull(InPlaceTextGeometry.affineFrom { toEditor(it) })
        for (p in listOf(Offset(0f, 0f), Offset(37f, 11f), Offset(120f, 64f))) {
            val expected = toEditor(p)
            val actual = matrix.map(p)
            assertTrue(abs(expected.x - actual.x) < 0.01f && abs(expected.y - actual.y) < 0.01f, "$p maps to $expected, got $actual")
        }
    }
    @Test
    fun lineEdgesFollowTheRenderedSoftWrapsNotTheTextsOwnLines() {
        val words = "alpha beta gamma delta epsilon zeta"
        val wrapped = testTextMeasurer()
            .measure(words, TextStyle(fontSize = 40.sp), constraints = Constraints(maxWidth = 260))
        assertTrue(wrapped.lineCount >= 3, "the layout wraps the one-line text")
        val second = wrapped.getLineStart(1)
        val inside = second + 2

        assertEquals(second, InPlaceTextGeometry.lineEdge(wrapped, inside, InPlaceTextGeometry.LineEdge.Start), "the drawn line's start, not the text's")
        val end = InPlaceTextGeometry.lineEdge(wrapped, inside, InPlaceTextGeometry.LineEdge.End)
        assertEquals(wrapped.getLineEnd(1, visibleEnd = true), end, "the drawn line's visible end")
        assertTrue(end < wrapped.getLineStart(2), "the end stays on the drawn line, before the wrap")
        assertTrue(words[end] == ' ', "the end stops before the space where the line wraps")
    }

    @Test
    fun lineEdgeKeysMatchEachPlatformsKeymap() {
        fun key(k: Key, meta: Boolean = false, ctrl: Boolean = false, alt: Boolean = false, mac: Boolean) =
            InPlaceTextGeometry.lineEdgeKey(k, meta, ctrl, alt, mac)

        // macOS: ⌘← and ⌘→ go to the visual edges; Home and End go to the start and end of the whole text there.
        assertEquals(InPlaceTextGeometry.LineEdge.Left, key(Key.DirectionLeft, meta = true, mac = true))
        assertEquals(InPlaceTextGeometry.LineEdge.Right, key(Key.DirectionRight, meta = true, mac = true))
        assertNull(key(Key.MoveHome, mac = true))
        assertNull(key(Key.DirectionLeft, mac = true))
        assertNull(key(Key.DirectionLeft, meta = true, alt = true, mac = true))
        // Linux and Windows: Home and End, by logical order; Ctrl+Home and Ctrl+End go to the start and end of the text.
        assertEquals(InPlaceTextGeometry.LineEdge.Start, key(Key.MoveHome, mac = false))
        assertEquals(InPlaceTextGeometry.LineEdge.End, key(Key.MoveEnd, mac = false))
        assertNull(key(Key.MoveHome, ctrl = true, mac = false))
        assertNull(key(Key.DirectionLeft, meta = true, mac = false))
        // macOS also has the keys of its text fields; elsewhere Ctrl+A selects everything.
        assertEquals(InPlaceTextGeometry.LineEdge.Start, key(Key.A, ctrl = true, mac = true))
        assertEquals(InPlaceTextGeometry.LineEdge.End, key(Key.E, ctrl = true, mac = true))
        assertNull(key(Key.A, ctrl = true, mac = false))
        assertNull(key(Key.A, mac = true))
        assertNull(key(Key.A, meta = true, mac = true))
    }

    @Test
    fun theKeysThatChangeTheLineAndDeleteUpToItsEdgeMatchThePlatform() {
        fun step(k: Key, ctrl: Boolean = false, meta: Boolean = false, mac: Boolean = true) =
            InPlaceTextGeometry.lineStepKey(k, meta, ctrl, alt = false, isMac = mac)
        for (mac in listOf(true, false)) {
            assertEquals(-1, step(Key.DirectionUp, mac = mac))
            assertEquals(1, step(Key.DirectionDown, mac = mac))
            assertNull(step(Key.DirectionUp, ctrl = true, mac = mac))
            assertNull(step(Key.P, mac = mac))
        }
        assertEquals(-1, step(Key.P, ctrl = true))
        assertEquals(1, step(Key.N, ctrl = true))
        assertNull(step(Key.P, ctrl = true, mac = false))

        fun delete(k: Key, meta: Boolean = false, ctrl: Boolean = false, alt: Boolean = false, mac: Boolean = true) =
            InPlaceTextGeometry.deleteToEdgeKey(k, meta, ctrl, alt, shift = false, isMac = mac)
        assertEquals(InPlaceTextGeometry.LineEdge.Start, delete(Key.Backspace, meta = true))
        assertEquals(InPlaceTextGeometry.LineEdge.End, delete(Key.K, ctrl = true))
        assertNull(delete(Key.Backspace))
        assertNull(delete(Key.Backspace, alt = true))
        assertNull(delete(Key.K, meta = true))
        assertNull(delete(Key.K, ctrl = true, mac = false))
    }

    @Test
    fun deletingUpToALineEdgeStopsWhereTheSlideBreaksTheLine() {
        val words = "alpha beta gamma delta epsilon zeta"
        val wrapped = testTextMeasurer().measure(words, TextStyle(fontSize = 40.sp), constraints = Constraints(maxWidth = 260))
        val start = wrapped.getLineStart(1)
        val end = wrapped.getLineEnd(1, visibleEnd = true)
        assertTrue(start > 0 && end < words.length, "the second of several lines")
        val caret = TextRange(start + 2)
        fun deleted(selection: TextRange, edge: InPlaceTextGeometry.LineEdge) =
            InPlaceTextGeometry.deletedToEdge(wrapped, selection, edge).let { words.substring(it.min, it.max) }
        assertEquals(words.substring(start, start + 2), deleted(caret, InPlaceTextGeometry.LineEdge.Start))
        assertEquals(words.substring(start + 2, end), deleted(caret, InPlaceTextGeometry.LineEdge.End))
        assertEquals("", deleted(TextRange(start), InPlaceTextGeometry.LineEdge.Start))
        assertEquals("", deleted(TextRange(end), InPlaceTextGeometry.LineEdge.End))
        assertEquals("lph", deleted(TextRange(1, 4), InPlaceTextGeometry.LineEdge.Start), "a selection goes, and nothing else")
    }
    @Test
    fun theKeysOfALineStayOnAnEmptyLastLine() {
        val layout = testTextMeasurer().measure("abc\n", TextStyle(fontSize = 40.sp))
        for (edge in InPlaceTextGeometry.LineEdge.entries) {
            assertEquals(4, InPlaceTextGeometry.lineEdge(layout, 4, edge), "$edge")
            assertTrue(InPlaceTextGeometry.deletedToEdge(layout, TextRange(4), edge).collapsed, "$edge")
        }
        assertEquals(0, InPlaceTextGeometry.lineEdge(layout, 3, InPlaceTextGeometry.LineEdge.Start))
        assertEquals(4, InPlaceTextGeometry.verticalMove(layout, 2, 1), "Down goes to the empty line")
        assertEquals(0, InPlaceTextGeometry.verticalMove(layout, 4, -1), "Up goes back from it")
    }

    /** On an empty last line, the caret must not jump when the first letter is typed. */
    @Test
    fun theCaretOnAnEmptyLastLineFollowsTheAlignment() {
        fun caret(text: String, align: TextAlign) = InPlaceTextGeometry.caretRect(aligned(text, align), text.length)
        for (align in listOf(TextAlign.Left, TextAlign.Start, TextAlign.Center, TextAlign.Right, TextAlign.End)) {
            for (first in listOf("abc", "\u05D0\u05D1\u05D2")) {
                // Without a letter there, a line of its own shows where the next one appears.
                val empty = caret("$first\n", align)
                val expected = aligned("$first\n$first", align).let { full ->
                    val left = full.getLineLeft(1)
                    val right = full.getLineRight(1)
                    when {
                        align == TextAlign.Center -> (left + right) / 2f
                        first == "abc" -> if (align == TextAlign.Right || align == TextAlign.End) right else left
                        else -> if (align == TextAlign.Left || align == TextAlign.End) left else right
                    }
                }
                assertEquals(expected, empty.left, 1f, "$align, $first")
            }
        }
        val centered = aligned("oooooo\n", TextAlign.Center)
        val up = InPlaceTextGeometry.verticalMove(centered, 7, -1)
        assertEquals(3, up, "Up goes to the letter above the caret")
    }

    private fun aligned(text: String, align: TextAlign) =
        testTextMeasurer().measure(
            text = text,
            style = TextStyle(fontSize = 40.sp, textAlign = align, textDirection = TextDirection.Content),
            constraints = Constraints.fixedWidth(600),
        )

    @Test
    fun aKeptColumnBringsDownBackToItsStartingColumnPastAShortLine() {
        val short = testTextMeasurer()
            .measure("abcdefghij\nx\nabcdefghij", TextStyle(fontSize = 40.sp))
        val start = 8
        val x = InPlaceTextGeometry.columnX(short, start)
        val onShort = InPlaceTextGeometry.verticalMove(short, start, 1, x)
        assertEquals(12, onShort, "the short line clamps the caret to its end")
        assertEquals(13 + start, InPlaceTextGeometry.verticalMove(short, onShort, 1, x), "the kept column returns to column 8")
        assertEquals(13, InPlaceTextGeometry.verticalMove(short, onShort - 1, 1), "without a kept column, the caret's own column is used")
    }
}
