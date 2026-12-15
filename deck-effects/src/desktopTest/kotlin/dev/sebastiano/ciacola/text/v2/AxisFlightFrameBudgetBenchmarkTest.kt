package dev.sebastiano.ciacola.text.v2

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.core.fonts.ClasspathFontResourceLoader
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.document.render.onComposeUiThread
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface

/**
 * Pixel parity and frame time of whole-run axis interpolation ([AxisFlightText]) against the
 * live-layout path it replaces, through the production text renderer at 1920×1080 (density 2), on
 * the host's GPU backend and on the CPU raster backend.
 *
 * Both paths play one `change` of a two-line headline from `wght` 200 to 800 in the 129 steps the
 * interpolation snaps to. The cold sweep is the first pass over coordinates no earlier frame used
 * (the live path derives a font family per step there); the warm sweep repeats them. Frame times
 * are reported only. Parity is enforced: at six points along the change, the clone frame must
 * match the live-layout frame pixel for pixel on both backends.
 */
class AxisFlightFrameBudgetBenchmarkTest {

    private val roboto = DeckFontDeclaration(family = "Roboto", src = "Roboto-VariableFont_wdth_wght.ttf", variable = true)
    private val density = Density(2f)
    private val text = AnnotatedString("Every weight\nin one change")

    private fun resolver() = DeckFontResolver(
        declarations = listOf(roboto),
        resourceLoader = ClasspathFontResourceLoader(fallbackDirectories = listOf(MagicTextV2TestSupport.bundledFontsDir())),
    )

    /** The 129 `wght` steps of one change, shifted by [offset] so a cold sweep meets new values. */
    private fun steps(offset: Double): List<Map<String, Double>> =
        (0..STEPS).map { k -> mapOf("wght" to round((200.0 + 600.0 * k / STEPS + offset) * 100.0) / 100.0) }

    /** Frame [k] for one path. The live path builds its styled text on first use, inside the frame. */
    private class Frames(resolver: DeckFontResolver, text: AnnotatedString, axes: List<Map<String, Double>>, clones: Boolean) {
        private val base = TextStyle(color = Color.White, fontSize = 72.sp)
        private val anchor = StyledTextV2(text, resolver.resolveTextStyle("Roboto", base), maxWidthPx = 1820)
        private val live = axes.map { a -> lazy { StyledTextV2(text, resolver.resolveTextStyle("Roboto", base, axes = a), maxWidthPx = 1820) } }
        private val frames = axes.indices.map { k ->
            lazy {
                if (clones) {
                    TextContentV2.Rest(anchor, axisFlight = AxisFlightV2(axes[k]) { live[k].value })
                } else {
                    TextContentV2.Rest(live[k].value)
                }
            }
        }

        operator fun get(k: Int): TextContentV2 = frames[k].value
    }

    private class Timed(val coldMs: List<Double>, val warmMs: List<Double>, val pixels: Map<Int, ByteArray>)

    @OptIn(InternalComposeUiApi::class)
    private fun play(frames: Frames, config: MagicTextV2Config, gpu: DirectContext?, capture: Set<Int>): Timed {
        val renderer = MagicTextV2Renderer()
        val index = mutableIntStateOf(0)
        val surface = if (gpu != null) {
            Surface.makeRenderTarget(gpu, false, ImageInfo.makeN32Premul(W, H)) ?: error("No GPU render target")
        } else {
            Surface.makeRasterN32Premul(W, H)
        }
        val canvas = surface.canvas.asComposeCanvas()
        val recomposer = FrameRecomposer(Dispatchers.Unconfined)
        val scene = CanvasLayersComposeScene(frameRecomposer = recomposer, density = density, size = IntSize(W, H))
        var seq = 0L
        fun render(k: Int): Double {
            val t0 = System.nanoTime()
            index.intValue = k
            Snapshot.sendApplyNotifications()
            recomposer.performFrame(seq++ * 16_666_667L)
            scene.measureAndLayout()
            surface.canvas.clear(0xFF0B1020.toInt())
            scene.draw(canvas)
            gpu?.flushAndSubmit(surface, syncCpu = true)
            return (System.nanoTime() - t0) / 1_000_000.0
        }
        val pixels = HashMap<Int, ByteArray>()
        try {
            scene.setContent { renderer.TextNode(content = { frames[index.intValue] }, modifier = Modifier, config = config) }
            val cold = (0..STEPS).map { render(it) }
            val warm = (0..STEPS).map { k ->
                render(k).also {
                    if (k in capture) {
                        val bmp = Bitmap().apply { allocN32Pixels(W, H) }
                        check(surface.readPixels(bmp, 0, 0)) { "readback failed" }
                        pixels[k] = bmp.readPixels(ImageInfo.makeN32Premul(W, H), W * 4, 0, 0) ?: ByteArray(0)
                        bmp.close()
                    }
                }
            }
            return Timed(cold, warm, pixels)
        } finally {
            scene.close()
            recomposer.close()
            surface.close()
        }
    }

    @Test
    fun axisChangeParityAndFrameTime() {
        MagicTextV2TestSupport.ensureComposeRegistered()
        val gpuBackend = GpuBackend.forHost(System.getProperty("os.name").orEmpty())
        val probe = probeHardwareGpu(gpuBackend)
        val backends = buildList<Pair<String, GpuBackend?>> {
            if (probe.description != null) add(gpuBackend.label to gpuBackend)
            add("CPU" to null)
        }
        val report = StringBuilder("\n=== axis change frame time (1920x1080, density 2, 129 wght steps) ===\n")
        report.append("  GPU  : ${probe.description ?: "none (${probe.skipReason})"}\n")
        var run = 0
        for ((name, gpu) in backends) {
            val results = listOf(false, true).associateWith { clones ->
                // Every run meets axis values no earlier run used, so its cold sweep is really cold.
                val axes = steps(offset = 0.01 * ++run)
                val resolver = resolver()
                val config = MagicTextV2Config(fontResolver = resolver)
                AxisFlightText.resetCountersForTests()
                val timed = onComposeUiThread {
                    if (gpu == null) play(Frames(resolver, text, axes, clones), config, null, emptySet())
                    else gpu.withDirectContext { play(Frames(resolver, text, axes, clones), config, it, emptySet()) }
                }
                if (clones) assertEquals(0L, AxisFlightText.fallbackFrames, "$name: the clone path fell back to a live layout")
                timed to resolver.derivedAxisFamilyCount
            }
            for ((clones, result) in results) {
                val (t, families) = result
                report.append(
                    String.format(
                        Locale.US,
                        "  [%-5s] %-6s | cold p50=%6.3f p95=%6.3f max=%7.3f ms | warm p50=%6.3f p95=%6.3f max=%7.3f ms | families=%d\n",
                        name,
                        if (clones) "clones" else "live",
                        p(t.coldMs, 0.5),
                        p(t.coldMs, 0.95),
                        t.coldMs.max(),
                        p(t.warmMs, 0.5),
                        p(t.warmMs, 0.95),
                        t.warmMs.max(),
                        families,
                    ),
                )
            }
            assertEquals(0, results.getValue(true).second, "$name: the clone path must derive no font family")
        }
        println(report)
    }

    @Test
    fun axisChangeParityOnCpuAndGpu() {
        MagicTextV2TestSupport.ensureComposeRegistered()
        val gpuBackend = GpuBackend.forHost(System.getProperty("os.name").orEmpty())
        val probe = probeHardwareGpu(gpuBackend)
        val backends = buildList<Pair<String, GpuBackend?>> {
            if (probe.description != null) add(gpuBackend.label to gpuBackend)
            add("CPU" to null)
        }
        val capture = listOf(0.05, 0.2, 0.37, 0.5, 0.71, 0.93).map { (it * STEPS).toInt() }.toSet()
        val axes = steps(offset = 0.0)
        val lines = StringBuilder("\n=== axis change parity, clones vs live layout ===\n")
        for ((name, gpu) in backends) {
            val pixels = listOf(false, true).associateWith { clones ->
                val resolver = resolver()
                val config = MagicTextV2Config(fontResolver = resolver)
                AxisFlightText.resetCountersForTests()
                onComposeUiThread {
                    if (gpu == null) play(Frames(resolver, text, axes, clones), config, null, capture)
                    else gpu.withDirectContext { play(Frames(resolver, text, axes, clones), config, it, capture) }
                }.pixels.also {
                    if (clones) {
                        assertTrue(AxisFlightText.cloneFrames > 0, "$name: the clone path must draw the frames")
                        assertEquals(0L, AxisFlightText.fallbackFrames, "$name: the clone path fell back to a live layout")
                    }
                }
            }
            // The compared frames must show the text, and the change must move it.
            val first = pixels.getValue(false).getValue(capture.min())
            val last = pixels.getValue(false).getValue(capture.max())
            assertTrue(first.indices.count { first[it] != last[it] } > 1000, "$name: the change must visibly alter the glyphs")
            for (k in capture.sorted()) {
                val live = pixels.getValue(false).getValue(k)
                val clones = pixels.getValue(true).getValue(k)
                var maxDelta = 0
                var differing = 0
                var i = 0
                while (i < live.size) {
                    var d = 0
                    for (c in 0 until 4) d = maxOf(d, abs((live[i + c].toInt() and 0xFF) - (clones[i + c].toInt() and 0xFF)))
                    if (d > 0) differing++
                    maxDelta = maxOf(maxDelta, d)
                    i += 4
                }
                lines.append(String.format(Locale.US, "  [%-5s] step %3d (wght %.2f): max delta %d, differing pixels %d\n", name, k, axes[k]["wght"], maxDelta, differing))
                assertEquals(0, differing, "$name step $k: clone frame differs from the live layout (max delta $maxDelta)")
            }
        }
        println(lines)
    }

    private fun p(values: List<Double>, q: Double): Double = values.sorted().let { it[(it.size * q).toInt().coerceAtMost(it.lastIndex)] }

    private companion object {
        const val STEPS = 128
        const val W = 1920
        const val H = 1080
    }
}
