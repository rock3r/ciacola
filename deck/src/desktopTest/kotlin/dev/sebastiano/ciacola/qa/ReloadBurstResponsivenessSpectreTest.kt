package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckMigrations
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.onTimelinePlanForTesting
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Real-window check that Studio stays responsive while a script rewrites the deck file many times in
 * a row. Every rewrite goes through the file watcher and reloads the store. The test measures how
 * long the AWT event thread takes to run an empty task during the burst: input events wait in the
 * same queue, so this is the input latency a user feels.
 *
 * It runs the burst twice: once with the real plan cost of a small deck, and once with every
 * timeline plan slowed to [SLOW_PLAN_MILLIS], which stands in for a large deck.
 */
@OptIn(ExperimentalPathApi::class)
class ReloadBurstResponsivenessSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(base: DeckDocument, version: Int): DeckDocument = base.copy(
        slides = (0 until 6).map { s ->
            SlideSpec(
                id = "s$s",
                title = "Slide $s",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = (0 until 4).map { n ->
                    NodeSpec(
                        id = "s$s-n$n",
                        frame = FrameSpec(x = 120.0, y = 100.0 + n * 200.0, w = 1400.0, h = 120.0),
                        text = TextPayload(RichTextValue.Plain("Slide $s, line $n")),
                        builds = listOf(
                            Build.Enter(beat = 1, effect = "fade", delayMs = if (s == 0 && n == 0) version * STEP_DELAY_MS else 0, durationMs = 400),
                        ),
                    )
                },
            )
        },
    )

    private class Burst(val label: String, val maxMs: Long, val p95Ms: Long, val samples: Int, val plans: Int, val uiPlans: Int) {
        override fun toString() = "$label: event-thread latency max $maxMs ms, p95 $p95Ms ms ($samples samples); plans $plans, on the event thread $uiPlans"
    }

    @Test
    fun studioStaysResponsiveWhileTheDeckFileIsRewrittenInAFastLoop(): Unit = runSpectreTest(timeout = 300.seconds) {
        val decks = createWritableDecksTempCopy("ciacola-reload-burst-")
        try {
            val deckFile = decks.resolve("foundation.deck.json")
            val decoded = DeckDocumentCodec.decode(
                rawText = Files.readString(deckFile),
                specimens = DeckCatalog.byId("foundation").specimens,
                migrations = DeckMigrations.Default,
            )
            val base = checkNotNull((decoded as? DeckDecodeResult.Success)?.document) { "The foundation deck does not decode" }
            writeAtomically(deckFile, fixture(base, version = 0))

            val studio = qa.launchStudio(
                preset = DeckThemePreset.StageDark,
                windowSize = DpSize(1360.dp, 900.dp),
                deckId = "foundation",
                decksDir = decks,
                timelineDocked = true,
                timelineExpanded = true,
                mountSyncGate = true,
                worker = "reload-burst",
            )
            with(studio) {
                openTimeline()
                settle()
                waitForWindowVisualIdle()

                val planOnEventThread = ConcurrentLinkedQueue<Boolean>()
                var slowPlanMillis = 0L
                controller.onTimelinePlanForTesting = {
                    planOnEventThread += SwingUtilities.isEventDispatchThread()
                    if (slowPlanMillis > 0) Thread.sleep(slowPlanMillis)
                }
                fun secondSlideStepStart(): Int =
                    controller.snapshot.snapshot.stateSpans.first { !it.isHold && !it.isBoundary && it.sceneIndex == 1 && it.frameIndex == 0 }.startMs
                val startAtVersion0 = secondSlideStepStart()

                var version = 0
                suspend fun burst(label: String, slowMillis: Long): Burst {
                    slowPlanMillis = slowMillis
                    planOnEventThread.clear()
                    val latencies = ConcurrentLinkedQueue<Long>()
                    val probing = AtomicBoolean(true)
                    val probe = Thread {
                        while (probing.get()) {
                            val t0 = System.nanoTime()
                            SwingUtilities.invokeAndWait { }
                            latencies += (System.nanoTime() - t0) / 1_000_000
                            Thread.sleep(5)
                        }
                    }.apply { isDaemon = true; start() }
                    repeat(REWRITES) {
                        version++
                        writeAtomically(deckFile, fixture(base, version))
                        Thread.sleep(REWRITE_INTERVAL_MS)
                    }
                    val expectedStart = startAtVersion0 + version * STEP_DELAY_MS
                    automator.waitUntil(description = "timeline planned from the last rewrite", timeout = 60.seconds) {
                        secondSlideStepStart() == expectedStart
                    }
                    probing.set(false)
                    probe.join()
                    val sorted = latencies.sorted()
                    return Burst(
                        label = label,
                        maxMs = sorted.last(),
                        p95Ms = sorted[(sorted.size * 95 / 100).coerceAtMost(sorted.size - 1)],
                        samples = sorted.size,
                        plans = planOnEventThread.size,
                        uiPlans = planOnEventThread.count { it },
                    )
                }

                val real = burst("real plan cost", slowMillis = 0)
                settle()
                val slow = burst("plans slowed to $SLOW_PLAN_MILLIS ms", slowMillis = SLOW_PLAN_MILLIS)
                controller.onTimelinePlanForTesting = null
                settle()
                capture("reload-burst-after.png")

                val report = "$REWRITES rewrites, $REWRITE_INTERVAL_MS ms apart\n$real\n$slow\n"
                println(report)
                File("build/reports").mkdirs()
                File("build/reports/reload-burst-responsiveness.txt").writeText(report)

                assertTrue(real.uiPlans == 0 && slow.uiPlans == 0, "Reloads planned on the event thread:\n$report")
                assertTrue(slow.maxMs < SLOW_PLAN_MILLIS, "The event thread stalled while plans took $SLOW_PLAN_MILLIS ms:\n$report")
            }
        } finally {
            decks.deleteRecursively()
        }
    }

    private fun writeAtomically(target: Path, doc: DeckDocument) {
        val tmp = target.resolveSibling(".agent-${System.nanoTime()}.tmp")
        Files.writeString(tmp, CanonicalJson.print(doc))
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private companion object {
        const val REWRITES = 40
        const val REWRITE_INTERVAL_MS = 25L
        const val STEP_DELAY_MS = 50
        const val SLOW_PLAN_MILLIS = 300L
    }
}
