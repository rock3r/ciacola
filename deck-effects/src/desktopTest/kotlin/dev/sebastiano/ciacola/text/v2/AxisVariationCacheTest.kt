package dev.sebastiano.ciacola.text.v2

import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontVariation
import org.jetbrains.skia.Typeface

/** Bounded, quantized variable-axis typeface clones used by axis motion presets. */
class AxisVariationCacheTest {

    @AfterTest
    fun tearDown() = AxisVariationCache.clearForTests()

    private fun variableFace(name: String): Typeface {
        val bytes = File(MagicTextV2TestSupport.bundledFontsDir(), name).readBytes()
        return Data.makeFromBytes(bytes).use { data -> assertNotNull(FontMgr.default.makeFromData(data, 0)) }
    }

    private fun Typeface.coordinate(tag: String): Float = assertNotNull(variations?.firstOrNull { it.tag == tag }).value

    @Test
    fun `offsets are added to the resting coordinate and clamped to the axis range`() {
        val base = variableFace("HankenGrotesk-VariableFont_wght.ttf")
        val rest = base.makeClone(arrayOf(FontVariation("wght", 400f)), 0)
        val axis = assertNotNull(rest.variationAxes?.single { it.tag == "wght" })

        val bolder = assertNotNull(AxisVariationCache.withOffsets(rest, mapOf("wght" to 250f)))
        val step = AxisVariationCache.stepFor(axis.minValue, axis.maxValue)
        assertTrue(abs(bolder.coordinate("wght") - 650f) <= step / 2f, "${bolder.coordinate("wght")}")

        val clamped = assertNotNull(AxisVariationCache.withOffsets(rest, mapOf("wght" to 5000f)))
        assertEquals(axis.maxValue, clamped.coordinate("wght"), 0.01f)

        // Same quantized coordinates come from the cache.
        assertSame(bolder, AxisVariationCache.withOffsets(rest, mapOf("wght" to 250.9f)))
    }

    @Test
    fun `offsets that miss the face or round to rest need no clone`() {
        val rest = variableFace("HankenGrotesk-VariableFont_wght.ttf")
        assertNull(AxisVariationCache.withOffsets(rest, mapOf("wdth" to 20f)))
        assertNull(AxisVariationCache.withOffsets(rest, mapOf("wght" to 0.01f)))
        assertNull(AxisVariationCache.withOffsets(rest, emptyMap()))
    }

    @Test
    fun `two axes vary independently`() {
        val rest = variableFace("Roboto-VariableFont_wdth_wght.ttf")
        val restWdth = rest.variations?.firstOrNull { it.tag == "wdth" }?.value
            ?: assertNotNull(rest.variationAxes?.single { it.tag == "wdth" }).defaultValue
        val narrow = assertNotNull(AxisVariationCache.withOffsets(rest, mapOf("wdth" to -15f)))
        assertEquals(restWdth - 15f, narrow.coordinate("wdth"), 0.5f)
    }

    @Test
    fun `native clones stay bounded over a long animation`() {
        val rest = variableFace("HankenGrotesk-VariableFont_wght.ttf")
        repeat(5_000) { frame ->
            AxisVariationCache.withOffsets(rest, mapOf("wght" to (frame % 1_600) * 0.5f - 400f))
        }
        assertTrue(
            AxisVariationCache.liveCount <= AxisVariationCache.CAPACITY + AxisVariationCache.RETIRED_LIMIT,
            "${AxisVariationCache.liveCount}",
        )
    }

    @Test
    fun `weight snaps to steps of four to eight units`() {
        val rest = variableFace("HankenGrotesk-VariableFont_wght.ttf")
        val axis = assertNotNull(rest.variationAxes?.single { it.tag == "wght" })
        val step = AxisVariationCache.stepFor(axis.minValue, axis.maxValue)
        assertTrue(step in 4f..8f, "wght step $step")
        // One axis takes fewer distinct values than the cache holds, so a wave never thrashes.
        assertTrue(AxisVariationCache.STEPS_PER_RANGE + 1 < AxisVariationCache.CAPACITY)
    }

    @Test
    fun `a per-character weight wave keeps hitting the cache`() {
        val rest = variableFace("HankenGrotesk-VariableFont_wght.ttf")
        val restWght = rest.variations?.firstOrNull { it.tag == "wght" }?.value
            ?: assertNotNull(rest.variationAxes?.single { it.tag == "wght" }).defaultValue
        val glyphs = 48
        val frames = 1_200
        // Every glyph sweeps the whole axis at its own phase: the worst case for distinct values.
        repeat(frames) { frame ->
            for (glyph in 0 until glyphs) {
                val phase = (frame / 60.0 + glyph / 12.0) * 2.0 * PI
                AxisVariationCache.withOffsets(rest, mapOf("wght" to (500f + 400f * sin(phase).toFloat()) - restWght))
            }
        }
        val lookups = AxisVariationCache.hits + AxisVariationCache.misses
        assertTrue(lookups > 0)
        // Only the first sweep clones; after that every frame is served from the cache.
        assertTrue(
            AxisVariationCache.misses <= AxisVariationCache.STEPS_PER_RANGE + 1,
            "misses ${AxisVariationCache.misses} of $lookups lookups",
        )
        assertTrue(AxisVariationCache.liveCount <= AxisVariationCache.CAPACITY, "${AxisVariationCache.liveCount}")
    }

    @Test
    fun `single-glyph pieces keep their OpenType substitutions`() {
        val rest = variableFace("HankenGrotesk-VariableFont_wght.ttf")
        val nominal = org.jetbrains.skia.Font(rest, 100f).use { it.getUTF32Glyph('g'.code) }
        val plain = ScrambleGlyphs.shapedSingleGlyph(
            "g", rest, 100f, null, VectorGlyphOutlineBuilder.parseShapingOptions(null, isRtl = false),
        )
        assertEquals(nominal, plain)
        // Hanken Grotesk swaps in a single-storey g under ss01.
        val alternate = ScrambleGlyphs.shapedSingleGlyph(
            "g", rest, 100f, "'ss01'", VectorGlyphOutlineBuilder.parseShapingOptions("'ss01'", isRtl = false),
        )
        assertNotNull(alternate)
        assertTrue(alternate != nominal, "ss01 should select an alternate g")
    }

    @Test
    fun `fonts whose glyphs change with their axes keep shaping every frame`() {
        // Montserrat swaps its dollar sign at heavy weights through GSUB FeatureVariations.
        assertTrue(ScrambleGlyphs.hasFeatureVariations(variableFace("Montserrat-VariableFont_wght.ttf")))
        assertTrue(!ScrambleGlyphs.hasFeatureVariations(variableFace("HankenGrotesk-VariableFont_wght.ttf")))
    }
}
