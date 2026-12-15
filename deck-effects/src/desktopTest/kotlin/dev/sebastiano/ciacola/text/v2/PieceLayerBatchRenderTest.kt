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
import dev.sebastiano.ciacola.document.MotionChannelNames
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import dev.sebastiano.ciacola.document.TextTokenizer
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.effects.v2.MotionPresets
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
 *
 * Two presets accept a small, bounded difference, and their cases state it: liquid puts its ripple
 * layers on whole pixels ([LayerSnap]), and from darkness shares layers between scaled pieces.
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
        LayerSnap.enabled = true
        PieceLayerBatch.unboundedLayersForTests = false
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

    // Liquid's shared ripple layer equals its separate ripple layers exactly: both sit on whole
    // pixels. Against the unsnapped layers of earlier versions, the ripple's edge pixels move a
    // little; the bound below is that measured difference, rounded up.

    @Test
    fun liquid() = assertBatchedMatches(MotionPresetDeclarations.LIQUID)

    @Test
    fun `liquid by character`() = assertBatchedMatches(MotionPresetDeclarations.LIQUID, by = DeliveryBy.Character)

    @Test
    fun `liquid against unsnapped layers`() = assertBatchedMatches(
        MotionPresetDeclarations.LIQUID,
        reference = Reference.Unsnapped,
        bound = LIQUID_BOUND,
    )

    @Test
    fun `liquid by character against unsnapped layers`() = assertBatchedMatches(
        MotionPresetDeclarations.LIQUID,
        by = DeliveryBy.Character,
        reference = Reference.Unsnapped,
        bound = LIQUID_CHARACTER_BOUND,
    )

    // Scaled pieces with a colour matrix share a layer. A layer's integer origin can move a scaled
    // glyph into the neighbouring quarter-pixel position, and a shared layer starts somewhere else
    // than each piece's own layer. Started at the same origin, both draw the same pixels; against
    // the bounded separate layers, one glyph can sit a quarter pixel over. The cached tint raster
    // takes over from the layer once a piece holds still, which this test's repeated frames do:
    // force the layer path.
    @Test
    fun `fromDarkness matches separate layers at the same origin`() {
        PieceTint.layerOnlyForTests = true
        assertBatchedMatches(BuildEffects.FROM_DARKNESS, reference = Reference.SameOrigin)
    }

    @Test
    fun `fromDarkness by character matches separate layers at the same origin`() {
        PieceTint.layerOnlyForTests = true
        assertBatchedMatches(BuildEffects.FROM_DARKNESS, by = DeliveryBy.Character, reference = Reference.SameOrigin)
    }

    @Test
    fun fromDarkness() {
        PieceTint.layerOnlyForTests = true
        assertBatchedMatches(BuildEffects.FROM_DARKNESS, bound = FROM_DARKNESS_BOUND)
    }

    @Test
    fun `fromDarkness by character`() {
        PieceTint.layerOnlyForTests = true
        assertBatchedMatches(BuildEffects.FROM_DARKNESS, by = DeliveryBy.Character, bound = FROM_DARKNESS_CHARACTER_BOUND)
    }

    // Drum and flip keep one layer per piece: under perspective the GPU resamples a piece's own
    // layer differently from a shared one.

    @Test
    fun `drum keeps its own layers`() = assertBatchedMatches(MotionPresetDeclarations.DRUM, expectBatches = false)

    @Test
    fun `flip keeps its own layers`() = assertBatchedMatches(MotionPresetDeclarations.FLIP, expectBatches = false)

    // A ripple with a tint (a `channels` override) must keep its ripple: the cached tint raster
    // has none, so a rippling piece never takes it, shared or not.
    @Test
    fun `liquid with a tint keeps its ripple`() {
        val tinted = liquidWithTint(amount = 0.2)
        assertBatchedMatches(MotionPresetDeclarations.LIQUID, args = tinted)
        val flat = liquidWithTint(amount = 0.0)
        PieceTint.clearForTests()
        val rippling = renderTwice(frameFor(MotionPresetDeclarations.LIQUID, tinted)(0.25f))
        val still = renderTwice(frameFor(MotionPresetDeclarations.LIQUID, flat)(0.25f))
        val diff = MagicTextV2TestSupport.compareRgba(still, rippling, tolerance = 2)
        assertTrue(diff.differingPixelsOverTol > 1_000, "the ripple is missing: only ${diff.differingPixelsOverTol} pixels moved")
    }

    private fun liquidWithTint(amount: Double): EffectArgs = EffectArgs.of(
        "amount" to amount.toFloat(),
        MotionPresets.CHANNELS_ARG to mapOf(MotionChannelNames.TINT to MotionChannelSpec(from = 0.6, to = 0.6)),
    )

    private fun renderTwice(block: DrawScope.() -> Unit): ByteArray {
        // The second draw is the one the cached tint raster could take over.
        MagicTextV2TestSupport.renderCanvasToRgba(w, h, density, block = block)
        return MagicTextV2TestSupport.renderCanvasToRgba(w, h, density, block = block)
    }

    @Test
    fun `scramble by character`() = assertBatchedMatches(MotionPresetDeclarations.SCRAMBLE, by = DeliveryBy.Character)

    /** Plans [effectId] over the test text and returns the frame drawer for a build time `0..1`. */
    private fun frameFor(
        effectId: String,
        args: EffectArgs,
        kind: EffectBuildKind = EffectBuildKind.Enter,
        by: DeliveryBy = DeliveryBy.Word,
    ): (Float) -> (DrawScope.() -> Unit) {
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
        return { t -> { drawBuildFrame(plan, build.copy(elapsedMs = durationMs * t), config) } }
    }

    private fun assertBatchedMatches(
        effectId: String,
        args: EffectArgs = EffectArgs.Empty,
        kind: EffectBuildKind = EffectBuildKind.Enter,
        by: DeliveryBy = DeliveryBy.Word,
        expectBatches: Boolean? = true,
        reference: Reference = Reference.Separate,
        bound: Bound = Bound.EXACT,
    ) {
        PieceTint.clearForTests()
        val frame = frameFor(effectId, args, kind, by)
        val gpu = GpuBackend.forHost(System.getProperty("os.name").orEmpty())
        val gpuAvailable = probeHardwareGpu(gpu).description != null
        val before = PieceLayerBatch.batchedPiecesForTests
        for (t in times) {
            compare(effectId, "CPU", t, bound) { batched ->
                reference.select(batched)
                MagicTextV2TestSupport.renderCanvasToRgba(w, h, density, block = frame(t))
            }
            if (gpuAvailable) {
                compare(effectId, gpu.label, t, bound) { batched ->
                    reference.select(batched)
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

    private fun compare(effectId: String, backend: String, t: Float, bound: Bound, render: (batched: Boolean) -> ByteArray) {
        // Each side twice, so a cache filled by the first draw (the tint raster) cannot differ.
        render(false)
        val separate = render(false)
        render(true)
        val shared = render(true)
        assertTrue(MagicTextV2TestSupport.countInkPixels(separate) > 0 || t < 0.1f, "$effectId at $t ($backend) drew nothing")
        val diff = MagicTextV2TestSupport.compareRgba(separate, shared, tolerance = 2)
        assertTrue(
            diff.differingPixelsOverTol <= bound.maxPixelsOverTolerance && diff.maxDelta <= bound.maxDelta,
            "$effectId at $t ($backend): ${diff.differingPixelsOverTol} pixels over tolerance 2, max delta ${diff.maxDelta}; allowed $bound",
        )
    }

    /** What the shared frame is compared with. */
    enum class Reference {
        /** One layer per piece, as drawn now. */
        Separate,

        /** One layer per piece without [LayerSnap], as earlier versions drew ripples. */
        Unsnapped,

        /** One layer per piece, with every layer, shared or not, starting at the canvas origin. */
        SameOrigin;

        fun select(shared: Boolean) {
            PieceLayerBatch.enabled = shared
            LayerSnap.enabled = shared || this != Unsnapped
            PieceLayerBatch.unboundedLayersForTests = this == SameOrigin
        }
    }

    /** At most [maxPixelsOverTolerance] pixels may differ by more than 2 levels, none by more than [maxDelta]. */
    data class Bound(val maxPixelsOverTolerance: Int, val maxDelta: Int) {
        companion object {
            val EXACT = Bound(maxPixelsOverTolerance = 0, maxDelta = 255)
        }
    }

    // Worst frame of the six, tolerance 2, 1200 x 420 frame. Measured on macOS (CPU raster and
    // Metal) and on Linux (CPU raster, FreeType); other platforms use the Linux bounds. Each
    // bound adds a little headroom to the measured value.
    private companion object {
        val isMac = System.getProperty("os.name").orEmpty().startsWith("Mac")

        /** macOS: 50,911 px (Metal, t = 0.25), max delta 130. Linux: 52,022 px, max delta 153 (t = 0.5). */
        val LIQUID_BOUND = if (isMac) Bound(52_000, 135) else Bound(54_000, 160)

        /** macOS: 6,957 px (Metal, t = 0.5), max delta 146 (t = 0.8). Linux: 7,489 px (t = 0.5), max delta 111. */
        val LIQUID_CHARACTER_BOUND = if (isMac) Bound(7_200, 150) else Bound(7_800, 120)

        /**
         * One glyph a quarter pixel over. macOS: 22 px, max delta 4 (t = 0.08). Linux: 103 px, max
         * delta 115 (t = 0.95), all inside one "2". Bounded and unbounded separate layers differ by
         * exactly the same pixels.
         */
        val FROM_DARKNESS_BOUND = if (isMac) Bound(30, 6) else Bound(120, 125)

        /** Measured: no pixel over tolerance on either platform. */
        val FROM_DARKNESS_CHARACTER_BOUND = Bound(10, 6)
    }
}
