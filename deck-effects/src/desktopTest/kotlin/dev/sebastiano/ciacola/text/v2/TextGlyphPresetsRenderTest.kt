package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import dev.sebastiano.ciacola.document.TextTokenizer
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.effects.v2.MotionPresets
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

    private fun frames(
        effectId: String,
        kind: EffectBuildKind,
        args: EffectArgs,
        by: DeliveryBy = DeliveryBy.Character,
        family: String = "Inter",
    ): Frames {
        val resolver = MagicTextV2TestSupport.createBundledFontResolver()
        val measurer = MagicTextV2TestSupport.createMeasurer(density)
        val renderer = MagicTextV2Renderer()
        val config = MagicTextV2Config(fontResolver = resolver)
        val text = "Glyphs"
        val style = resolver.resolveTextStyle(
            family,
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
    fun `auroraFill draws the same pixels from a legacy fade, equal fade shares and the defaults`() {
        val colors = listOf(Color(0xFFFF3B30), Color(0xFF34C759), Color(0xFF0A84FF))
        fun aurora(extra: Map<String, Any>) =
            frames(TextGlyphPresetDeclarations.AURORA_FILL, EffectBuildKind.Emphasis, EffectArgs(mapOf("colors" to colors) + extra), by = DeliveryBy.Word)
        val defaults = aurora(emptyMap())
        val legacy = aurora(mapOf("fade" to TextGlyphPresetDeclarations.AURORA_DEFAULT_FADE))
        val split = aurora(mapOf("fadeIn" to TextGlyphPresetDeclarations.AURORA_DEFAULT_FADE, "fadeOut" to TextGlyphPresetDeclarations.AURORA_DEFAULT_FADE))
        val customLegacy = aurora(mapOf("fade" to 0.3f))
        val customSplit = aurora(mapOf("fadeIn" to 0.3f, "fadeOut" to 0.3f, "seamless" to false))
        for (t in listOf(0.05f, 0.1f, 0.5f, 0.9f, 0.97f)) {
            val elapsed = durationMs * t
            val base = defaults.render(elapsed)
            assertSame(base, legacy.render(elapsed), "legacy fade at $t")
            assertSame(base, split.render(elapsed), "equal shares at $t")
            assertSame(customLegacy.render(elapsed), customSplit.render(elapsed), "legacy 0.3 at $t")
        }
        // Different shares do change the frame inside the ramps.
        val longIn = aurora(mapOf("fadeIn" to 0.5f))
        assertDiffers(defaults.render(durationMs * 0.1f), longIn.render(durationMs * 0.1f), "a longer fade in")
    }

    @Test
    fun `hairlineBuild climbs out of the line box and lands on the resting text`() {
        val f = frames(TextGlyphPresetDeclarations.HAIRLINE_BUILD, EffectBuildKind.Enter, EffectArgs.Empty, by = DeliveryBy.Word)
        val mid = f.render(durationMs * 0.15f)
        assertDiffers(f.rest, mid, "rising frame")
        assertTrue(MagicTextV2TestSupport.countInkPixels(mid) < MagicTextV2TestSupport.countInkPixels(f.rest), "the mask hides the part still below the line")
        assertSame(f.rest, f.render(durationMs.toFloat()), "finished frame")
    }

    /**
     * The mask is each piece's own box plus padding, and that box can be taller than the 1 em
     * travel: a tall line height, several lines, or a whole node whose em is only a guess. With no
     * fade to hide what stays inside the mask, every delivery mode must draw nothing at its hidden
     * end.
     */
    @Test
    fun `hairlineBuild hides every delivery mode at the hidden ends under a tall line height`() {
        val resolver = MagicTextV2TestSupport.createBundledFontResolver()
        val measurer = MagicTextV2TestSupport.createMeasurer(density)
        val renderer = MagicTextV2Renderer()
        val config = MagicTextV2Config(fontResolver = resolver)
        // 48sp text in 96sp lines: each line box is 2 em tall.
        val style = resolver.resolveTextStyle(
            "Inter",
            TextStyle(color = Color.White, fontSize = 48.sp, lineHeight = 96.sp, fontWeight = FontWeight.Bold),
        )
        val text = "Hairline\nbuilds\nthree lines"
        val styled = StyledTextV2(AnnotatedString(text), style, maxWidthPx = 860)
        val canvasH = 640
        // The deck renderer delivers `by: "paragraph"` as line pieces (PartitionGranularity.Line).
        val modes = listOf(
            "whole" to (DeliveryBy.Whole to PartitionGranularity.Paragraph),
            "paragraph" to (DeliveryBy.Paragraph to PartitionGranularity.Line),
            "word" to (DeliveryBy.Word to PartitionGranularity.Word),
            "glyph" to (DeliveryBy.Character to PartitionGranularity.Character),
        )
        for ((mode, delivery) in modes) {
            val (by, granularity) = delivery
            // Every piece shares one slot, so all of them sit at the same progress.
            val slots = TextTokenizer.tokenizeForDelivery(text, by).associate { token ->
                token.address to PieceSlotV2(token.address, startMs = 0, endMs = durationMs, curve = CurveV2.Linear)
            }
            for (kind in listOf(EffectBuildKind.Enter, EffectBuildKind.Exit)) {
                val what = "$mode $kind"
                val build = TextContentV2.Build(
                    content = styled,
                    granularity = granularity,
                    effect = EffectCallV2(TextGlyphPresetDeclarations.HAIRLINE_BUILD, kind, EffectArgs.Empty, CurveV2.Linear),
                    schedule = PieceScheduleV2(totalDurationMs = durationMs, slots = slots, defaultCurve = CurveV2.Linear),
                    elapsedMs = 0f,
                )
                val plan = renderer.planBuild(build, measurer, density, config = config)
                assertTrue(plan.partition.wholeLayout.lineCount >= 3, "$what: the text spans several lines")
                if (by == DeliveryBy.Whole) {
                    assertTrue(plan.pieceTimings.isEmpty(), "$what: the build draws the whole node")
                } else {
                    assertTrue(plan.partition.admitted && plan.pieceTimings.isNotEmpty(), "$what: the build draws pieces")
                }
                fun render(elapsed: Float) = MagicTextV2TestSupport.renderCanvasToRgba(w, canvasH, density) {
                    drawBuildFrame(plan, build.copy(elapsedMs = elapsed), config)
                }
                val rest = MagicTextV2TestSupport.renderCanvasToRgba(w, canvasH, density) { drawText(plan.partition.wholeLayout) }
                assertTrue(MagicTextV2TestSupport.countInkPixels(rest) > 1_000, "$what: the resting text draws")
                val hidden = if (kind == EffectBuildKind.Enter) 0f else durationMs.toFloat()
                assertEquals(0, MagicTextV2TestSupport.countInkPixels(render(hidden)), "$what at its hidden end draws nothing")
                val shown = if (kind == EffectBuildKind.Enter) durationMs.toFloat() else 0f
                assertSame(rest, render(shown), "$what at its shown end is the resting text")
                val mid = if (kind == EffectBuildKind.Enter) 0.2f else 0.8f
                assertDiffers(rest, render(durationMs * mid), "$what mid-travel")
            }
        }
    }

    /**
     * A steady `tint` override sends a piece through [PieceTint]'s cached raster once its transform
     * holds. That raster holds the plain glyphs, so glyph paint must keep drawing in a layer.
     */
    private fun withSteadyTint(args: EffectArgs): EffectArgs =
        EffectArgs(args.values + (MotionPresets.CHANNELS_ARG to mapOf("tint" to MotionChannelSpec(from = 0.5, to = 0.5))))

    @Test
    fun `outlineDraw keeps tracing under a tint override`() {
        PieceTint.clearForTests()
        val args = withSteadyTint(EffectArgs(mapOf("strokeWidth" to 0.04f)))
        val f = frames(TextGlyphPresetDeclarations.OUTLINE_DRAW, EffectBuildKind.Enter, args)
        val restInk = MagicTextV2TestSupport.countInkPixels(f.rest)
        // Consecutive frames: the second and later ones would reach the tint cache.
        val tracing = listOf(0.30f, 0.32f, 0.34f, 0.36f).map { f.render(durationMs * it) }
        for ((i, frame) in tracing.withIndex()) {
            assertDiffers(f.rest, frame, "tinted tracing frame $i")
            assertTrue(MagicTextV2TestSupport.countInkPixels(frame) < restInk, "tinted frame $i is still an outline, not filled text")
        }
        assertDiffers(tracing[1], tracing[3], "the trace keeps growing")
    }

    @Test
    fun `auroraFill keeps drifting under a tint override`() {
        PieceTint.clearForTests()
        val colors = listOf(Color(0xFFFF3B30), Color(0xFF34C759), Color(0xFF0A84FF))
        val args = withSteadyTint(EffectArgs(mapOf("colors" to colors, "speed" to 4f, "fade" to 0f)))
        val f = frames(TextGlyphPresetDeclarations.AURORA_FILL, EffectBuildKind.Emphasis, args, by = DeliveryBy.Word)
        val drifting = listOf(0.40f, 0.45f, 0.50f, 0.55f).map { f.render(durationMs * it) }
        for ((i, frame) in drifting.withIndex()) assertDiffers(f.rest, frame, "tinted aurora frame $i")
        for (i in 1 until drifting.size) assertDiffers(drifting[i - 1], drifting[i], "the lights move between frames ${i - 1} and $i")
    }

    private fun withChannel(args: EffectArgs, channel: String, value: Double): EffectArgs =
        EffectArgs(args.values + (MotionPresets.CHANNELS_ARG to mapOf(channel to MotionChannelSpec(from = value, to = value))))

    @Test
    fun `outlineDraw strokes the axis-varied glyphs`() {
        val args = EffectArgs(mapOf("strokeColor" to Color(0xFFFF3B30), "strokeWidth" to 0.04f))
        val id = TextGlyphPresetDeclarations.OUTLINE_DRAW
        val plain = frames(id, EffectBuildKind.Enter, args, family = "HankenGrotesk")
        val f = frames(id, EffectBuildKind.Enter, withChannel(args, "axis.wght", -300.0), family = "HankenGrotesk")
        val restInk = MagicTextV2TestSupport.countInkPixels(f.rest)
        val tracing = listOf(0.30f, 0.32f, 0.34f, 0.36f).map { f.render(durationMs * it) }
        for ((i, frame) in tracing.withIndex()) {
            assertDiffers(f.rest, frame, "axis tracing frame $i")
            assertTrue(MagicTextV2TestSupport.countColoredNonGrayscalePixels(frame) > 200, "axis frame $i shows the red stroke")
            assertTrue(MagicTextV2TestSupport.countInkPixels(frame) < restInk, "axis frame $i is still an outline, not filled text")
        }
        assertDiffers(tracing[0], tracing[3], "the trace keeps growing")
        // The lighter weight is traced, not the paragraph's own glyphs.
        assertDiffers(plain.render(durationMs * 0.36f), tracing[3], "the axis-varied outline")
    }

    @Test
    fun `auroraFill lights the scrambled glyphs`() {
        val colors = listOf(Color(0xFFFF3B30), Color(0xFF34C759), Color(0xFF0A84FF))
        val args = EffectArgs(mapOf("colors" to colors, "speed" to 4f, "fade" to 0f))
        val id = TextGlyphPresetDeclarations.AURORA_FILL
        val plain = frames(id, EffectBuildKind.Emphasis, args, by = DeliveryBy.Word)
        val f = frames(id, EffectBuildKind.Emphasis, withChannel(args, "scramble", 1.0), by = DeliveryBy.Word)
        val drifting = listOf(0.40f, 0.45f, 0.50f, 0.55f).map { f.render(durationMs * it) }
        for ((i, frame) in drifting.withIndex()) {
            assertDiffers(f.rest, frame, "scrambled aurora frame $i")
            assertTrue(MagicTextV2TestSupport.countColoredNonGrayscalePixels(frame) > 1_000, "scrambled frame $i shows the lights")
        }
        for (i in 1 until drifting.size) assertDiffers(drifting[i - 1], drifting[i], "the lights move between frames ${i - 1} and $i")
        // The substitute glyphs carry the lights, not the paragraph's own glyphs.
        assertDiffers(plain.render(durationMs * 0.40f), drifting[0], "the scrambled aurora")
    }
}
