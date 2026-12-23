package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.asSkiaPath
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import kotlin.math.abs
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.Rect
import org.jetbrains.skia.TextLine
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhysicsGlyphOutlineTest {

    init {
        // Register the Compose text stack here: the test must not depend on another class running first.
        MagicTextV2TestSupport.ensureComposeRegistered()
    }

    private fun withComposeText(block: () -> Unit) = block()

    private fun layout(text: String, letterSpacing: TextUnit = TextUnit.Unspecified): TextLayoutResult {
        val density = Density(1f, 1f)
        val measurer = TextMeasurer(createFontFamilyResolver(), density, LayoutDirection.Ltr, cacheSize = 0)
        return measurer.measure(text, TextStyle(fontSize = 120.sp, letterSpacing = letterSpacing))
    }

    @Test
    fun textPiecesAreTheGlyphShapesNotTheSelectionBox() = withComposeText {
        val layout = layout("xO")
        val outline = assertNotNull(glyphOutline(layout, 1..1, fontResolver = null))
        val ink = outline.bounds
        val selection = layout.getPathForRange(1, 2).asSkiaPath().bounds
        // The letter sits inside its selection box, which also spans the line's ascent and descent.
        assertTrue(ink.height < selection.height * 0.9f, "ink ${ink.height} vs line ${selection.height}")
        assertTrue(ink.left >= selection.left - 4f && ink.right <= selection.right + 4f)
        // The O's counter is empty.
        assertFalse(outline.contains((ink.left + ink.right) / 2f, (ink.top + ink.bottom) / 2f))
        assertTrue(outline.contains(ink.left + ink.width * 0.06f, (ink.top + ink.bottom) / 2f))
    }

    @Test
    fun croppedPiecesKeepOnlyThePartInsideTheCrop() = withComposeText {
        val outline = assertNotNull(glyphOutline(layout("H"), 0..0, fontResolver = null))
        val ink = outline.bounds
        val cutX = ink.left + ink.width * 0.6f
        val tail = assertNotNull(cropOutline(outline, Rect.makeLTRB(cutX, -1e6f, 1e6f, 1e6f))).bounds
        // Sliced straight along the crop's left edge, the rest of the letter untouched.
        assertTrue(abs(tail.left - cutX) < 0.5f, "cut at ${tail.left}, expected $cutX")
        assertTrue(abs(tail.right - ink.right) < 0.5f && abs(tail.top - ink.top) < 0.5f)
        // A crop beside the letter leaves nothing.
        assertNull(cropOutline(outline, Rect.makeLTRB(ink.right + 10f, ink.top, ink.right + 40f, ink.bottom)))
    }

    @Test
    fun aCropSizeWithoutAnOriginStartsAtTheNodesEdge() {
        // Only `w` and `h`: the crop starts at the node's top left, less the layout's padding.
        val sized = cropRect(dev.sebastiano.ciacola.document.FrameSpec(w = 100.0, h = 40.0), padLeft = 10.0, padTop = 5.0)
        assertTrue(sized.left == -10f && sized.top == -5f && sized.right == 90f && sized.bottom == 35f, "$sized")
        // So a letter inside that box keeps its ink instead of being dropped.
        val outline = assertNotNull(glyphOutline(layout("H"), 0..0, fontResolver = null))
        assertNotNull(cropOutline(outline, cropRect(dev.sebastiano.ciacola.document.FrameSpec(w = 500.0, h = 500.0), 0.0, 0.0)))
        // Sides with neither an origin nor a size stay unbounded, and stay finite.
        val open = cropRect(dev.sebastiano.ciacola.document.FrameSpec(x = 20.0), padLeft = 0.0, padTop = 0.0)
        assertTrue(open.left == 20f && open.top < -1e5f && open.right > 1e5f && open.bottom > 1e5f, "$open")
    }

    @Test
    fun linePiecesWithSpacesAreStillGlyphShapes() = withComposeText {
        val layout = layout("ab cd")
        val line = assertNotNull(glyphOutline(layout, 0..4, fontResolver = null), "a space must not fail the outline")
        val ink = line.bounds
        val selection = layout.getPathForRange(0, 5).asSkiaPath().bounds
        // The glyphs, not the selection box: the gap between the words is empty.
        assertTrue(ink.height < selection.height * 0.9f, "ink ${ink.height} vs line ${selection.height}")
        val gapX = (layout.getBoundingBox(2).left + layout.getBoundingBox(2).right) / 2f
        assertFalse(line.contains(gapX, (ink.top + ink.bottom) / 2f))
    }

    @Test
    fun wordPiecesSitWhereTheTextIsLaidOut() = withComposeText {
        val layout = layout("ab cd")
        val second = assertNotNull(glyphOutline(layout, 3..4, fontResolver = null)).bounds
        val first = assertNotNull(glyphOutline(layout, 0..1, fontResolver = null)).bounds
        assertTrue(second.left > first.right, "second word starts after the first")
        assertTrue(second.left >= layout.getHorizontalPosition(3, true) - 4f)
    }

    @Test
    fun trackedWordPiecesKeepTheLayoutsLetterSpacing() = withComposeText {
        val tight = assertNotNull(glyphOutline(layout("HH"), 0..1, fontResolver = null)).bounds
        val spaced = layout("HH", letterSpacing = 60.sp)
        val word = assertNotNull(glyphOutline(spaced, 0..1, fontResolver = null)).bounds
        val second = assertNotNull(glyphOutline(spaced, 1..1, fontResolver = null)).bounds
        // The word ends exactly where its own second letter does, about 60 units wider than untracked.
        assertTrue(abs(word.right - second.right) < 0.5f, "word ends at ${word.right}, letter at ${second.right}")
        assertTrue(word.width - tight.width in 50f..70f, "tracked ${word.width} vs ${tight.width}")
    }

    @Test
    fun wrappedWordPiecesFollowTheLineBreak() = withComposeText {
        val density = Density(1f, 1f)
        val measurer = TextMeasurer(createFontFamilyResolver(), density, LayoutDirection.Ltr, cacheSize = 0)
        val layout = measurer.measure("WWWWWW", TextStyle(fontSize = 120.sp), constraints = Constraints(maxWidth = 260))
        assertTrue(layout.lineCount > 1, "the word wraps")
        val word = assertNotNull(glyphOutline(layout, 0..5, fontResolver = null)).bounds
        // The continuation sits on the next line, not appended to the first.
        assertTrue(word.bottom > layout.getLineTop(1), "word bottom ${word.bottom} vs second line ${layout.getLineTop(1)}")
        assertTrue(word.right <= 260f + 4f, "word right ${word.right}")
    }

    @Test
    fun mixedStyleWordPiecesKeepEachRunsSize() = withComposeText {
        val density = Density(1f, 1f)
        val measurer = TextMeasurer(createFontFamilyResolver(), density, LayoutDirection.Ltr, cacheSize = 0)
        val text = AnnotatedString("HH", spanStyles = listOf(AnnotatedString.Range(SpanStyle(fontSize = 240.sp), 1, 2)))
        val layout = measurer.measure(text, TextStyle(fontSize = 120.sp))
        val word = assertNotNull(glyphOutline(layout, 0..1, fontResolver = null)).bounds
        val big = assertNotNull(glyphOutline(layout, 1..1, fontResolver = null)).bounds
        assertTrue(abs(word.right - big.right) < 0.5f, "word ends at ${word.right}, big H at ${big.right}")
        assertTrue(abs(word.top - big.top) < 0.5f, "the big H sets the word's top")
    }

    @Test
    fun aSecondOutlineOfTheSameTextIsIdenticalToTheFirst() {
        // The second call reuses the shaped run of the first; the outline must not change.
        val first = assertNotNull(glyphOutline(layout("Physics"), 0..6, fontResolver = null))
        val second = assertNotNull(glyphOutline(layout("Physics"), 0..6, fontResolver = null))
        assertContentEquals(first.serializeToBytes(), second.serializeToBytes())
    }

    @Test
    fun shapedRunsAreKeptApartBySizeAndText() {
        val typeface = assertNotNull(FontMgr.default.legacyMakeTypeface("", FontStyle.NORMAL))
        Font(typeface, 40f).use { small ->
            Font(typeface, 80f).use { large ->
                val a = shapeRun(small, typeface.uniqueId, "AV")
                val b = shapeRun(large, typeface.uniqueId, "AV")
                val c = shapeRun(small, typeface.uniqueId, "VA")
                assertTrue(b.positions[2] > a.positions[2] * 1.5f, "the larger run is wider")
                assertContentEquals(a.glyphs.reversedArray(), c.glyphs)
                TextLine.make("AV", small).use { fresh ->
                    assertContentEquals(fresh.glyphs, a.glyphs)
                    assertContentEquals(fresh.positions, a.positions)
                }
            }
        }
    }

    @Test
    fun characterPiecesKeepALetterAndItsAccentTogether() {
        // "e" and a combining accent, a space, then a flag made of two code points.
        val text = "e\u0301x \uD83C\uDDEE\uD83C\uDDF9"
        assertEquals(listOf(0..1, 2..2, 4..7), pieceRanges(layout(text), "character"))
    }
}
