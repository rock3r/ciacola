package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintEngine
import dev.sebastiano.ciacola.inspector.lint.closeSharedDeckCheckScenes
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
 * Measures the first full-deck check after a deck switch: Studio makes a new check engine for each
 * deck it opens. It runs only with `-Dciacola.deckCheckBenchmark=true` and writes its table to
 * `deck/build/evidence`.
 *
 * "new-scene" closes the shared offscreen scene before each engine, so the check creates a scene, as
 * each engine did before the scene was shared. "shared" keeps the scene of the previous check. Each
 * round runs both variants on every deck, one after the other, so both see the same machine load, and
 * swaps their order every round.
 */
class DeckSwitchFirstCheckBenchmarkTest {

    private fun bundled(reg: DocumentDeckRegistration): DeckDocument {
        val raw = checkNotNull(Thread.currentThread().contextClassLoader.getResourceAsStream(reg.resourcePath))
            .use { String(it.readAllBytes(), StandardCharsets.UTF_8) }
        val decoded = DeckDocumentCodec.decode(rawText = raw, specimens = reg.specimens, effects = BuildEffectRegistry.Standard)
        return (decoded as DeckDecodeResult.Success).document
    }

    private val checkThread = Executors.newSingleThreadExecutor { r ->
        Thread(r, "benchmark-deck-check").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }.asCoroutineDispatcher()

    private class Sample(val checkMs: Double, val uiWaitMaxMs: Double)

    /** A new engine, as after a deck switch, and the time until its first full check is finished. */
    private suspend fun firstCheck(reg: DocumentDeckRegistration, document: DeckDocument, newScene: Boolean): Sample {
        if (newScene) closeSharedDeckCheckScenes()
        // A probe posts a task to the UI thread every 4 ms and records the longest wait.
        var uiWaitMaxNs = 0L
        val running = AtomicBoolean(true)
        val probe = Thread {
            while (running.get()) {
                val posted = System.nanoTime()
                EventQueue.invokeAndWait { }
                uiWaitMaxNs = maxOf(uiWaitMaxNs, System.nanoTime() - posted)
                Thread.sleep(4)
            }
        }.apply { isDaemon = true; start() }
        val checkMs = DocumentDeckLintEngine(specimens = reg.specimens).use { engine ->
            withContext(checkThread) {
                val t0 = System.nanoTime()
                engine.lintFullDeck(document, themeNames = document.themes.keys.toList(), ignoreStore = InsightsIgnoreStore.readOnly(warn = {}))
                (System.nanoTime() - t0) / 1e6
            }
        }
        running.set(false)
        probe.join()
        return Sample(checkMs, uiWaitMaxNs / 1e6)
    }

    @Test
    fun benchmark() = runBlocking {
        if (System.getProperty("ciacola.deckCheckBenchmark") != "true") return@runBlocking
        val out = Paths.get("build/evidence").also { Files.createDirectories(it) }
        val os = ManagementFactory.getOperatingSystemMXBean()
        val decks = AllDocumentDecks.entries.map { it to bundled(it) }
        // Warm up classes, fonts and shaders once, so the first measured run is not a cold JVM.
        for ((reg, doc) in decks) firstCheck(reg, doc, newScene = false)
        val rows = StringBuilder("round,deck,variant,load_avg_1m,first_check_ms,ui_wait_max_ms\n")
        for (round in 1..3) {
            for ((reg, doc) in decks) {
                // The second check of a deck finds warmer caches, so the variant that runs first changes each round.
                val variants = listOf("new-scene" to true, "shared" to false).let { if (round % 2 == 0) it.reversed() else it }
                for ((variant, newScene) in variants) {
                    val load = os.systemLoadAverage
                    val s = firstCheck(reg, doc, newScene)
                    rows.append(String.format(Locale.US, "%d,%s,%s,%.2f,%.1f,%.1f\n", round, reg.id, variant, load, s.checkMs, s.uiWaitMaxMs))
                }
            }
        }
        Files.writeString(out.resolve("deck-switch-first-check.csv"), rows)
        println(rows)
    }
}
