package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.skia.FontSlant
import org.jetbrains.skia.FontStyle as SkiaFontStyle

/** The rules that decide when text drawn outside the paragraph gets a synthetic slant or bold. */
class SyntheticStyleTest {

    @Test
    fun emboldensFromWeight600WhenTheGapIsAtLeast200() {
        assertTrue(bold(requested = 600, face = 400), "600 over a 400 face")
        assertTrue(bold(requested = 600, face = 300), "600 over a 300 face")
        assertTrue(bold(requested = 900, face = 700), "900 over a 700 face")
    }

    @Test
    fun doesNotEmboldenBelowWeight600() {
        assertFalse(bold(requested = 599, face = 399), "599 is below the minimum weight")
        assertFalse(bold(requested = 599, face = 100), "599 is below the minimum weight even with a wide gap")
    }

    @Test
    fun doesNotEmboldenWhenTheGapIsBelow200() {
        assertFalse(bold(requested = 600, face = 401), "a gap of 199")
        assertFalse(bold(requested = 900, face = 701), "a gap of 199")
        assertFalse(bold(requested = 700, face = 700), "the face already has the weight")
    }

    @Test
    fun slantsItalicOnlyWhenTheFaceIsNotItalic() {
        assertEquals(SyntheticStyle.ITALIC_SKEW_X, skew(FontStyle.Italic, FontSlant.UPRIGHT))
        assertEquals(SyntheticStyle.ITALIC_SKEW_X, skew(FontStyle.Italic, FontSlant.OBLIQUE))
        assertEquals(0f, skew(FontStyle.Italic, FontSlant.ITALIC))
        assertEquals(0f, skew(FontStyle.Normal, FontSlant.UPRIGHT))
        assertEquals(0f, skew(FontStyle.Normal, FontSlant.ITALIC))
    }

    @Test
    fun slantAndBoldAreDecidedIndependently() {
        val style = SyntheticStyle.of(face(weight = 400, FontSlant.UPRIGHT), FontWeight(700), FontStyle.Italic)
        assertEquals(SyntheticStyle.ITALIC_SKEW_X, style.skewX)
        assertTrue(style.embolden)
    }

    private fun bold(requested: Int, face: Int): Boolean =
        SyntheticStyle.of(face(face, FontSlant.UPRIGHT), FontWeight(requested), FontStyle.Normal).embolden

    private fun skew(requested: FontStyle, slant: FontSlant): Float =
        SyntheticStyle.of(face(weight = 400, slant), FontWeight.Normal, requested).skewX

    private fun face(weight: Int, slant: FontSlant): SkiaFontStyle =
        SkiaFontStyle.NORMAL.withWeight(weight).withSlant(slant)
}
