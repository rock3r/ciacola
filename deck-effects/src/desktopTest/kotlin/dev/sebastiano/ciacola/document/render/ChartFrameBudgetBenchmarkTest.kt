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
import dev.c5inco.charts.compose.ChartPiecesFrame
import dev.c5inco.charts.compose.PieceArrival
import dev.sebastiano.ciacola.document.ChartDelivery
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.text.v2.FrameBudgets
import dev.sebastiano.ciacola.text.v2.GpuBackend
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import dev.sebastiano.ciacola.text.v2.probeHardwareGpu
import java.util.Locale
import kotlin.math.sin
import kotlin.test.Test
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface

/**
 * Frame-time budget for `chart` nodes at 1920×1080: a full-stage chart's entrance and a data change,
 * recomposed every frame with the progress the deck clock gives it (as the deck's node renderer
 * does). Runs on the host's GPU backend against the 60 fps budget when a hardware GPU is present, and
 * on the CPU raster backend as a software reference. Compare with the edge wipe baseline in
 * `SlideTransitionMaskFrameBudgetBenchmarkTest`. The "by" cases deliver the chart in pieces (#71),
 * with every piece part-way through its own tween on every frame, the worst case for the renderer.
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
        val pieceCases = listOf(
            "by elementInSet" to (data(ChartType.Bar, 12, 0.0) to DeliveryBy.ElementInSet),
            "by series (line)" to (data(ChartType.Line, 60, 0.0) to DeliveryBy.Series),
            "by set (pie)" to (data(ChartType.Pie, 8, 0.0) to DeliveryBy.Set),
        )
        val gpuBackend = GpuBackend.forHost(System.getProperty("os.name").orEmpty())
        val gpuProbe = probeHardwareGpu(gpuBackend)
        val backends = buildList<Pair<String, GpuBackend?>> {
            if (gpuProbe.description != null) add(gpuBackend.label to gpuBackend)
            add("CPU" to null)
        }
        val report = StringBuilder("\n=== chart frame budget (1920x1080, recomposed every frame) ===\n")
        report.append("  GPU  : ${gpuProbe.description ?: "none (${gpuProbe.skipReason})"}\n")
        val failures = mutableListOf<String>()
        for ((backendName, gpu) in backends) {
            val budgetMs = FrameBudgets.budgetMs(gpu)
            for ((name, case) in cases) {
                val (from, to) = case
                // The scene and its GPU context live on the event thread, so Compose's delayed rect
                // callbacks cannot run during a frame. Only the frames inside measureContent() are timed.
                val t = onComposeUiThread {
                    if (gpu == null) measure(from, to, null) else gpu.withDirectContext { ctx -> measure(from, to, ctx) }
                }
                report.append(
                    String.format(Locale.US, "  [%-6s] %-16s | p50=%6.3f ms p95=%6.3f ms max=%7.3f ms\n", backendName, name, t.p50Ms, t.p95Ms, t.maxMs),
                )
                if (t.p95Ms >= budgetMs) failures += "$name ($backendName) p95=%.3f ms over %.2f ms".format(Locale.US, t.p95Ms, budgetMs)
            }
            for ((name, case) in pieceCases) {
                val (chart, by) = case
                val t = onComposeUiThread {
                    if (gpu == null) measurePieces(chart, by, null) else gpu.withDirectContext { ctx -> measurePieces(chart, by, ctx) }
                }
                report.append(
                    String.format(Locale.US, "  [%-6s] %-16s | p50=%6.3f ms p95=%6.3f ms max=%7.3f ms\n", backendName, name, t.p50Ms, t.p95Ms, t.maxMs),
                )
                if (t.p95Ms >= budgetMs) failures += "$name ($backendName) p95=%.3f ms over %.2f ms".format(Locale.US, t.p95Ms, budgetMs)
            }
        }
        println(report)
        FrameBudgets.check(failures, report)
    }

    private val benchStyle by lazy {
        deckChartStyle(
            ink = Color(0xFFF4F1ED),
            surface = Color(0xFF0B0D12),
            palette = listOf(Color(0xFFFF6B5E), Color(0xFF6FD6C4), Color(0xFF6BCF9E), Color(0xFFFFC857)),
            labelSize = 24.0,
            density = Density(1f),
        )
    }

    /** [chart] delivered [by] pieces, every piece part-way in: piece `i` of `n` at a progress that moves each frame. */
    private fun measurePieces(chart: ChartPayload, by: DeliveryBy, gpuContext: DirectContext?): FrameTimes =
        measureContent(gpuContext) { frame ->
            val spec = remember { chart.toChartSpec()!! }
            val unit = ChartDelivery.effectiveUnit(chart.type, by)
            val order = remember { listOf(ChartDelivery.AXES) + ChartDelivery.dataPieces(chart, by) }
            val pieceOf = remember { { node: dev.c5inco.charts.core.Node -> chartPieceOf(node, unit) } }
            val base = (frame + 1f) / (FRAMES + 1f)
            ChartPiecesFrame(
                spec = spec,
                pieceOf = pieceOf,
                progressOf = { piece -> ((base + order.indexOf(piece) * 0.37f) % 1f).coerceIn(0.05f, 0.95f) },
                arrival = PieceArrival.Grow,
                style = benchStyle,
                modifier = Modifier.fillMaxSize(),
            )
        }

    private fun measure(from: ChartPayload?, to: ChartPayload, gpuContext: DirectContext?): FrameTimes =
        measureContent(gpuContext) { frame ->
            val toSpec = remember { to.toChartSpec()!! }
            val fromSpec = remember { from?.toChartSpec() }
            // Read in composition, as the deck's node renderer reads its clock.
            val p = (frame + 1f) / (FRAMES + 1f)
            ChartFrame(spec = toSpec, progress = { p }, from = fromSpec, style = benchStyle, modifier = Modifier.fillMaxSize())
        }

    @OptIn(InternalComposeUiApi::class)
    private fun measureContent(gpuContext: DirectContext?, content: @androidx.compose.runtime.Composable (frame: Int) -> Unit): FrameTimes {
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
            scene.setContent { content(frameIdx.intValue) }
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
