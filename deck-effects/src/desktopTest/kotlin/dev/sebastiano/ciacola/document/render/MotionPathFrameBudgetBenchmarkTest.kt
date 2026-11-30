package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CURRENT_DECK_FORMAT_VERSION
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.text.v2.GpuBackend
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import dev.sebastiano.ciacola.text.v2.probeHardwareGpu
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface

/**
 * Frame-time budget for "align to path" at 1920×1080: 200 nodes all following curved motion paths
 * at once, each evaluated through the document evaluator every frame (path position plus aligned
 * rotation) and drawn as a rotated layer. Runs on the host's GPU backend against the 60 fps budget
 * when a hardware GPU is present, and on the CPU raster backend as a software reference.
 */
class MotionPathFrameBudgetBenchmarkTest {

    private data class FrameTimes(val p50Ms: Double, val p95Ms: Double, val maxMs: Double, val recompositions: Int)

    @Test
    fun alignedPaths() = benchmark(align = true)

    @Test
    fun plainPathsBaseline() = benchmark(align = false)

    private fun document(align: Boolean): DeckDocument {
        val nodes = (0 until NODES).map { i ->
            val x = 40.0 + (i % 20) * 90.0
            val y = 60.0 + (i / 20) * 90.0
            NodeSpec(
                id = "n$i",
                frame = FrameSpec(x, y, 60.0, 24.0),
                shape = ShapePayload(geometry = ShapeGeometry.Rect),
                builds = listOf(
                    Build.Change(
                        beat = 1,
                        set = buildJsonObject {
                            put("frame", buildJsonObject { put("x", x + 160.0); put("y", y) })
                            if (align) put("rotation", 0)
                        },
                        // An S-curve that turns one way, then back.
                        path = "M 0 0 C 60 -80 100 80 160 0",
                        alignToPath = align,
                        durationMs = DURATION_MS,
                        curve = Curve.Linear,
                    ),
                ),
            )
        }
        return DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "path-bench",
            defaultTheme = "t",
            themes = mapOf("t" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes)),
        )
    }

    private fun benchmark(align: Boolean) {
        MagicTextV2TestSupport.ensureComposeRegistered()
        val name = if (align) "aligned paths" else "plain paths"
        val doc = document(align)
        val gpuBackend = GpuBackend.forHost(System.getProperty("os.name").orEmpty())
        val gpuProbe = probeHardwareGpu(gpuBackend)
        val isCi = System.getenv("CI").equals("true", ignoreCase = true) ||
            System.getenv("GITHUB_ACTIONS").equals("true", ignoreCase = true)
        val backends = buildList<Pair<String, GpuBackend?>> {
            if (gpuProbe.description != null) add(gpuBackend.label to gpuBackend)
            add("CPU" to null)
        }
        val report = StringBuilder("\n=== motion path frame budget: $NODES $name (1920x1080, all moving) ===\n")
        report.append("  GPU  : ${gpuProbe.description ?: "none (${gpuProbe.skipReason})"}\n")
        val failures = mutableListOf<String>()
        for ((backendName, gpu) in backends) {
            val budgetMs = when {
                gpu != null -> 16.67
                isCi -> 100.0
                else -> 33.33
            }
            val t = if (gpu == null) measure(doc, null) else gpu.withDirectContext { ctx -> measure(doc, ctx) }
            report.append(
                String.format(Locale.US, "  [%-6s] %-16s | p50=%6.3f ms p95=%6.3f ms max=%7.3f ms\n", backendName, name, t.p50Ms, t.p95Ms, t.maxMs),
            )
            assertEquals(1, t.recompositions, "$name ($backendName) must not recompose on frame updates")
            if (t.p95Ms >= budgetMs) failures += "$name ($backendName) p95=%.3f ms over %.2f ms".format(Locale.US, t.p95Ms, budgetMs)
        }
        println(report)
        assertTrue(failures.isEmpty(), failures.joinToString("\n") + report)
    }

    @OptIn(InternalComposeUiApi::class)
    private fun measure(doc: DeckDocument, gpuContext: DirectContext?): FrameTimes {
        val slide = doc.slides.single()
        val plan = SegmentPlanner.planSegment(doc, "s0", beat = 1)
        val colorResolver = DocumentColorResolver(themeSpec = doc.themes["t"], baseTheme = resolveDeckTheme(doc, "t"))
        val stage = Size(1920f, 1080f)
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
        val scene = CanvasLayersComposeScene(frameRecomposer = frameRecomposer, density = Density(1f), size = IntSize(1920, 1080))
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
                for (node in slide.nodes) {
                    val frame = node.frame!!
                    Box(
                        Modifier
                            .offset(frame.x!!.dp, frame.y!!.dp)
                            .size(frame.w!!.dp, frame.h!!.dp)
                            .graphicsLayer {
                                // Evaluated in the draw phase, as the deck's layers read the clock.
                                val t = (frameIdx.intValue + 1f) / (FRAMES + 1f) * DURATION_MS
                                val eval = DocumentMotionEvaluator.evaluateNode(
                                    rawNode = node,
                                    slide = slide,
                                    clock = DeckClock(DocSegment.Beat("s0", 0), t = t, effMs = DURATION_MS.toFloat()),
                                    segmentPlan = plan,
                                    stageSize = stage,
                                    densityValue = 1f,
                                    colorResolver = colorResolver,
                                    reducedMotion = false,
                                )
                                translationX = eval.motionPathDelta.x
                                translationY = eval.motionPathDelta.y
                                rotationZ = eval.resolvedNode.rotation.toFloat()
                            }
                            .background(Color(0xFF4CA8FF)),
                    )
                }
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
            recompositions = recompositions,
        )
    }

    private companion object {
        const val NODES = 200
        const val DURATION_MS = 1200
        const val FRAMES = 40
    }
}
