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
import kotlin.math.abs
import org.jetbrains.skia.Rect
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhysicsGlyphOutlineTest {

    private fun layout(text: String, letterSpacing: TextUnit = TextUnit.Unspecified): TextLayoutResult {
        val density = Density(1f, 1f)
        val measurer = TextMeasurer(createFontFamilyResolver(), density, LayoutDirection.Ltr, cacheSize = 0)
        return measurer.measure(text, TextStyle(fontSize = 120.sp, letterSpacing = letterSpacing))
    }

    @Test
    fun textPiecesAreTheGlyphShapesNotTheSelectionBox() {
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
    fun croppedPiecesKeepOnlyThePartInsideTheCrop() {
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
    fun wordPiecesSitWhereTheTextIsLaidOut() {
        val layout = layout("ab cd")
        val second = assertNotNull(glyphOutline(layout, 3..4, fontResolver = null)).bounds
        val first = assertNotNull(glyphOutline(layout, 0..1, fontResolver = null)).bounds
        assertTrue(second.left > first.right, "second word starts after the first")
        assertTrue(second.left >= layout.getHorizontalPosition(3, true) - 4f)
    }

    @Test
    fun trackedWordPiecesKeepTheLayoutsLetterSpacing() {
        val tight = assertNotNull(glyphOutline(layout("HH"), 0..1, fontResolver = null)).bounds
        val spaced = layout("HH", letterSpacing = 60.sp)
        val word = assertNotNull(glyphOutline(spaced, 0..1, fontResolver = null)).bounds
        val second = assertNotNull(glyphOutline(spaced, 1..1, fontResolver = null)).bounds
        // The word ends exactly where its own second letter does, about 60 units wider than untracked.
        assertTrue(abs(word.right - second.right) < 0.5f, "word ends at ${word.right}, letter at ${second.right}")
        assertTrue(word.width - tight.width in 50f..70f, "tracked ${word.width} vs ${tight.width}")
    }

    @Test
    fun wrappedWordPiecesFollowTheLineBreak() {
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
    fun mixedStyleWordPiecesKeepEachRunsSize() {
        val density = Density(1f, 1f)
        val measurer = TextMeasurer(createFontFamilyResolver(), density, LayoutDirection.Ltr, cacheSize = 0)
        val text = AnnotatedString("HH", spanStyles = listOf(AnnotatedString.Range(SpanStyle(fontSize = 240.sp), 1, 2)))
        val layout = measurer.measure(text, TextStyle(fontSize = 120.sp))
        val word = assertNotNull(glyphOutline(layout, 0..1, fontResolver = null)).bounds
        val big = assertNotNull(glyphOutline(layout, 1..1, fontResolver = null)).bounds
        assertTrue(abs(word.right - big.right) < 0.5f, "word ends at ${word.right}, big H at ${big.right}")
        assertTrue(abs(word.top - big.top) < 0.5f, "the big H sets the word's top")
    }
}
