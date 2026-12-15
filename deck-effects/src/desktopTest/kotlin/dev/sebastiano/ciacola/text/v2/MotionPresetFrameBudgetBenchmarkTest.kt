package dev.sebastiano.ciacola.text.v2

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.EffectCall
import dev.sebastiano.ciacola.StyledText
import dev.sebastiano.ciacola.TextBuildKind
import dev.sebastiano.ciacola.TextContent
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.PieceSchedule
import dev.sebastiano.ciacola.document.Slot
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import dev.sebastiano.ciacola.document.TextTokenizer
import dev.sebastiano.ciacola.document.render.onComposeUiThread
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface

/**
 * Frame-time budget for the motion presets on busy slides, through the production composable path
 * at 1920×1080 (density 2). Every piece animates at once, which is the worst case a staggered build
 * can reach. Runs on the host's GPU backend against the 60 fps budget when a hardware GPU is
 * present, and on the CPU raster backend as a software reference. The p95 budgets are enforced as
 * [FrameBudgets] describes; the recomposition check always is.
 */
class MotionPresetFrameBudgetBenchmarkTest {

    private data class Fixture(val name: String, val frames: Array<TextContent>)

    private data class FrameTimes(val p50Ms: Double, val p95Ms: Double, val maxMs: Double, val recompositions: Int)

    @Test
    fun dissolveBaseline() = benchmark(BuildEffects.DISSOLVE)

    @Test
    fun scramble() = benchmark(MotionPresetDeclarations.SCRAMBLE)

    @Test
    fun outlineDraw() = benchmark(TextGlyphPresetDeclarations.OUTLINE_DRAW)

    // Like liquid, the aurora is a runtime shader: its CPU run is reported only.
    @Test
    fun auroraFill() = benchmark(TextGlyphPresetDeclarations.AURORA_FILL, cpuBudgeted = false, kind = TextBuildKind.Action)

    @Test
    fun hairlineBuild() = benchmark(TextGlyphPresetDeclarations.HAIRLINE_BUILD)

    @Test
    fun fontCycle() = benchmark(MotionPresetDeclarations.FONT_CYCLE, EffectArgs(mapOf("fonts" to "JetBrainsMono, HankenGrotesk")))

    @Test
    fun drum() = benchmark(MotionPresetDeclarations.DRUM)

    @Test
    fun flip() = benchmark(MotionPresetDeclarations.FLIP)

    // A runtime shader runs on the CPU raster backend through Skia's software pipeline, far slower
    // than on any GPU; the app always draws liquid on the GPU, so its CPU run is reported only.
    @Test
    fun liquid() = benchmark(MotionPresetDeclarations.LIQUID, cpuBudgeted = false)

    @Test
    fun pulse() = benchmark(MotionPresetDeclarations.PULSE, kind = TextBuildKind.Action)

    @Test
    fun spin() = benchmark(MotionPresetDeclarations.SPIN, kind = TextBuildKind.Action)

    @Test
    fun shake() = benchmark(MotionPresetDeclarations.SHAKE, EffectArgs(mapOf("shape" to "noise")), kind = TextBuildKind.Action)

    @Test
    fun colorPulse() = benchmark(MotionPresetDeclarations.COLOR_PULSE, kind = TextBuildKind.Action)

    // A brightness matrix while the scale changes every frame: the colour-matrix pieces stay on
    // the layer path rather than repainting a cached raster each frame.
    @Test
    fun fromDarkness() = benchmark(BuildEffects.FROM_DARKNESS)

    /**
     * Renders [effectId] on a 300-word body paragraph by word and on a large headline by character,
     * with every piece animating at once, and checks the p95 frame time against the budget.
     */
    private fun benchmark(
        effectId: String,
        args: EffectArgs = EffectArgs.Empty,
        cpuBudgeted: Boolean = true,
        kind: TextBuildKind = TextBuildKind.In,
    ) {
        MagicTextV2TestSupport.ensureComposeRegistered()
        val resolver = MagicTextV2TestSupport.createBundledFontResolver()
        val density = Density(2f)
        val config = MagicTextV2Config(fontResolver = resolver, stageSizeForEffects = Size(1920f, 1080f))
        val body = resolver.resolveTextStyle("Inter", TextStyle(color = Color.White, fontSize = 16.sp, lineHeight = 22.sp))
        val headline = resolver.resolveTextStyle(
            "Inter",
            TextStyle(color = Color.White, fontSize = 72.sp, lineHeight = 84.sp, fontWeight = FontWeight.Bold),
        )
        val bodyText = StyledText(AnnotatedString(List(300) { "word%03d".format(it) }.joinToString(" ")), body, maxWidth = 1820f)
        val headlineText = StyledText(
            AnnotatedString("Every letter moves at once on this very busy headline slide"),
            headline,
            maxWidth = 1820f,
        )
        val fixtures = listOf(
            Fixture("300 words", buildFrames(bodyText, DeliveryBy.Word, effectId, args, kind)),
            Fixture("headline chars", buildFrames(headlineText, DeliveryBy.Character, effectId, args, kind)),
        )

        val osName = System.getProperty("os.name").orEmpty()
        val gpuBackend = GpuBackend.forHost(osName)
        val gpuProbe = probeHardwareGpu(gpuBackend)
        // GPU first: it is what the app draws with, so its numbers matter most.
        val backends = buildList<Pair<String, GpuBackend?>> {
            if (gpuProbe.description != null) add(gpuBackend.label to gpuBackend)
            add("CPU" to null)
        }

        val report = StringBuilder("\n=== $effectId frame budget (1920x1080, density 2, all pieces animating) ===\n")
        report.append("  GPU  : ${gpuProbe.description ?: "none (${gpuProbe.skipReason})"}\n")
        val failures = mutableListOf<String>()
        for ((backendName, gpu) in backends) {
            // Same budgets as the production benchmark: 60 fps on the GPU the app draws with, and a
            // looser software reference on the CPU raster backend.
            val budgetMs = FrameBudgets.budgetMs(gpu)
            for (fixture in fixtures) {
                // The scene and its GPU context live on the event thread, so Compose's delayed rect
                // callbacks cannot run during a frame. Only the frames inside measure() are timed.
                val t = onComposeUiThread {
                    if (gpu == null) {
                        measure(fixture, null, config, density)
                    } else {
                        gpu.withDirectContext { ctx -> measure(fixture, ctx, config, density) }
                    }
                }
                report.append(
                    String.format(
                        Locale.US,
                        "  [%-6s] %-16s | p50=%6.3f ms p95=%6.3f ms max=%7.3f ms\n",
                        backendName,
                        fixture.name,
                        t.p50Ms,
                        t.p95Ms,
                        t.maxMs,
                    ),
                )
                assertEquals(1, t.recompositions, "$effectId ${fixture.name} ($backendName) must not recompose on frame updates")
                if (t.p95Ms >= budgetMs && (gpu != null || cpuBudgeted)) {
                    failures += "$effectId ${fixture.name} ($backendName) p95=%.3f ms over %.2f ms".format(Locale.US, t.p95Ms, budgetMs)
                }
            }
        }
        println(report)
        FrameBudgets.check(failures, report)
    }

    private fun buildFrames(
        text: StyledText,
        by: DeliveryBy,
        effectId: String,
        args: EffectArgs,
        kind: TextBuildKind,
    ): Array<TextContent> {
        val durationMs = 900
        val slots = TextTokenizer.tokenizeForDelivery(text.text.text, by).map { token ->
            Slot(address = token.address, startMs = 0, durationMs = durationMs, curve = Curve.Linear, phase = SlotPhase.Enter)
        }
        val schedule = PieceSchedule(slots)
        val effect = EffectCall(effectId = effectId, args = args)
        return Array(FRAMES) { f ->
            TextContent.Build(
                text = text,
                by = by,
                effect = effect,
                kind = kind,
                schedule = schedule,
                localMs = (f + 1f) / (FRAMES + 1f) * durationMs,
            )
        }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun measure(fixture: Fixture, gpuContext: DirectContext?, config: MagicTextV2Config, density: Density): FrameTimes {
        val renderer = MagicTextV2Renderer()
        val frameIdx = mutableIntStateOf(0)
        var recompositions = 0
        val surface = if (gpuContext != null) {
            Surface.makeRenderTarget(gpuContext, false, ImageInfo.makeN32Premul(1920, 1080))
                ?: error("Failed to create a 1920x1080 GPU render target")
        } else {
            Surface.makeRasterN32Premul(1920, 1080)
        }
        val canvas = surface.canvas.asComposeCanvas()
        val frameRecomposer = FrameRecomposer(Dispatchers.Unconfined)
        val scene = CanvasLayersComposeScene(frameRecomposer = frameRecomposer, density = density, size = IntSize(1920, 1080))
        var frameSeq = 0L

        fun renderFrame(index: Int) {
            frameIdx.intValue = index
            Snapshot.sendApplyNotifications()
            frameRecomposer.performFrame(frameSeq++ * 16_666_667L)
            scene.measureAndLayout()
            surface.canvas.clear(0xFF0E1117.toInt())
            scene.draw(canvas)
            gpuContext?.flushAndSubmit(surface, syncCpu = true)
        }

        val durationsNs = LongArray(FRAMES)
        try {
            scene.setContent {
                recompositions++
                CompositionLocalProvider(LocalMagicTextV2Config provides config) {
                    renderer.Text(content = { fixture.frames[frameIdx.intValue] })
                }
            }
            // One full warm-up sweep compiles shaders and fills the layout, partition and glyph caches.
            for (f in 0 until FRAMES) renderFrame(f)
            for (f in 0 until FRAMES) {
                val t0 = System.nanoTime()
                renderFrame(f)
                durationsNs[f] = System.nanoTime() - t0
            }
        } finally {
            scene.close()
            frameRecomposer.close()
            surface.close()
        }
        val sorted = durationsNs.map { it / 1_000_000.0 }.sorted()
        return FrameTimes(
            p50Ms = sorted[sorted.size / 2],
            p95Ms = sorted[(sorted.size * 0.95).toInt().coerceAtMost(sorted.lastIndex)],
            maxMs = sorted.last(),
            recompositions = recompositions,
        )
    }

    private companion object {
        const val FRAMES = 40
    }
}
