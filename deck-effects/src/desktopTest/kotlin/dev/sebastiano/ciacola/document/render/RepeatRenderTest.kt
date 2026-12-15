package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.RepeatColorRamp
import dev.sebastiano.ciacola.document.RepeatLayouts
import dev.sebastiano.ciacola.document.RepeatMotion
import dev.sebastiano.ciacola.document.RepeatRamp
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.text.v2.FrameBudgets
import dev.sebastiano.ciacola.text.v2.GpuBackend
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import dev.sebastiano.ciacola.text.v2.probeHardwareGpu
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface

/**
 * The repeater drawn headless: copies land where the layout puts them with their ramp colours,
 * and the two sample effects hold 60 fps at 1920×1080.
 *
 * The benchmark mirrors `docs/decks/repeater.deck.json`: a 30-copy depth stack on 240 px text that
 * turns every frame, and a 104-copy letter field with a ripple running through it under a title.
 * A 400-copy field checks the copy budget lint uses ([dev.sebastiano.ciacola.document.RepeatDefaults.COPY_BUDGET]).
 */
@OptIn(InternalComposeUiApi::class)
class RepeatRenderTest {

    private val resolver = DocumentColorResolver(themeSpec = null, baseTheme = resolveDeckTheme(DeckDocument(id = "repeat", slides = emptyList()), null))

    private val background = 0xFF000000.toInt()

    /** Draws [content] once into a [w]×[h] raster surface at density 1 and returns the pixels. */
    private fun renderOnce(w: Int, h: Int, content: @Composable () -> Unit): Bitmap = onComposeUiThread {
        MagicTextV2TestSupport.ensureComposeRegistered()
        val surface = Surface.makeRasterN32Premul(w, h)
        val recomposer = FrameRecomposer(Dispatchers.Unconfined)
        val scene = CanvasLayersComposeScene(frameRecomposer = recomposer, density = Density(1f), size = IntSize(w, h))
        try {
            scene.setContent { content() }
            recomposer.performFrame(0L)
            scene.measureAndLayout()
            surface.canvas.clear(background)
            scene.draw(surface.canvas.asComposeCanvas())
            val bitmap = Bitmap()
            bitmap.allocN32Pixels(w, h)
            surface.readPixels(bitmap, 0, 0)
            bitmap
        } finally {
            scene.close()
            recomposer.close()
            surface.close()
        }
    }

    private fun Bitmap.argb(x: Int, y: Int): Long = getColor(x, y).toLong() and 0xFFFFFFFFL

    @Test
    fun `line copies draw at their offsets with the colour ramp, under the original`() {
        val spec = RepeatSpec(count = 3, step = Vec2(0.0, 100.0), colors = RepeatColorRamp("#FF0000", "#0000FF"))
        val px = renderOnce(400, 420) {
            Box(Modifier.offset(50.dp, 20.dp).size(100.dp, 40.dp).documentRepeat(spec, resolver) { null }.background(Color.White))
        }
        assertEquals(0xFFFFFFFFL, px.argb(100, 40), "the original stays on top")
        assertEquals(0xFFFF0000L, px.argb(100, 140), "the nearest copy takes the 'from' colour")
        assertEquals(0xFF0000FFL, px.argb(100, 340), "the farthest copy takes the 'to' colour")
        val middle = px.argb(100, 240)
        assertTrue((middle shr 16 and 0xFF) in 90L..170L && (middle and 0xFF) in 90L..170L, "the middle copy is halfway: ${middle.toString(16)}")
        assertEquals(background.toLong() and 0xFFFFFFFFL, px.argb(100, 100), "nothing is drawn between copies")
    }

    @Test
    fun `a grid without its original draws the cells around an empty centre`() {
        val spec = RepeatSpec(
            layout = RepeatLayouts.GRID,
            columns = 3,
            rows = 3,
            spacing = Vec2(100.0, 100.0),
            opacity = RepeatRamp(0.5, 0.5),
            original = false,
        )
        val px = renderOnce(400, 400) {
            Box(Modifier.offset(170.dp, 170.dp).size(60.dp, 60.dp).documentRepeat(spec, resolver) { null }.background(Color.White))
        }
        assertEquals(background.toLong() and 0xFFFFFFFFL, px.argb(200, 200), "the original is hidden")
        for ((x, y) in listOf(100 to 100, 200 to 100, 300 to 300, 100 to 200)) {
            val c = px.argb(x, y)
            assertTrue((c shr 16 and 0xFF) in 120L..135L, "cell at $x,$y is half-opaque white: ${c.toString(16)}")
        }
    }

    @Test
    fun `a large field draws its copies from one bitmap with their colours and opacity`() {
        val spec = RepeatSpec(
            layout = RepeatLayouts.GRID,
            columns = 9,
            rows = 7,
            spacing = Vec2(100.0, 100.0),
            opacity = RepeatRamp(1.0, 0.5),
            colors = RepeatColorRamp("#FF0000", "#0000FF"),
            original = false,
        )
        assertTrue(dev.sebastiano.ciacola.document.RepeaterMath.copyCount(spec) >= SPRITE_MIN_COPIES)
        // The node's centre sits at (500, 400); cells are 100 apart.
        val px = renderOnce(1000, 800) {
            Box(Modifier.offset(480.dp, 390.dp).size(40.dp, 20.dp).documentRepeat(spec, resolver) { null }.background(Color.White))
        }
        assertEquals(background.toLong() and 0xFFFFFFFFL, px.argb(500, 400), "the original is hidden")
        val near = px.argb(600, 400)
        assertTrue((near shr 16 and 0xFF) > 170L && (near and 0xFF) < 100L, "the nearest cell is mostly red: ${near.toString(16)}")
        val corner = px.argb(900, 700)
        assertTrue((corner and 0xFF) in 110L..140L && (corner shr 16 and 0xFF) < 20L, "the corner cell is half-opaque blue: ${corner.toString(16)}")
        assertEquals(background.toLong() and 0xFFFFFFFFL, px.argb(550, 450), "nothing is drawn between cells")
    }

    @Test
    fun `overlapping translucent copies fade one by one`() {
        // Two white copies at half opacity, 50 px apart on a 100 px node: they overlap by half.
        val spec = RepeatSpec(count = 2, step = Vec2(50.0, 0.0), opacity = RepeatRamp(0.5, 0.5), original = false)
        val px = renderOnce(400, 200) {
            Box(Modifier.offset(50.dp, 50.dp).size(100.dp, 100.dp).documentRepeat(spec, resolver) { null }.background(Color.White))
        }
        val single = px.argb(125, 100) shr 16 and 0xFF
        val overlap = px.argb(175, 100) shr 16 and 0xFF
        assertTrue(single in 120L..135L, "one copy is half-opaque white: $single")
        assertTrue(overlap in 185L..197L, "two copies blend to about 75% white, not 50%: $overlap")
    }

    @Test
    fun `copies with a translucent colour fade one by one`() {
        // 30 white copies 100 px wide, 50 px apart, both ramp ends half-transparent white: every point
        // inside the run is covered by exactly two copies.
        val half = "#80FFFFFF"
        val spec = RepeatSpec(count = 30, step = Vec2(50.0, 0.0), colors = RepeatColorRamp(half, half), original = false)
        val px = renderOnce(1700, 100) {
            Box(Modifier.offset(0.dp, 30.dp).size(100.dp, 40.dp).documentRepeat(spec, resolver) { null }.background(Color.White))
        }
        val single = px.argb(75, 50) shr 16 and 0xFF
        assertTrue(single in 120L..135L, "one copy is half-opaque white: $single")
        for (x in listOf(175, 775, 1475)) {
            val overlap = px.argb(x, 50) shr 16 and 0xFF
            assertTrue(overlap in 185L..197L, "two copies blend to about 75% white at x=$x, not 50%: $overlap")
        }
    }

    @Test
    fun `a huge grid draws its capped copies without throwing`() {
        val spec = RepeatSpec(layout = RepeatLayouts.GRID, columns = 50_000, rows = 50_000, spacing = Vec2(4.0, 4.0), original = false)
        val px = renderOnce(400, 400) {
            Box(Modifier.offset(198.dp, 198.dp).size(2.dp, 2.dp).documentRepeat(spec, resolver) { null }.background(Color.White))
        }
        assertEquals(400, px.width)
    }

    @Test
    fun `a motion turns the copies at draw time`() {
        val spec = RepeatSpec(count = 1, step = Vec2(100.0, 0.0), colors = RepeatColorRamp("#00FF00", "#00FF00"))
        val px = renderOnce(400, 400) {
            Box(Modifier.offset(150.dp, 150.dp).size(40.dp, 40.dp).documentRepeat(spec, resolver) { RepeatMotion(turnDeg = 90f) }.background(Color.White))
        }
        assertEquals(0xFF00FF00L, px.argb(170, 270), "turned a quarter, the copy sits below")
        assertEquals(background.toLong() and 0xFFFFFFFFL, px.argb(270, 170), "and no longer to the right")
    }

    // --- Frame budget -------------------------------------------------------------------------

    private data class Case(val name: String, val frames: Int, val content: @Composable (frame: () -> Int) -> Unit)

    private val cases = listOf(
        Case("depth stack, 30 copies, turning", 60) { frame ->
            Box(Modifier.fillMaxSize().background(Color(0xFF0B0D12))) {
                val spec = RepeatSpec(count = 30, step = Vec2(4.0, 4.0), colors = RepeatColorRamp("#FF6B5E", "#1A1426"))
                Box(
                    Modifier.offset(160.dp, 380.dp).size(1600.dp, 280.dp)
                        .documentRepeat(spec, resolver) { RepeatMotion(turnDeg = 3f * frame()) },
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText("DEPTH", style = TextStyle(color = Color(0xFFF4F1EA), fontSize = 240.sp, fontWeight = FontWeight.ExtraBold))
                }
            }
        },
        Case("depth stack, 30 copies, fading, turning", 60) { frame ->
            // Translucent copies each take their own offscreen layer (see drawCopies).
            Box(Modifier.fillMaxSize().background(Color(0xFF0B0D12))) {
                val spec = RepeatSpec(count = 30, step = Vec2(4.0, 4.0), opacity = RepeatRamp(0.9, 0.2), colors = RepeatColorRamp("#FF6B5E", "#1A1426"))
                Box(
                    Modifier.offset(160.dp, 380.dp).size(1600.dp, 280.dp)
                        .documentRepeat(spec, resolver) { RepeatMotion(turnDeg = 3f * frame()) },
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText("DEPTH", style = TextStyle(color = Color(0xFFF4F1EA), fontSize = 240.sp, fontWeight = FontWeight.ExtraBold))
                }
            }
        },
        Case("letter field, 104 copies, ripple", 60) { frame -> letterField(columns = 8, rows = 13, frame = frame) },
        Case("letter field, 209 copies, ripple", 60) { frame -> letterField(columns = 15, rows = 14, frame = frame) },
        Case("letter field, 399 copies, ripple", 60) { frame -> letterField(columns = 21, rows = 19, frame = frame) },
    )

    @Composable
    private fun letterField(columns: Int, rows: Int, frame: () -> Int) {
        // The sample deck's word at 8 columns; smaller (so cells never overlap) for denser fields.
        val fit = (8f / columns).coerceAtMost(1f)
        Box(Modifier.fillMaxSize().background(Color(0xFF0B0D12))) {
            val spec = RepeatSpec(
                layout = RepeatLayouts.GRID,
                columns = columns,
                rows = rows,
                spacing = Vec2(1900.0 / columns, 1100.0 / rows),
                scale = RepeatRamp(1.0, 0.8),
                opacity = RepeatRamp(0.55, 0.12),
                colors = RepeatColorRamp("#FF6B5E", "#A9B0C0"),
                original = false,
            )
            Box(
                Modifier.offset((960 - 130 * fit).dp, (540 - 40 * fit).dp).size((260 * fit).dp, (80 * fit).dp).documentRepeat(spec, resolver) {
                    val p = frame() / 60f
                    RepeatMotion(wave = sin(PI.toFloat() * p), wavePhase = p, phasePerCopy = 0.14f, liftEm = 0.3f, swell = 0.2f, tiltDeg = 6f, dim = 0.5f)
                },
                contentAlignment = Alignment.Center,
            ) {
                BasicText("LETTER", style = TextStyle(color = Color(0xFFA9B0C0), fontSize = (48 * fit).sp, fontWeight = FontWeight.Bold))
            }
            Box(Modifier.offset(160.dp, 430.dp).size(1600.dp, 220.dp), contentAlignment = Alignment.Center) {
                BasicText(
                    "Letter Field",
                    style = TextStyle(color = Color(0xFFF4F1EA), fontSize = 180.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center),
                )
            }
        }
    }

    @Test
    fun frameBudget() {
        MagicTextV2TestSupport.ensureComposeRegistered()
        val gpuBackend = GpuBackend.forHost(System.getProperty("os.name").orEmpty())
        val probe = probeHardwareGpu(gpuBackend)
        val backends = buildList<Pair<String, GpuBackend?>> {
            if (probe.description != null) add(gpuBackend.label to gpuBackend)
            add("CPU" to null)
        }
        val report = StringBuilder("\n=== repeater frame budget (1920x1080) ===\n")
        report.append("  GPU  : ${probe.description ?: "none (${probe.skipReason})"}\n")
        val failures = mutableListOf<String>()
        for ((backendName, gpu) in backends) {
            // 60 fps on the GPU the app draws with. The CPU raster backend redraws the whole slide in
            // software, so it is a reference only: reported, never gated.
            val budget = FrameBudgets.GPU_BUDGET_MS
            for (case in cases) {
                // The scene and its GPU context live on the event thread, so Compose's delayed rect
                // callbacks cannot run during a frame. Only the frames inside measure() are timed.
                val times = onComposeUiThread { if (gpu == null) measure(case, null) else gpu.withDirectContext { measure(case, it) } }
                report.append(
                    String.format(Locale.US, "  [%-6s] %-34s | p50=%6.3f ms p95=%6.3f ms max=%7.3f ms\n", backendName, case.name, times[0], times[1], times[2]),
                )
                if (gpu != null && times[1] >= budget) failures += "${case.name} ($backendName) p95=%.3f ms over %.2f ms".format(Locale.US, times[1], budget)
            }
        }
        println(report)
        FrameBudgets.check(failures, report)
    }

    /** p50, p95 and max frame time in ms over [Case.frames] frames, after one warm-up pass. */
    private fun measure(case: Case, gpuContext: DirectContext?): DoubleArray {
        val w = 1920
        val h = 1080
        val surface = if (gpuContext != null) {
            Surface.makeRenderTarget(gpuContext, false, ImageInfo.makeN32Premul(w, h)) ?: error("No ${w}x$h GPU render target")
        } else {
            Surface.makeRasterN32Premul(w, h)
        }
        val canvas = surface.canvas.asComposeCanvas()
        val recomposer = FrameRecomposer(Dispatchers.Unconfined)
        val scene = CanvasLayersComposeScene(frameRecomposer = recomposer, density = Density(1f), size = IntSize(w, h))
        val frame = mutableIntStateOf(0)
        var seq = 0L
        fun render(i: Int) {
            frame.intValue = i
            Snapshot.sendApplyNotifications()
            recomposer.performFrame(seq++ * 16_666_667L)
            scene.measureAndLayout()
            surface.canvas.clear(background)
            scene.draw(canvas)
            gpuContext?.flushAndSubmit(surface, syncCpu = true)
        }
        val durations = DoubleArray(case.frames)
        try {
            scene.setContent { case.content { frame.intValue } }
            for (i in 0 until case.frames) render(i)
            for (i in 0 until case.frames) {
                val t0 = System.nanoTime()
                render(i)
                durations[i] = (System.nanoTime() - t0) / 1_000_000.0
            }
        } finally {
            scene.close()
            recomposer.close()
            surface.close()
        }
        val sorted = durations.sorted()
        return doubleArrayOf(sorted[sorted.size / 2], sorted[(sorted.size * 0.95).toInt().coerceAtMost(sorted.lastIndex)], sorted.last())
    }
}
