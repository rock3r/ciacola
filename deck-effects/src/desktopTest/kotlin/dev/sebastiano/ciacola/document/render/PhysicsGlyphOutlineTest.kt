package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.asSkiaPath
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PhysicsGlyphOutlineTest {

    private fun layout(text: String): TextLayoutResult {
        val density = Density(1f, 1f)
        val measurer = TextMeasurer(createFontFamilyResolver(), density, LayoutDirection.Ltr, cacheSize = 0)
        return measurer.measure(text, TextStyle(fontSize = 120.sp))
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
    fun wordPiecesSitWhereTheTextIsLaidOut() {
        val layout = layout("ab cd")
        val second = assertNotNull(glyphOutline(layout, 3..4, fontResolver = null)).bounds
        val first = assertNotNull(glyphOutline(layout, 0..1, fontResolver = null)).bounds
        assertTrue(second.left > first.right, "second word starts after the first")
        assertTrue(second.left >= layout.getHorizontalPosition(3, true) - 4f)
    }
}
