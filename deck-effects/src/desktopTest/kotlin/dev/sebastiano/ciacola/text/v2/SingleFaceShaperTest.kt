package dev.sebastiano.ciacola.text.v2

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.skia.Data
import org.jetbrains.skia.Font as SkiaFont
import org.jetbrains.skia.FontEdging
import org.jetbrains.skia.FontHinting
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontVariation
import org.jetbrains.skia.Typeface as SkiaTypeface
import org.jetbrains.skia.shaper.Shaper

class SingleFaceShaperTest {

    private fun load(file: String): SkiaTypeface {
        val dir = checkNotNull(System.getProperty("ciacola.fonts.dir")) { "ciacola.fonts.dir is not set" }
        return checkNotNull(FontMgr.default.makeFromData(Data.makeFromBytes(File(dir, file).readBytes())))
    }

    private val samples = listOf("V", "$", "Variable", "office ffl fi", "\$100 vs 1/2", "Hello, World!", "Ελληνικά", "Привет мир")

    @Test
    fun `shaping matches Skia shapeLine glyph for glyph on variable faces`() {
        val roboto = load("Roboto-VariableFont_wdth_wght.ttf")
        val googleSans = load("GoogleSans-VariableFont_GRAD_opsz_wght.ttf")
        val faces = listOf(
            roboto,
            roboto.makeClone(arrayOf(FontVariation("wght", 880f), FontVariation("wdth", 80f)), 0),
            googleSans,
            googleSans.makeClone(arrayOf(FontVariation("GRAD", 150f), FontVariation("wght", 250f)), 0),
        )
        val optionsList = listOf(
            VectorGlyphOutlineBuilder.parseShapingOptions(null, isRtl = false),
            VectorGlyphOutlineBuilder.parseShapingOptions("\"liga\" 0, \"tnum\" 1", isRtl = false),
        )
        var compared = 0
        val shaper = Shaper.makeShapeDontWrapOrReorder()
        try {
            for (face in faces) for (options in optionsList) for (text in samples) {
                if (!SingleFaceShaper.covers(face, text)) continue
                SkiaFont(face, 48f).use { font ->
                    val actual = SingleFaceShaper.shape(text, font, options)
                    shaper.shapeLine(text, font, options).use { expected ->
                        assertContentEquals(expected.glyphs, actual.glyphs, "glyphs of '$text'")
                        assertContentEquals(expected.positions, actual.positions, "positions of '$text'")
                        assertEquals(expected.width, actual.width, "width of '$text'")
                        compared++
                    }
                }
            }
        } finally {
            shaper.close()
        }
        assertEquals(faces.size * optionsList.size * samples.size, compared, "Every sample must be covered and compared")
    }

    @Test
    fun `shaping matches Skia shapeLine with the vector outline font settings`() {
        // VectorGlyphOutlineBuilder shapes with subpixel, linear metrics, no hinting and subpixel
        // edging, at fractional sizes that a size morph produces.
        val googleSans = load("GoogleSans-VariableFont_GRAD_opsz_wght.ttf")
        val faces = listOf(
            googleSans.makeClone(arrayOf(FontVariation("wght", 400f)), 0),
            googleSans.makeClone(arrayOf(FontVariation("wght", 600f)), 0),
            load("JetBrainsMono-Bold.ttf"),
            load("Inter-Bold.ttf"),
        )
        val texts = listOf("torph-compose · pull request #8", "Desktop (KMP) support", "fillBoundingBoxes() → [ ]") + samples
        val options = VectorGlyphOutlineBuilder.parseShapingOptions(null, isRtl = false)
        var compared = 0
        val shaper = Shaper.makeShapeDontWrapOrReorder()
        try {
            for (face in faces) for (size in listOf(28f, 33.37f, 60f)) for (text in texts) {
                if (!SingleFaceShaper.covers(face, text)) continue
                SkiaFont(face, size).use { font ->
                    font.isSubpixel = true
                    font.isLinearMetrics = true
                    font.hinting = FontHinting.NONE
                    font.edging = FontEdging.SUBPIXEL_ANTI_ALIAS
                    val actual = SingleFaceShaper.shape(text, font, options)
                    shaper.shapeLine(text, font, options).use { expected ->
                        assertContentEquals(expected.glyphs, actual.glyphs, "glyphs of '$text' at $size")
                        assertContentEquals(expected.positions, actual.positions, "positions of '$text' at $size")
                        assertEquals(expected.width, actual.width, "width of '$text' at $size")
                        compared++
                    }
                }
            }
        } finally {
            shaper.close()
        }
        assertTrue(compared >= faces.size * 3 * 3, "Expected the talk strings to be covered, compared $compared")
    }

    @Test
    fun `coverage rejects characters the face lacks`() {
        val roboto = load("Roboto-VariableFont_wdth_wght.ttf")
        assertTrue(SingleFaceShaper.covers(roboto, "Variable"))
        assertFalse(SingleFaceShaper.covers(roboto, "日本"))
    }
}
