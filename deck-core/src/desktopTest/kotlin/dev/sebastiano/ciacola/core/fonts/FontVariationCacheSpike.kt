package dev.sebastiano.ciacola.core.fonts

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation as ComposeFontVariation
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font as ComposeFont
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import java.io.File
import java.lang.management.ManagementFactory
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import org.jetbrains.skia.Color
import org.jetbrains.skia.Data
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontVariation
import org.jetbrains.skia.Graphics
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Surface
import org.jetbrains.skia.Typeface

/**
 * Measurement spike for issue #43. Not a regression test: it only runs when
 * `CIACOLA_SPIKE=1` is set, and prints numbers instead of asserting on them.
 *
 * ```
 * CIACOLA_SPIKE=1 ./gradlew :deck-core:desktopTest --tests '*FontVariationCacheSpike*' -i
 * ```
 */
class FontVariationCacheSpike {

    private val enabled = System.getenv("CIACOLA_SPIKE") == "1"

    private fun fontsDir(): File =
        listOf(File("deck/src/desktopMain/resources/fonts"), File("../deck/src/desktopMain/resources/fonts"))
            .first { it.isDirectory }

    private fun loadBase(name: String): Pair<ByteArray, Typeface> {
        val bytes = File(fontsDir(), name).readBytes()
        val data = Data.makeFromBytes(bytes)
        val tf = try {
            FontMgr.default.makeFromData(data, 0)!!
        } finally {
            data.close()
        }
        return bytes to tf
    }

    private val threadBean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private fun allocatedBytes(): Long = threadBean.getThreadAllocatedBytes(Thread.currentThread().id)

    /** Resident set size in KB (Linux /proc, otherwise `ps`, which works on macOS). */
    private fun rssKb(): Long {
        val status = File("/proc/self/status")
        if (status.exists()) {
            return status.readLines().firstOrNull { it.startsWith("VmRSS:") }
                ?.split(Regex("\\s+"))?.get(1)?.toLong() ?: -1L
        }
        val proc = ProcessBuilder("ps", "-o", "rss=", "-p", ProcessHandle.current().pid().toString()).start()
        return proc.inputStream.bufferedReader().readText().trim().toLongOrNull() ?: -1L
    }

    private fun settle() {
        repeat(3) {
            System.gc()
            System.runFinalization()
            Thread.sleep(50)
        }
    }

    private fun log(msg: String) = println("[spike] $msg")

    // ---------------------------------------------------------------------------------------
    // Candidate cache: quantized, bounded LRU of cloned typefaces, owned by one render thread.
    // ---------------------------------------------------------------------------------------

    private class VariationCache(private val base: Typeface, private val capacity: Int) {
        var hits = 0L
        var misses = 0L
        var evictions = 0L

        private val map = object : LinkedHashMap<String, Typeface>(capacity * 2, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Typeface>): Boolean {
                if (size > capacity) {
                    eldest.value.close()
                    evictions++
                    return true
                }
                return false
            }
        }

        fun get(tag: String, quantizedValue: Float): Typeface {
            val key = "$tag=$quantizedValue"
            map[key]?.let {
                hits++
                return it
            }
            misses++
            val clone = base.makeClone(arrayOf(FontVariation(tag, quantizedValue)), 0)
            map[key] = clone
            return clone
        }

        val size: Int get() = map.size

        fun close() {
            map.values.forEach { it.close() }
            map.clear()
        }
    }

    private fun quantize(value: Float, step: Float): Float = (value / step).roundToInt() * step

    // ---------------------------------------------------------------------------------------
    // 1. Raw clone cost
    // ---------------------------------------------------------------------------------------

    @Test
    fun `1 makeClone cost`() {
        if (!enabled) return
        for (name in listOf("Roboto-VariableFont_wdth_wght.ttf", "GoogleSans-VariableFont_GRAD_opsz_wght.ttf")) {
            val (_, base) = loadBase(name)
            // warmup
            repeat(500) { base.makeClone(arrayOf(FontVariation("wght", 100f + it)), 0).close() }
            val n = 5_000
            val a0 = allocatedBytes()
            val t0 = System.nanoTime()
            repeat(n) { i -> base.makeClone(arrayOf(FontVariation("wght", 100f + (i % 800))), 0).close() }
            val t1 = System.nanoTime()
            val a1 = allocatedBytes()
            log("$name makeClone+close: ${"%.1f".format((t1 - t0) / 1e3 / n)} us/clone, JVM alloc ${(a1 - a0) / n} B/clone")
            base.close()
        }
    }

    // ---------------------------------------------------------------------------------------
    // 2. Native memory: closed clones vs clones left to the GC cleaner
    // ---------------------------------------------------------------------------------------

    @Test
    fun `2 native memory with and without close`() {
        if (!enabled) return
        val (_, base) = loadBase("Roboto-VariableFont_wdth_wght.ttf")
        val surface = Surface.makeRasterN32Premul(256, 64)
        val paint = Paint().apply { color = Color.BLACK }
        val n = 20_000

        fun run(label: String, closeEach: Boolean) {
            settle()
            val rss0 = rssKb()
            var peak = rss0
            val held = ArrayList<Typeface>()
            repeat(n) { i ->
                val tf = base.makeClone(arrayOf(FontVariation("wght", 100f + (i % 8000) / 10f)), 0)
                // Draw so a glyph strike is materialised, like a real frame would.
                Font(tf, 32f).use { f -> surface.canvas.drawString("Ag", 4f, 40f, f, paint) }
                if (closeEach) tf.close() else held += tf
                if (i % 2_000 == 0) peak = maxOf(peak, rssKb())
            }
            val rssHeld = rssKb()
            held.forEach { it.close() }
            held.clear()
            settle()
            val rssAfter = rssKb()
            log(
                "$label: RSS start=${rss0 / 1024}MB peak=${maxOf(peak, rssHeld) / 1024}MB " +
                    "afterLoop=${rssHeld / 1024}MB afterRelease=${rssAfter / 1024}MB " +
                    "| skia fontCache=${Graphics.fontCacheUsed / 1024}KB/${Graphics.fontCacheLimit / 1024}KB " +
                    "count=${Graphics.fontCacheCountUsed}/${Graphics.fontCacheCountLimit}",
            )
        }
        run("close-each (bounded)", closeEach = true)
        run("hold-all (unbounded cache)", closeEach = false)
        surface.close()
        base.close()
    }

    // ---------------------------------------------------------------------------------------
    // 3. Frame simulation: 48-glyph per-character wght wave at 60 fps for 20 s (1200 frames)
    // ---------------------------------------------------------------------------------------

    private data class FrameStats(val p50: Double, val p95: Double, val p99: Double, val max: Double, val allocPerFrame: Long)

    private fun stats(times: List<Long>, alloc: Long): FrameStats {
        val s = times.sorted()
        fun pct(p: Double) = s[((s.size - 1) * p).toInt()] / 1e6
        return FrameStats(pct(0.5), pct(0.95), pct(0.99), s.last() / 1e6, alloc / times.size)
    }

    private fun fmt(s: FrameStats) =
        "p50=${"%.2f".format(s.p50)}ms p95=${"%.2f".format(s.p95)}ms p99=${"%.2f".format(s.p99)}ms " +
            "max=${"%.2f".format(s.max)}ms alloc=${s.allocPerFrame / 1024}KB/frame"

    @Test
    fun `3 per-character wave frame time`() {
        if (!enabled) return
        val (_, base) = loadBase("Roboto-VariableFont_wdth_wght.ttf")
        val text = "Variable fonts animate at sixty frames a second!"
        val surface = Surface.makeRasterN32Premul(1920, 200)
        val paint = Paint().apply { color = Color.BLACK }
        val frames = 1_200
        val wghtMin = 100f
        val wghtMax = 900f

        fun wght(frame: Int, index: Int): Float {
            val phase = 2 * PI * (frame / 60.0 / 2.0) - index * 0.35 // 2 s period, phase offset per glyph
            return (wghtMin + (wghtMax - wghtMin) * (0.5 + 0.5 * sin(phase))).toFloat()
        }

        fun drawFrame(frame: Int, typefaceFor: (Int, Float) -> Typeface, release: (Typeface) -> Unit) {
            val canvas = surface.canvas
            canvas.clear(Color.WHITE)
            var x = 10f
            text.forEachIndexed { i, ch ->
                val tf = typefaceFor(i, wght(frame, i))
                Font(tf, 48f).use { f ->
                    val s = ch.toString()
                    canvas.drawString(s, x, 120f, f, paint)
                    x += f.measureTextWidth(s)
                }
                release(tf)
            }
            surface.flushAndSubmit()
        }

        fun measure(label: String, typefaceFor: (Int, Float) -> Typeface, release: (Typeface) -> Unit, after: () -> String = { "" }) {
            repeat(60) { drawFrame(it, typefaceFor, release) } // warmup
            settle()
            val rss0 = rssKb()
            val times = ArrayList<Long>(frames)
            val a0 = allocatedBytes()
            for (frame in 0 until frames) {
                val t0 = System.nanoTime()
                drawFrame(frame, typefaceFor, release)
                times += System.nanoTime() - t0
            }
            val a1 = allocatedBytes()
            log("$label: ${fmt(stats(times, a1 - a0))} RSSΔ=${(rssKb() - rss0) / 1024}MB ${after()}")
        }

        // Baseline: static base typeface (no variation at all) — lower bound for drawing cost.
        measure("A static base (no axes)", { _, _ -> base }, {})

        // No cache: clone every glyph every frame, close immediately.
        measure("B clone-per-glyph, close", { _, w -> base.makeClone(arrayOf(FontVariation("wght", w)), 0) }, { it.close() })

        // Exact-value unbounded map: what a naive cache does.
        run {
            val map = HashMap<Float, Typeface>()
            measure(
                "C exact unbounded map",
                { _, w -> map.getOrPut(w) { base.makeClone(arrayOf(FontVariation("wght", w)), 0) } },
                {},
                { "entries=${map.size}" },
            )
            map.values.forEach { it.close() }
        }

        for ((step, cap) in listOf(1f to 1024, 1f to 128, 4f to 256, 8f to 128, 0.1f to 256)) {
            val cache = VariationCache(base, cap)
            measure(
                "D LRU step=$step cap=$cap",
                { _, w -> cache.get("wght", quantize(w, step)) },
                {},
                {
                    val total = cache.hits + cache.misses
                    "size=${cache.size} hit=${"%.1f".format(100.0 * cache.hits / total)}% evictions=${cache.evictions}"
                },
            )
            cache.close()
        }
        log(
            "skia fontCache=${Graphics.fontCacheUsed / 1024}KB/${Graphics.fontCacheLimit / 1024}KB " +
                "count=${Graphics.fontCacheCountUsed}/${Graphics.fontCacheCountLimit}",
        )
        surface.close()
        base.close()
    }

    // ---------------------------------------------------------------------------------------
    // 4. Safety: closing the Kotlin Typeface while a Font still references it
    // ---------------------------------------------------------------------------------------

    @Test
    fun `4 evicting a typeface still referenced by a Font`() {
        if (!enabled) return
        val (_, base) = loadBase("Roboto-VariableFont_wdth_wght.ttf")
        val surface = Surface.makeRasterN32Premul(200, 80)
        val paint = Paint().apply { color = Color.BLACK }
        val clone = base.makeClone(arrayOf(FontVariation("wght", 850f)), 0)
        val font = Font(clone, 48f)
        clone.close() // simulate LRU eviction mid-frame
        settle()
        surface.canvas.clear(Color.WHITE)
        surface.canvas.drawString("Wg", 10f, 60f, font, paint)
        val width = font.measureTextWidth("Wg")
        val img = surface.makeImageSnapshot()
        val bmp = org.jetbrains.skia.Bitmap.makeFromImage(img)
        var dark = 0
        for (y in 0 until 80) for (x in 0 until 200) if (bmp.getColor(x, y) != Color.WHITE) dark++
        log("draw after clone.close(): width=$width darkPixels=$dark (non-zero => Font keeps native ref)")
        font.close()
        surface.close()
        base.close()
    }

    // ---------------------------------------------------------------------------------------
    // 5. Compose path baseline: a new FontFamily per distinct axis value
    // ---------------------------------------------------------------------------------------

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun `5 compose FontFamily per frame baseline`() {
        if (!enabled) return
        val bytes = File(fontsDir(), "Roboto-VariableFont_wdth_wght.ttf").readBytes()
        registerSkikoComposeImplementation() // Compose 1.13 needs a text implementation registered.
        val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)
        val frames = 600
        fun familyFor(w: Int) = FontFamily(
            ComposeFont(
                identity = "roboto-wght-$w",
                data = bytes,
                variationSettings = ComposeFontVariation.Settings(ComposeFontVariation.weight(w)),
            ),
        )
        repeat(30) { measurer.measure("Variable", TextStyle(fontFamily = familyFor(100 + it), fontSize = 48.sp)) }
        settle()
        val rss0 = rssKb()
        val times = ArrayList<Long>(frames)
        val a0 = allocatedBytes()
        for (frame in 0 until frames) {
            val w = 100 + ((frame * 4) % 800) + 1 // distinct-ish value per frame
            val t0 = System.nanoTime()
            measurer.measure("Variable", TextStyle(fontFamily = familyFor(w), fontSize = 48.sp))
            times += System.nanoTime() - t0
        }
        val a1 = allocatedBytes()
        settle()
        log("E compose new FontFamily per frame (1 run, 1 axis): ${fmt(stats(times, a1 - a0))} RSSΔ=${(rssKb() - rss0) / 1024}MB")
    }
}
