package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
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
    }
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
