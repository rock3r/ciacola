package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.TableChange
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.effects.v2.EffectEvalContext
import dev.sebastiano.ciacola.effects.v2.PieceContext
import dev.sebastiano.ciacola.text.v2.FrameBudgets
import dev.sebastiano.ciacola.text.v2.GpuBackend
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import dev.sebastiano.ciacola.text.v2.probeHardwareGpu
import java.util.Locale
import kotlin.test.Test
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface

/**
 * Frame-time budget for `table` nodes at 1920x1080 (#166): a full-stage 12x6 table under a layer
 * build (its alpha and scale change every frame, as `dissolve` or `zoom` drive them), a `by: cell`
 * build (every cell evaluates its own effect layer each frame), a `change` build, and the worst
 * case, the whole table recomposed and laid out again every frame with new cell text. Runs on the
 * host's GPU backend against the 60 fps budget when a hardware GPU is present, and on the CPU raster
 * backend as a software reference, like `ChartFrameBudgetBenchmarkTest`.
 */
class TableFrameBudgetBenchmarkTest {

    private data class FrameTimes(val p50Ms: Double, val p95Ms: Double, val maxMs: Double)

    private fun table(seed: Int) = TablePayload(
        rows = List(12) { r -> List(6) { c -> if (r == 0) "Column $c" else "Value ${(r * 31 + c * 7 + seed) % 997}" } },
        headerColumns = 1,
        banded = true,
    )

    private val look by lazy {
        val base = TextStyle(color = Color(0xFFF4F1ED), fontSize = 28.sp)
        TableLook(
            text = base,
            headerText = base.copy(fontWeight = FontWeight.Bold),
            headerFill = Color(0xFF1B1F2A),
            bandFill = Color(0x801B1F2A),
            line = Color(0xFF3A4150),
            padding = 11f,
        )
    }

    @Test
    fun tableFrames() {
        MagicTextV2TestSupport.ensureComposeRegistered()
        val gpuBackend = GpuBackend.forHost(System.getProperty("os.name").orEmpty())
        val gpuProbe = probeHardwareGpu(gpuBackend)
        val backends = buildList<Pair<String, GpuBackend?>> {
            if (gpuProbe.description != null) add(gpuBackend.label to gpuBackend)
            add("CPU" to null)
        }
        val cases = listOf<Pair<String, @Composable (Int) -> Unit>>(
            "layer build" to { frame ->
                val payload = remember { table(0) }
                val p = (frame + 1f) / (FRAMES + 1f)
                TableGrid(
                    payload,
                    look,
                    Modifier.fillMaxSize().graphicsLayer {
                        alpha = p
                        scaleX = 0.8f + 0.2f * p
                        scaleY = 0.8f + 0.2f * p
                    },
                )
            },
            "relayout every frame" to { frame -> TableGrid(table(frame), look, Modifier.fillMaxSize()) },
            // A `by: cell` build: each of the 72 cells evaluates its own effect layer every frame, in
            // its graphics layer, as the deck draws a table build.
            "by cell build" to { frame ->
                val payload = remember { table(0) }
                val time = remember { mutableFloatStateOf(0f) }
                SideEffect { time.floatValue = frame / FRAMES.toFloat() }
                val layer = remember {
                    val context = EffectEvalContext(nodeBounds = Rect(0f, 0f, 1920f, 1080f))
                    TableCellLayer { row, column ->
                        val rank = row * 6 + column
                        val p = ((time.floatValue * 80f - rank) / 8f).coerceIn(0f, 1f)
                        BuildEffects.evaluateLayer("fadeMove", EffectBuildKind.Enter, p, context.copy(piece = PieceContext(rank, 72)))
                    }
                }
                TableGrid(payload, look, Modifier.fillMaxSize(), layer)
            },
            // A `change` build: another text size, a new row and column, and other text in most cells.
            "change build" to { frame ->
                val share = remember { mutableFloatStateOf(0f) }
                SideEffect { share.floatValue = (frame + 1f) / (FRAMES + 1f) }
                val measurer = rememberTextMeasurer(cacheSize = 0)
                val scene = remember {
                    val from = table(0).copy(textSize = 28.0)
                    val to = table(1).let { t -> t.copy(rows = t.rows.map { it + "New" } + listOf(List(7) { "Added $it" }), textSize = 34.0) }
                    val toLook = look.copy(text = look.text.copy(fontSize = 34.sp), headerText = look.headerText.copy(fontSize = 34.sp))
                    TableChangeScene(TableChange(from, to, null, null), look, toLook, measurer)
                }
                TableChangeGrid(scene, { share.floatValue }, Modifier.fillMaxSize())
            },
        )
        val report = StringBuilder("\n=== table frame budget (1920x1080, 12x6 cells) ===\n")
        report.append("  GPU  : ${gpuProbe.description ?: "none (${gpuProbe.skipReason})"}\n")
        val failures = mutableListOf<String>()
        for ((backendName, gpu) in backends) {
            val budgetMs = FrameBudgets.budgetMs(gpu)
            for ((name, content) in cases) {
                val t = onComposeUiThread {
                    if (gpu == null) measureContent(null, content) else gpu.withDirectContext { ctx -> measureContent(ctx, content) }
                }
                report.append(
                    String.format(Locale.US, "  [%-6s] %-20s | p50=%6.3f ms p95=%6.3f ms max=%7.3f ms\n", backendName, name, t.p50Ms, t.p95Ms, t.maxMs),
                )
                if (t.p95Ms >= budgetMs) failures += "$name ($backendName) p95=%.3f ms over %.2f ms".format(Locale.US, t.p95Ms, budgetMs)
            }
        }
        println(report)
        FrameBudgets.check(failures, report)
    }

    @OptIn(InternalComposeUiApi::class)
    private fun measureContent(gpuContext: DirectContext?, content: @Composable (frame: Int) -> Unit): FrameTimes {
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
