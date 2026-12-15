package dev.sebastiano.ciacola.effects

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.render.onComposeUiThread
import dev.sebastiano.ciacola.text.v2.FrameBudgets
import dev.sebastiano.ciacola.text.v2.GpuBackend
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import dev.sebastiano.ciacola.text.v2.probeHardwareGpu
import dev.sebastiano.ciacola.theme.DeckThemeProvider
import dev.sebastiano.ciacola.theme.DeckThemes
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface

/**
 * Frame-time budget for the glass loupe at 1920×1080 over a busy slide, with a lens covering about
 * a quarter of the slide (the largest a deck is expected to use). Every frame of the lens's life is
 * covered: emerging from the slide, lifting and zooming, moving and resizing, and melting back.
 * Like the text-animation benchmark it runs on the host's GPU backend against the 60 fps budget
 * when a hardware GPU is present, and on the CPU raster backend as a software reference.
 */
class GlassLoupeFrameBudgetBenchmarkTest {

    private data class Phase(val name: String, val frames: IntRange)

    private data class LensFrame(
        val anchor: Offset,
        val width: Dp,
        val zoom: Float,
        val optics: GlassLensOptics,
        val emergence: GlassLoupeEmergence = GlassLoupeEmergence.Resting,
    )

    private data class FrameTimes(val p50Ms: Double, val p95Ms: Double, val maxMs: Double)

    @Test
    fun circleLens() = benchmark(GlassLoupeShape.Circle, maxWidth = 800f, aspectRatio = 1f)

    @Test
    fun roundedRectLens() = benchmark(GlassLoupeShape.RoundedRect, maxWidth = 960f, aspectRatio = 16f / 9f)

    /** 4K export (the same slide at density 2): reported, not gated, since export need not be real time. */
    @Test
    fun circleLens4k() = benchmark(GlassLoupeShape.Circle, maxWidth = 800f, aspectRatio = 1f, scale = 2)

    private val phases = listOf(
        Phase("emerge", 0 until 20),
        Phase("lift + zoom", 20 until 40),
        Phase("move + resize", 40 until 60),
        Phase("melt", 60 until 80),
    )

    /**
     * The lens at frame [f]: a pure function of the frame index, like a scripted build. The widest
     * lens is [maxWidth] (circle 800 px ≈ a quarter of the slide's area; rect 960×540 exactly).
     */
    private fun lensFrame(f: Int, maxWidth: Float): LensFrame {
        val centre = Offset(960f, 540f)
        fun t(range: IntRange) = ((f - range.first) / (range.last - range.first).toFloat()).coerceIn(0f, 1f)
        return when (f) {
            in phases[0].frames -> {
                val e = t(phases[0].frames)
                // The emerge build's overshoot peaks near 1.1x, so the base stays under maxWidth.
                LensFrame(centre, (maxWidth * 0.85f).dp, 1.5f, GlassLensOptics(), GlassLoupeEmergence(e))
            }
            in phases[1].frames -> {
                val l = t(phases[1].frames)
                LensFrame(centre, (maxWidth * (0.85f + 0.15f * l)).dp, 1.5f + 2.5f * l, GlassLensOptics(lift = l))
            }
            in phases[2].frames -> {
                val m = t(phases[2].frames)
                val anchor = Offset(960f + 420f * sin(2f * PI.toFloat() * m), 540f + 160f * sin(4f * PI.toFloat() * m))
                LensFrame(anchor, (maxWidth * (0.8f + 0.2f * sin(PI.toFloat() * m))).dp, 4f - m, GlassLensOptics(lift = 1f - 0.5f * m))
            }
            else -> {
                val melt = t(phases[3].frames)
                LensFrame(centre, (maxWidth * 0.9f).dp, 3f, GlassLensOptics(lift = 0.5f), GlassLoupeEmergence(1f - melt, melting = true))
            }
        }
    }

    private fun benchmark(shape: GlassLoupeShape, maxWidth: Float, aspectRatio: Float, scale: Int = 1) {
        val widthPx = 1920 * scale
        val heightPx = 1080 * scale
        MagicTextV2TestSupport.ensureComposeRegistered()
        val osName = System.getProperty("os.name").orEmpty()
        val gpuBackend = GpuBackend.forHost(osName)
        val gpuProbe = probeHardwareGpu(gpuBackend)
        val backends = buildList<Pair<String, GpuBackend?>> {
            if (gpuProbe.description != null) add(gpuBackend.label to gpuBackend)
            add("CPU" to null)
        }

        val report = StringBuilder("\n=== glass loupe ${shape.name} frame budget (${widthPx}x$heightPx, lens up to ${maxWidth.toInt()} px) ===\n")
        report.append("  GPU  : ${gpuProbe.description ?: "none (${gpuProbe.skipReason})"}\n")
        val failures = mutableListOf<String>()
        for ((backendName, gpu) in backends) {
            // 60 fps on the GPU the app draws with. The CPU raster backend is a software reference
            // only: it re-rasterises the whole 1080p slide and runs the runtime shader in Skia's
            // software pipeline, so it is reported but never gated.
            val budgetMs = 16.67
            // The scene and its GPU context live on the event thread, so Compose's delayed rect
            // callbacks cannot run during a frame. Only the frames inside measure() are timed.
            val (times, recompositions) = onComposeUiThread {
                if (gpu == null) {
                    measure(shape, maxWidth, aspectRatio, scale, null)
                } else {
                    gpu.withDirectContext { ctx -> measure(shape, maxWidth, aspectRatio, scale, ctx) }
                }
            }
            assertEquals(1, recompositions, "glass loupe ($backendName) must not recompose on frame updates")
            for ((phase, t) in times) {
                report.append(
                    String.format(
                        Locale.US,
                        "  [%-6s] %-14s | p50=%6.3f ms p95=%6.3f ms max=%7.3f ms\n",
                        backendName,
                        phase.name,
                        t.p50Ms,
                        t.p95Ms,
                        t.maxMs,
                    ),
                )
                if (scale == 1 && gpu != null && t.p95Ms >= budgetMs) {
                    failures += "${shape.name} ${phase.name} ($backendName) p95=%.3f ms over %.2f ms".format(Locale.US, t.p95Ms, budgetMs)
                }
            }
        }
        println(report)
        FrameBudgets.check(failures, report)
    }

    @OptIn(InternalComposeUiApi::class)
    private fun measure(
        shape: GlassLoupeShape,
        maxWidth: Float,
        aspectRatio: Float,
        scale: Int,
        gpuContext: DirectContext?,
    ): Pair<List<Pair<Phase, FrameTimes>>, Int> {
        val widthPx = 1920 * scale
        val heightPx = 1080 * scale
        val frameCount = phases.last().frames.last + 1
        val frames = Array(frameCount) { lensFrame(it, maxWidth).let { f -> f.copy(anchor = f.anchor * scale.toFloat()) } }
        val frameIdx = mutableIntStateOf(0)
        var recompositions = 0
        val surface = if (gpuContext != null) {
            Surface.makeRenderTarget(gpuContext, false, ImageInfo.makeN32Premul(widthPx, heightPx))
                ?: error("Failed to create a ${widthPx}x$heightPx GPU render target")
        } else {
            Surface.makeRasterN32Premul(widthPx, heightPx)
        }
        val canvas = surface.canvas.asComposeCanvas()
        val frameRecomposer = FrameRecomposer(Dispatchers.Unconfined)
        val scene = CanvasLayersComposeScene(frameRecomposer = frameRecomposer, density = Density(scale.toFloat()), size = IntSize(widthPx, heightPx))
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

        val durationsNs = LongArray(frameCount)
        try {
            scene.setContent {
                recompositions++
                CompositionLocalProvider(LocalDensity provides Density(scale.toFloat())) {
                    DeckThemeProvider(DeckThemes.stageDark()) {
                        GlassLoupeStage(
                            targetKey = "focus",
                            progress = { 1f },
                            modifier = Modifier.fillMaxSize(),
                            anchorInStage = { frames[frameIdx.intValue].anchor },
                            lensWidth = { frames[frameIdx.intValue].width },
                            shape = shape,
                            aspectRatio = aspectRatio,
                            zoom = { frames[frameIdx.intValue].zoom },
                            maxZoom = 8f,
                            optics = { frames[frameIdx.intValue].optics },
                            emergence = { frames[frameIdx.intValue].emergence },
                        ) {
                            BusySlide(Modifier.decorate("focus"))
                        }
                    }
                }
            }
            // One warm-up sweep compiles shaders and fills the glyph caches.
            for (f in 0 until frameCount) renderFrame(f)
            for (f in 0 until frameCount) {
                val t0 = System.nanoTime()
                renderFrame(f)
                durationsNs[f] = System.nanoTime() - t0
            }
        } finally {
            scene.close()
            frameRecomposer.close()
            surface.close()
        }
        val perPhase = phases.map { phase ->
            val sorted = phase.frames.map { durationsNs[it] / 1_000_000.0 }.sorted()
            phase to FrameTimes(
                p50Ms = sorted[sorted.size / 2],
                p95Ms = sorted[(sorted.size * 0.95).toInt().coerceAtMost(sorted.lastIndex)],
                maxMs = sorted.last(),
            )
        }
        return perPhase to recompositions
    }

    /** A dense slide: headline, a 300-word paragraph, a code block and a row of cards. */
    @androidx.compose.runtime.Composable
    private fun BusySlide(focus: Modifier) {
        Column(
            Modifier.fillMaxSize().background(Color(0xFF0E1117)).padding(48.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            BasicText(
                "Every pixel under the lens is re-rendered, never upscaled",
                style = TextStyle(color = Color.White, fontSize = 56.sp, fontWeight = FontWeight.Bold),
            )
            BasicText(
                List(300) { "word%03d".format(it) }.joinToString(" "),
                style = TextStyle(color = Color(0xFFCBD5E1), fontSize = 18.sp, lineHeight = 26.sp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                BasicText(
                    (1..8).joinToString("\n") { "val layer$it = rememberGraphicsLayer() // replay at zoom $it" },
                    style = TextStyle(color = Color(0xFF7DD3FC), fontSize = 20.sp, fontFamily = FontFamily.Monospace),
                    modifier = focus.background(Color(0xFF1E293B), RoundedCornerShape(12.dp)).padding(16.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    repeat(3) { i ->
                        Box(
                            Modifier.size(420.dp, 64.dp)
                                .background(listOf(Color(0xFFF472B6), Color(0xFF34D399), Color(0xFFFBBF24))[i], RoundedCornerShape(16.dp)),
                        )
                    }
                }
            }
        }
    }
}
