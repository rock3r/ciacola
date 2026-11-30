package dev.sebastiano.ciacola.text.v2

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.skia.Data
import org.jetbrains.skia.Font as SkiaFont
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
    fun `coverage rejects characters the face lacks`() {
        val roboto = load("Roboto-VariableFont_wdth_wght.ttf")
        assertTrue(SingleFaceShaper.covers(roboto, "Variable"))
        assertFalse(SingleFaceShaper.covers(roboto, "日本"))
    }
}
