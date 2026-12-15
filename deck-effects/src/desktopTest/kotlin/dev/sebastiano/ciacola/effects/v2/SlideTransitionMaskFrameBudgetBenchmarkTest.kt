package dev.sebastiano.ciacola.effects.v2

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.sebastiano.ciacola.document.render.onComposeUiThread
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
 * Frame-time budget for the masked and scaled slide transitions (`split`, shaped `wipe`s, `scale`, `flip`, `cube`, and `zoom` over a hub with four thumbnails)
 * at 1920x1080: two full-stage slide layers composed every frame, one clipped or scaled.
 * Runs on the host's GPU backend against the 60 fps budget when a hardware GPU is present, and on
 * the CPU raster backend as a software reference.
 */
class SlideTransitionMaskFrameBudgetBenchmarkTest {

    private data class FrameTimes(val p50Ms: Double, val p95Ms: Double, val maxMs: Double)

    @Test
    fun maskedTransitions() {
        MagicTextV2TestSupport.ensureComposeRegistered()
        val cases = listOf(
            "split" to SlideTransitionV2.Split(vertical = false, outward = false),
            "wipe circle" to SlideTransitionV2.Wipe(shape = MaskShape.Circle),
            "wipe diamond" to SlideTransitionV2.Wipe(shape = MaskShape.Diamond),
            "wipe plus" to SlideTransitionV2.Wipe(shape = MaskShape.Plus),
            "wipe bars 40" to SlideTransitionV2.Wipe(shape = MaskShape.Bars, count = 40),
            "wipe edge (baseline)" to SlideTransitionV2.Wipe(),
            "scale in" to SlideTransitionV2.Scale(outward = false),
            "zoom in (4 thumbs)" to SlideTransitionV2.Zoom(rect = HUB_THUMBS[1]),
            "zoom out (4 thumbs)" to SlideTransitionV2.Zoom(rect = HUB_THUMBS[2], outward = true),
            "flip" to SlideTransitionV2.Flip(),
            "cube" to SlideTransitionV2.Cube(),
            "cube vertical" to SlideTransitionV2.Cube(EffectDirection8.BottomToTop),
            "scale out" to SlideTransitionV2.Scale(outward = true, center = androidx.compose.ui.geometry.Offset(0.3f, 0.6f)),
        )
        val gpuBackend = GpuBackend.forHost(System.getProperty("os.name").orEmpty())
        val gpuProbe = probeHardwareGpu(gpuBackend)
        val backends = buildList<Pair<String, GpuBackend?>> {
            if (gpuProbe.description != null) add(gpuBackend.label to gpuBackend)
            add("CPU" to null)
        }
        val report = StringBuilder("\n=== masked slide transition frame budget (1920x1080) ===\n")
        report.append("  GPU  : ${gpuProbe.description ?: "none (${gpuProbe.skipReason})"}\n")
        val failures = mutableListOf<String>()
        for ((backendName, gpu) in backends) {
            val budgetMs = FrameBudgets.budgetMs(gpu)
            for ((name, transition) in cases) {
                // The scene and its GPU context live on the event thread, so Compose's delayed rect
                // callbacks cannot run during a frame. Only the frames inside measure() are timed.
                val t = onComposeUiThread {
                    if (gpu == null) measure(transition, null) else gpu.withDirectContext { ctx -> measure(transition, ctx) }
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
    private fun measure(transition: SlideTransitionV2, gpuContext: DirectContext?): FrameTimes {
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
        val stage = Size(1920f, 1080f)

        fun renderFrame(index: Int) {
            frameIdx.intValue = index
            Snapshot.sendApplyNotifications()
            frameRecomposer.performFrame(frameSeq++ * 16_666_667L)
            scene.measureAndLayout()
            surface.canvas.clear(0xFF000000.toInt())
            scene.draw(canvas)
            gpuContext?.flushAndSubmit(surface, syncCpu = true)
        }

        val durationsNs = LongArray(FRAMES)
        try {
            scene.setContent {
                val p = (frameIdx.intValue + 1f) / (FRAMES + 1f)
                val c = composeSlideTransition(transition, p, stage)
                // A zoom's hub carries four slide thumbnails, each its own scaled layer.
                val hubSlot = if (transition is SlideTransitionV2.Zoom && transition.outward) SlideSlot.IncomingB else SlideSlot.OutgoingA
                val thumbs = transition is SlideTransitionV2.Zoom
                for (slot in listOf(SlideSlot.OutgoingA, SlideSlot.IncomingB)) {
                    val comp = if (slot == SlideSlot.OutgoingA) c.slideA else c.slideB
                    Box(
                        Modifier.fillMaxSize().zIndex(comp.zIndex).slideLayerTransform(comp.layer)
                            .background(if (slot == SlideSlot.OutgoingA) Color(0xFFD62828) else Color(0xFF1D4ED8)),
                    ) {
                        if (thumbs && slot == hubSlot) {
                            for (r in HUB_THUMBS) {
                                Box(
                                    Modifier.requiredSize(1920.dp, 1080.dp).graphicsLayer {
                                        transformOrigin = TransformOrigin(0f, 0f)
                                        scaleX = r.width / 1920f
                                        scaleY = r.width / 1920f
                                        translationX = r.left
                                        translationY = r.top
                                    }.background(Color(0xFF14532D)),
                                )
                            }
                        }
                    }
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
        )
    }

    private companion object {
        const val FRAMES = 40

        /** Four 480x270 zoom thumbnails on the hub. */
        val HUB_THUMBS: List<androidx.compose.ui.geometry.Rect> = listOf(
            androidx.compose.ui.geometry.Rect(160f, 160f, 640f, 430f),
            androidx.compose.ui.geometry.Rect(1280f, 160f, 1760f, 430f),
            androidx.compose.ui.geometry.Rect(160f, 650f, 640f, 920f),
            androidx.compose.ui.geometry.Rect(1280f, 650f, 1760f, 920f),
        )
    }
}
