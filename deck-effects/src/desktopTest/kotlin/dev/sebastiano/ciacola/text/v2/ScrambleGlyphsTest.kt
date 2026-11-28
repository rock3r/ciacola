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
            assertEquals(setOf('A', 'B'), set.asString.toSet())
            assertEquals(2, set.size)
        }
    }

    @Test
    fun `substitutes fit their cell without collapsing to a few glyphs`() {
        val inter = load("Inter-Bold.ttf")
        Font(inter, 100f).use { font ->
            val set = ScrambleGlyphs.available(font, inter, "WM@%il!|:;()[]1ABCDEFGH0")
            assertTrue(set.advancesEm.toList().zipWithNext().all { (a, b) -> a <= b })
            fun cellOf(c: Char) = font.getWidths(shortArrayOf(font.getUTF32Glyph(c.code)))[0] / 100f
            val wide = setOf('W', 'M', '@', '%').map { font.getUTF32Glyph(it.code) }.toSet()
            val narrowPicks = (0 until 200).map { k -> set.pickFitting(cellOf('i')) { count -> k % count } }.toSet()
            assertTrue(narrowPicks.none { it in wide }, "picked a wide glyph for an i cell")
            assertTrue(narrowPicks.size >= 5, "only ${narrowPicks.size} glyphs for an i cell")
            // A wide cell does not fall back to slivers such as ! or |.
            val slivers = setOf('!', '|', ':', ';', 'i', 'l').map { font.getUTF32Glyph(it.code) }.toSet()
            val widePicks = (0 until 200).map { k -> set.pickFitting(cellOf('M')) { count -> k % count } }.toSet()
            assertTrue(widePicks.none { it in slivers }, "picked a sliver for an M cell")
        }
    }
}
