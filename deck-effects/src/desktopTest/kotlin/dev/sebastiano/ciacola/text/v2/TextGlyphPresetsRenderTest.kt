package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import dev.sebastiano.ciacola.document.TextTokenizer
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.text.v2.MagicTextV2Renderer.Companion.drawBuildFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Headless renders of the glyph presets through the production text renderer: a mid-animation
 * frame differs from the resting text, the finished frame matches it, and the same time renders
 * the same pixels.
 */
class TextGlyphPresetsRenderTest {

    private val density = Density(2f)
    private val w = 900
    private val h = 240
    private val durationMs = 1000

    private class Frames(val rest: ByteArray, val render: (Float) -> ByteArray)

    private fun frames(effectId: String, kind: EffectBuildKind, args: EffectArgs, by: DeliveryBy = DeliveryBy.Character): Frames {
        val resolver = MagicTextV2TestSupport.createBundledFontResolver()
        val measurer = MagicTextV2TestSupport.createMeasurer(density)
        val renderer = MagicTextV2Renderer()
        val config = MagicTextV2Config(fontResolver = resolver)
        val text = "Glyphs"
        val style = resolver.resolveTextStyle(
            "Inter",
            TextStyle(color = Color.White, fontSize = 64.sp, lineHeight = 76.sp, fontWeight = FontWeight.Bold),
        )
        val styled = StyledTextV2(AnnotatedString(text), style, maxWidthPx = 860)
        val slots = TextTokenizer.tokenizeForDelivery(text, by).associate { token ->
            token.address to PieceSlotV2(token.address, startMs = 0, endMs = durationMs, curve = CurveV2.Linear)
        }
        val granularity = when (by) {
            DeliveryBy.Paragraph -> PartitionGranularity.Paragraph
            DeliveryBy.Word -> PartitionGranularity.Word
            else -> PartitionGranularity.Character
        }
        val build = TextContentV2.Build(
            content = styled,
            granularity = granularity,
            effect = EffectCallV2(effectId, kind, args, CurveV2.Linear),
            schedule = PieceScheduleV2(totalDurationMs = durationMs, slots = slots, defaultCurve = CurveV2.Linear),
            elapsedMs = 0f,
        )
        val plan = renderer.planBuild(build, measurer, density, config = config)
        assertTrue(plan.partition.admitted && plan.pieceTimings.isNotEmpty(), "$effectId must render per piece")
        val rest = MagicTextV2TestSupport.renderCanvasToRgba(w, h, density) { drawText(plan.partition.wholeLayout) }
        return Frames(rest) { elapsed ->
            MagicTextV2TestSupport.renderCanvasToRgba(w, h, density) { drawBuildFrame(plan, build.copy(elapsedMs = elapsed), config) }
        }
    }

    private fun assertDiffers(a: ByteArray, b: ByteArray, what: String) {
        val diff = MagicTextV2TestSupport.compareRgba(a, b, tolerance = 8)
        assertTrue(diff.differingPixelsOverTol > 200, "$what: only ${diff.differingPixelsOverTol} pixels differ")
    }

    private fun assertSame(a: ByteArray, b: ByteArray, what: String) {
        val diff = MagicTextV2TestSupport.compareRgba(a, b, tolerance = 2)
        assertEquals(0, diff.differingPixelsOverTol, "$what: max delta ${diff.maxDelta}")
    }

    @Test
    fun `outlineDraw strokes the glyphs mid-build and lands on the resting text`() {
        val args = EffectArgs(mapOf("strokeColor" to Color(0xFFFF3B30), "strokeWidth" to 0.04f))
        val f = frames(TextGlyphPresetDeclarations.OUTLINE_DRAW, EffectBuildKind.Enter, args)
        val tracing = f.render(durationMs * 0.35f)
        assertDiffers(f.rest, tracing, "tracing frame")
        assertTrue(MagicTextV2TestSupport.countColoredNonGrayscalePixels(tracing) > 200, "the red stroke shows")
        assertTrue(
            MagicTextV2TestSupport.countInkPixels(tracing) < MagicTextV2TestSupport.countInkPixels(f.rest),
            "a partly traced outline covers less than the filled text",
        )
        assertSame(f.render(durationMs * 0.35f), tracing, "same time, same frame")
        assertSame(f.rest, f.render(durationMs.toFloat()), "finished frame")
    }

    @Test
    fun `auroraFill colours the glyphs mid-build and settles to the resting text`() {
        val args = EffectArgs(mapOf("colors" to listOf(Color(0xFFFF3B30), Color(0xFF34C759), Color(0xFF0A84FF)), "fade" to 0.1f))
        val f = frames(TextGlyphPresetDeclarations.AURORA_FILL, EffectBuildKind.Emphasis, args, by = DeliveryBy.Word)
        val mid = f.render(durationMs * 0.5f)
        assertDiffers(f.rest, mid, "aurora frame")
        assertEquals(0, MagicTextV2TestSupport.countColoredNonGrayscalePixels(f.rest))
        assertTrue(MagicTextV2TestSupport.countColoredNonGrayscalePixels(mid) > 1_000, "the glyphs show the lights")
        // Same glyph coverage: the aurora only recolours the ink.
        val inkDelta = MagicTextV2TestSupport.countInkPixels(mid) - MagicTextV2TestSupport.countInkPixels(f.rest)
        assertTrue(kotlin.math.abs(inkDelta) < 50, "ink coverage changed by $inkDelta")
        assertDiffers(mid, f.render(durationMs * 0.3f), "the field drifts over time")
        assertSame(f.render(durationMs * 0.5f), mid, "same time, same frame")
        assertSame(f.rest, f.render(durationMs.toFloat()), "finished frame")
    }

    @Test
    fun `hairlineBuild climbs out of the line box and lands on the resting text`() {
        val f = frames(TextGlyphPresetDeclarations.HAIRLINE_BUILD, EffectBuildKind.Enter, EffectArgs.Empty, by = DeliveryBy.Word)
        val mid = f.render(durationMs * 0.15f)
        assertDiffers(f.rest, mid, "rising frame")
        assertTrue(MagicTextV2TestSupport.countInkPixels(mid) < MagicTextV2TestSupport.countInkPixels(f.rest), "the mask hides the part still below the line")
        assertSame(f.rest, f.render(durationMs.toFloat()), "finished frame")
    }
}
