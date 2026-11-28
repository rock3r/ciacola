package dev.sebastiano.ciacola.text.v2

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Data
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Typeface

/** Substitute glyph sets and the one-glyph-per-character check behind scramble drawing. */
class ScrambleGlyphsTest {

    private fun load(name: String): Typeface {
        val bytes = File(MagicTextV2TestSupport.bundledFontsDir(), name).readBytes()
        return Data.makeFromBytes(bytes).use { data -> assertNotNull(FontMgr.default.makeFromData(data, 0)) }
    }

    private val options = VectorGlyphOutlineBuilder.parseShapingOptions(null, isRtl = false)

    @Test
    fun `plain words shape one glyph per character, ligatures do not`() {
        val hanken = load("HankenGrotesk-VariableFont_wght.ttf")
        assertTrue(ScrambleGlyphs.shapesOneToOne("Decode", hanken, 100f, null, options))
        assertTrue(ScrambleGlyphs.shapesOneToOne("x", hanken, 100f, null, options))
        assertFalse(ScrambleGlyphs.shapesOneToOne("office", hanken, 100f, null, options))
    }

    @Test
    fun `substitutes the font lacks are dropped`() {
        val inter = load("Inter-Bold.ttf")
        Font(inter, 100f).use { font ->
            val set = ScrambleGlyphs.available(font, inter, "AB中")
            assertEquals("AB", set.asString)
            assertEquals(2, set.size)
        }
    }
}
