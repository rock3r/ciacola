package dev.sebastiano.ciacola.decks

import com.sun.management.OperatingSystemMXBean
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintEngine
import java.awt.EventQueue
import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Paths
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Measures a full-deck check with and without kept backdrop renders. It runs only with
 * `-Dciacola.deckCheckBenchmark=true` and writes its table to `deck/build/evidence`.
 *
 * Each round runs "without" and then "with" on fresh engines, so both see the same machine load.
 * The check runs on one low-priority thread, like Studio's check. A probe posts a task to the UI
 * thread every 4 ms and records how long it waited; it also samples the used heap.
 */
class DeckCheckRenderCacheBenchmarkTest {

    private class Sample(val wallMs: Double, val cpuMs: Double, val uiWaitP95Ms: Double, val uiWaitMaxMs: Double, val heapPeakMb: Double, val hits: Int, val misses: Int)

    private fun bundled(reg: DocumentDeckRegistration): DeckDocument {
        val raw = checkNotNull(Thread.currentThread().contextClassLoader.getResourceAsStream(reg.resourcePath))
            .use { String(it.readAllBytes(), StandardCharsets.UTF_8) }
        val decoded = DeckDocumentCodec.decode(rawText = raw, specimens = reg.specimens, effects = BuildEffectRegistry.Standard)
        return (decoded as DeckDecodeResult.Success).document
    }

    /** The edits of [DeckCheckRenderCacheSameFindingsTest]: recolored text, moved nodes, a removed and two swapped slides. */
    private fun edited(document: DeckDocument): DeckDocument {
        fun NodeSpec.edit(slideIndex: Int): NodeSpec = when {
            text != null && slideIndex % 3 == 0 -> copy(text = text!!.copy(color = "#202020"))
            frame != null && slideIndex % 4 == 1 -> copy(frame = frame!!.copy(x = (frame!!.x ?: 0.0) + 400.0))
            else -> this
        }
        val slides = document.slides.mapIndexed { i, slide ->
            slide.copy(nodes = slide.nodes.mapIndexed { n, node -> if (n == 0) node.edit(i) else node })
        }.dropLast(1).toMutableList()
        if (slides.size > 2) slides[1] = slides[2].also { slides[2] = slides[1] }
        return document.copy(slides = slides)
    }

    private val checkThread = Executors.newSingleThreadExecutor { r ->
        Thread(r, "benchmark-deck-check").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }.asCoroutineDispatcher()

    private suspend fun check(engine: DocumentDeckLintEngine, document: DeckDocument) = withContext(checkThread) {
        engine.lintFullDeck(document, themeNames = document.themes.keys.toList(), ignoreStore = InsightsIgnoreStore.readOnly(warn = {}))
    }

    private suspend fun measure(reg: DocumentDeckRegistration, original: DeckDocument, recheck: Boolean, cacheBytes: Long?): Sample {
        val engine = if (cacheBytes == null) DocumentDeckLintEngine(specimens = reg.specimens) else DocumentDeckLintEngine(specimens = reg.specimens, renderCacheMaxBytes = cacheBytes)
        engine.use {
            val document = if (recheck) {
                check(engine, original)
                edited(original)
            } else {
                original
            }
            System.gc()
            val mem = ManagementFactory.getMemoryMXBean()
            val baseHeap = mem.heapMemoryUsage.used
            val waits = ArrayList<Long>()
            var peakHeap = baseHeap
            val running = AtomicBoolean(true)
            val probe = Thread {
                while (running.get()) {
                    val posted = System.nanoTime()
                    EventQueue.invokeAndWait { }
                    val waited = System.nanoTime() - posted
                    synchronized(waits) { waits += waited }
                    peakHeap = maxOf(peakHeap, mem.heapMemoryUsage.used)
                    Thread.sleep(4)
                }
            }.apply { isDaemon = true; start() }
            val os = ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean
            val before = engine.renderCacheStats()
            val cpu0 = os.processCpuTime
            val t0 = System.nanoTime()
            check(engine, document)
            val wallMs = (System.nanoTime() - t0) / 1e6
            val cpuMs = (os.processCpuTime - cpu0) / 1e6
            running.set(false)
            probe.join()
            val after = engine.renderCacheStats()
            val sorted = synchronized(waits) { waits.sorted() }
            return Sample(
                wallMs = wallMs,
                cpuMs = cpuMs,
                uiWaitP95Ms = sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.lastIndex)] / 1e6,
                uiWaitMaxMs = sorted.last() / 1e6,
                heapPeakMb = (peakHeap - baseHeap) / (1024.0 * 1024.0),
                hits = after.hits - before.hits,
                misses = after.misses - before.misses,
            )
        }
    }

    @Test
    fun benchmark() = runBlocking {
        if (System.getProperty("ciacola.deckCheckBenchmark") != "true") return@runBlocking
        val out = Paths.get("build/evidence").also { Files.createDirectories(it) }
        val rows = StringBuilder("deck,scenario,variant,round,wall_ms,cpu_ms,ui_wait_p95_ms,ui_wait_max_ms,heap_peak_mb,cache_hits,cache_misses\n")
        // Warm up classes, fonts and shaders once, so the first measured run is not a cold JVM.
        for (reg in AllDocumentDecks.entries) measure(reg, bundled(reg), recheck = false, cacheBytes = 0L)
        for (reg in AllDocumentDecks.entries) {
            val original = bundled(reg)
            for (recheck in listOf(false, true)) {
                for (round in 1..3) {
                    for ((variant, bytes) in listOf("without" to 0L, "with" to null)) {
                        val s = measure(reg, original, recheck, bytes)
                        val scenario = if (recheck) "recheck-after-edits" else "first-check"
                        rows.append(
                            String.format(
                                Locale.US, "%s,%s,%s,%d,%.1f,%.1f,%.2f,%.2f,%.1f,%d,%d\n",
                                reg.id, scenario, variant, round, s.wallMs, s.cpuMs, s.uiWaitP95Ms, s.uiWaitMaxMs, s.heapPeakMb, s.hits, s.misses,
                            ),
                        )
                    }
                }
            }
        }
        Files.writeString(out.resolve("deck-check-render-cache.csv"), rows)
        println(rows)
    }
}
