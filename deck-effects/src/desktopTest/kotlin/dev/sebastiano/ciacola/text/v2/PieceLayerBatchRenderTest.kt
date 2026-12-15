package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import dev.sebastiano.ciacola.document.TextTokenizer
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.text.v2.MagicTextV2Renderer.Companion.drawBuildFrame
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface

/**
 * Pieces that share one offscreen layer ([PieceLayerBatch]) draw the same pixels as pieces that
 * each open their own. Every preset whose pieces can share a layer renders a busy paragraph, word
 * by word and all at once, at several points of its build, with sharing on and off, on the CPU
 * raster backend and on the host's GPU backend when it has one.
 */
class PieceLayerBatchRenderTest {

    private val density = Density(2f)
    private val w = 1200
    private val h = 420
    private val durationMs = 1000
    private val times = floatArrayOf(0.03f, 0.08f, 0.25f, 0.5f, 0.8f, 0.95f)

    @AfterTest
    fun restore() {
        PieceLayerBatch.enabled = true
        PieceTint.layerOnlyForTests = false
        PieceTint.clearForTests()
    }


    @Test
    fun fontCycle() = assertBatchedMatches(
        MotionPresetDeclarations.FONT_CYCLE,
        EffectArgs(mapOf("fonts" to "JetBrainsMono, HankenGrotesk")),
    )

    @Test
    fun scramble() = assertBatchedMatches(MotionPresetDeclarations.SCRAMBLE)

    @Test
    fun outlineDraw() = assertBatchedMatches(TextGlyphPresetDeclarations.OUTLINE_DRAW)

    @Test
    fun auroraFill() = assertBatchedMatches(TextGlyphPresetDeclarations.AURORA_FILL, kind = EffectBuildKind.Emphasis)

    @Test
    fun `colorPulse with the tint raster`() =
        assertBatchedMatches(MotionPresetDeclarations.COLOR_PULSE, kind = EffectBuildKind.Emphasis, expectBatches = null)

    // The presets below keep one layer per piece: sharing one would move pixels. The ripple
    // depends on where each piece's layer sits inside a pixel, a scaled piece can round its glyphs
    // differently, and the GPU resamples a piece's own layer under perspective. These cases check
    // that the frames still match the per-piece path exactly.

    @Test
    fun `liquid keeps its own layers`() =
        assertBatchedMatches(MotionPresetDeclarations.LIQUID, expectBatches = false)

    @Test
    fun `liquid by character keeps its own layers`() =
        assertBatchedMatches(MotionPresetDeclarations.LIQUID, by = DeliveryBy.Character, expectBatches = false)

    // The cached tint raster takes over from the layer once a piece holds still, which this
    // test's repeated frames do: force the layer path.
    @Test
    fun `fromDarkness keeps its own layers`() {
        PieceTint.layerOnlyForTests = true
        assertBatchedMatches(BuildEffects.FROM_DARKNESS, expectBatches = false)
    }

    @Test
    fun `drum keeps its own layers`() = assertBatchedMatches(MotionPresetDeclarations.DRUM, expectBatches = false)

    @Test
    fun `flip keeps its own layers`() = assertBatchedMatches(MotionPresetDeclarations.FLIP, expectBatches = false)

    @Test
    fun `scramble by character`() = assertBatchedMatches(MotionPresetDeclarations.SCRAMBLE, by = DeliveryBy.Character)

    private fun assertBatchedMatches(
        effectId: String,
        args: EffectArgs = EffectArgs.Empty,
        kind: EffectBuildKind = EffectBuildKind.Enter,
        by: DeliveryBy = DeliveryBy.Word,
        expectBatches: Boolean? = true,
    ) {
        PieceTint.clearForTests()
        val resolver = MagicTextV2TestSupport.createBundledFontResolver()
        val measurer = MagicTextV2TestSupport.createMeasurer(density)
        val renderer = MagicTextV2Renderer()
        val config = MagicTextV2Config(fontResolver = resolver, stageSizeForEffects = Size(1920f, 1080f))
        val text = if (by == DeliveryBy.Character) {
            "Every letter moves at once"
        } else {
            List(60) { "word%02d".format(it) }.joinToString(" ")
        }
        val (fontSize, lineHeight) = if (by == DeliveryBy.Character) 44.sp to 52.sp else 16.sp to 22.sp
        val style = resolver.resolveTextStyle(
            "Inter",
            TextStyle(color = Color.White, fontSize = fontSize, lineHeight = lineHeight, fontWeight = FontWeight.Bold),
        )
        val styled = StyledTextV2(AnnotatedString(text), style, maxWidthPx = w - 40)
        val slots = TextTokenizer.tokenizeForDelivery(text, by).associate { token ->
            token.address to PieceSlotV2(token.address, startMs = 0, endMs = durationMs, curve = CurveV2.Linear)
        }
        val build = TextContentV2.Build(
            content = styled,
            granularity = if (by == DeliveryBy.Character) PartitionGranularity.Character else PartitionGranularity.Word,
            effect = EffectCallV2(effectId, kind, args, CurveV2.Linear),
            schedule = PieceScheduleV2(totalDurationMs = durationMs, slots = slots, defaultCurve = CurveV2.Linear),
            elapsedMs = 0f,
        )
        val plan = renderer.planBuild(build, measurer, density, config = config)
        assertTrue(plan.partition.admitted && plan.pieceTimings.size > 10, "$effectId must render per piece")

        val frame: (Float) -> (DrawScope.() -> Unit) = { t ->
            { drawBuildFrame(plan, build.copy(elapsedMs = durationMs * t), config) }
        }
        val gpu = GpuBackend.forHost(System.getProperty("os.name").orEmpty())
        val gpuAvailable = probeHardwareGpu(gpu).description != null
        val before = PieceLayerBatch.batchedPiecesForTests
        for (t in times) {
            compare(effectId, "CPU", t) { batched ->
                PieceLayerBatch.enabled = batched
                MagicTextV2TestSupport.renderCanvasToRgba(w, h, density, block = frame(t))
            }
            if (gpuAvailable) {
                compare(effectId, gpu.label, t) { batched ->
                    PieceLayerBatch.enabled = batched
                    gpu.withDirectContext { ctx ->
                        val surface = Surface.makeRenderTarget(ctx, false, ImageInfo.makeN32Premul(w, h))
                            ?: error("no GPU render target")
                        try {
                            surface.canvas.clear(0)
                            CanvasDrawScope().draw(density, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(w.toFloat(), h.toFloat()), frame(t))
                            ctx.flushAndSubmit(surface, syncCpu = true)
                            MagicTextV2TestSupport.readSurfaceRgba(surface, w, h)
                        } finally {
                            surface.close()
                        }
                    }
                }
            }
        }
        if (expectBatches == true) {
            assertTrue(PieceLayerBatch.batchedPiecesForTests > before, "$effectId never shared a layer, so this test compared nothing")
        } else if (expectBatches == false) {
            assertEquals(before, PieceLayerBatch.batchedPiecesForTests, "$effectId must keep one layer per piece")
        }
    }

    private fun compare(effectId: String, backend: String, t: Float, render: (batched: Boolean) -> ByteArray) {
        // Each side twice, so a cache filled by the first draw (the tint raster) cannot differ.
        render(false)
        val separate = render(false)
        render(true)
        val shared = render(true)
        assertTrue(MagicTextV2TestSupport.countInkPixels(separate) > 0 || t < 0.1f, "$effectId at $t ($backend) drew nothing")
        val diff = MagicTextV2TestSupport.compareRgba(separate, shared, tolerance = 2)
        assertEquals(0, diff.differingPixelsOverTol, "$effectId at $t ($backend): shared layers differ, max delta ${diff.maxDelta}")
    }
}
