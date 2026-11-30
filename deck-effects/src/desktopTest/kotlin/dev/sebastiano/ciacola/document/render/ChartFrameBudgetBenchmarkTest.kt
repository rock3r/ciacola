package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import dev.c5inco.charts.compose.ChartFrame
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.text.v2.GpuBackend
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import dev.sebastiano.ciacola.text.v2.probeHardwareGpu
import java.util.Locale
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface

/**
 * Frame-time budget for `chart` nodes at 1920×1080: a full-stage chart's entrance and a data change,
 * recomposed every frame with the progress the deck clock gives it (as the deck's node renderer
 * does). Runs on the host's GPU backend against the 60 fps budget when a hardware GPU is present, and
 * on the CPU raster backend as a software reference. Compare with the edge wipe baseline in
 * `SlideTransitionMaskFrameBudgetBenchmarkTest`.
 */
class ChartFrameBudgetBenchmarkTest {

    private data class FrameTimes(val p50Ms: Double, val p95Ms: Double, val maxMs: Double)

    private fun data(type: ChartType, categories: Int, phase: Double) = ChartPayload(
        type = type,
        categories = List(categories) { "C$it" },
        series = List(4) { s -> ChartSeries("S$s", List(categories) { i -> 50.0 + 40.0 * sin(i * 0.4 + s + phase) }) },
    )

    @Test
    fun chartFrames() {
        MagicTextV2TestSupport.ensureComposeRegistered()
        val cases = listOf(
            "bar entrance" to (null to data(ChartType.Bar, 12, 0.0)),
            "bar data change" to (data(ChartType.Bar, 12, 0.0) to data(ChartType.Bar, 12, 1.5)),
            "line data change" to (data(ChartType.Line, 60, 0.0) to data(ChartType.Line, 60, 1.5)),
            "pie data change" to (data(ChartType.Pie, 8, 0.0) to data(ChartType.Pie, 8, 1.5)),
        )
        val gpuBackend = GpuBackend.forHost(System.getProperty("os.name").orEmpty())
        val gpuProbe = probeHardwareGpu(gpuBackend)
        val isCi = System.getenv("CI").equals("true", ignoreCase = true) ||
            System.getenv("GITHUB_ACTIONS").equals("true", ignoreCase = true)
        val backends = buildList<Pair<String, GpuBackend?>> {
            if (gpuProbe.description != null) add(gpuBackend.label to gpuBackend)
            add("CPU" to null)
        }
        val report = StringBuilder("\n=== chart frame budget (1920x1080, recomposed every frame) ===\n")
        report.append("  GPU  : ${gpuProbe.description ?: "none (${gpuProbe.skipReason})"}\n")
        val failures = mutableListOf<String>()
        for ((backendName, gpu) in backends) {
            val budgetMs = when {
                gpu != null -> 16.67
                isCi -> 100.0
                else -> 33.33
            }
            for ((name, case) in cases) {
                val (from, to) = case
                val t = if (gpu == null) measure(from, to, null) else gpu.withDirectContext { ctx -> measure(from, to, ctx) }
                report.append(
                    String.format(Locale.US, "  [%-6s] %-16s | p50=%6.3f ms p95=%6.3f ms max=%7.3f ms\n", backendName, name, t.p50Ms, t.p95Ms, t.maxMs),
                )
                if (t.p95Ms >= budgetMs) failures += "$name ($backendName) p95=%.3f ms over %.2f ms".format(Locale.US, t.p95Ms, budgetMs)
            }
        }
        println(report)
        assertTrue(failures.isEmpty(), failures.joinToString("\n") + report)
    }

    @OptIn(InternalComposeUiApi::class)
    private fun measure(from: ChartPayload?, to: ChartPayload, gpuContext: DirectContext?): FrameTimes {
        val frameIdx = mutableIntStateOf(0)
        val surface = if (gpuContext != null) {
            Surface.makeRenderTarget(gpuContext, false, ImageInfo.makeN32Premul(1920, 1080))
                ?: error("Failed to create a 1920x1080 GPU render target")
        } else {
            Surface.makeRasterN32Premul(1920, 1080)
        }
        val canvas = surface.canvas.asComposeCanvas()
        val frameRecomposer = FrameRecomposer(Dispatchers.Unconfined)
        val scene = CanvasLayersComposeScene(frameRecomposer = frameRecomposer, density = Density(1f), size = IntSize(1920, 1080))
        var frameSeq = 0L

        fun renderFrame(index: Int) {
            frameIdx.intValue = index
            Snapshot.sendApplyNotifications()
            frameRecomposer.performFrame(frameSeq++ * 16_666_667L)
            scene.measureAndLayout()
            surface.canvas.clear(0xFF0B0D12.toInt())
            scene.draw(canvas)
            gpuContext?.flushAndSubmit(surface, syncCpu = true)
        }

        val durationsNs = LongArray(FRAMES)
        try {
            scene.setContent {
                val toSpec = remember { to.toChartSpec()!! }
                val fromSpec = remember { from?.toChartSpec() }
                val style = remember {
                    deckChartStyle(
                        ink = Color(0xFFF4F1ED),
                        surface = Color(0xFF0B0D12),
                        palette = listOf(Color(0xFFFF6B5E), Color(0xFF6FD6C4), Color(0xFF6BCF9E), Color(0xFFFFC857)),
                        labelSize = 24.0,
                        density = Density(1f),
                    )
                }
                // Read in composition, as the deck's node renderer reads its clock.
                val p = (frameIdx.intValue + 1f) / (FRAMES + 1f)
                ChartFrame(spec = toSpec, progress = { p }, from = fromSpec, style = style, modifier = Modifier.fillMaxSize())
            }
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
        )
    }

    private companion object {
        const val FRAMES = 60
    }
}
