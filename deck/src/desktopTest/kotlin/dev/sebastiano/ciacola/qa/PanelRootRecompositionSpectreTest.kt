package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule

/**
 * Real-window check for #229: in a Studio window with the Timeline docked and expanded, editing an
 * element's property and scrubbing the playhead must not recompose the panel roots that do not show
 * the change.
 *
 * Each phase drives one change per frame. It counts how often each probed panel root composed
 * ([StudioCompositionProbe]), the intervals between frames, and how long the event thread takes to
 * run an empty task (the input latency a user feels). Frame intervals go to a CSV file in the QA
 * evidence directory, printed as `PANEL_ROOT_CSV`.
 */
class PanelRootRecompositionSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private class Phase(
        val label: String,
        val roots: Map<String, Int>,
        val frameMs: List<Double>,
        val latencyMs: List<Long>,
    ) {
        private fun List<Double>.pct(p: Int): Double = sorted().let { it[(it.size * p / 100).coerceAtMost(it.lastIndex)] }
        private fun List<Long>.pctL(p: Int): Long = sorted().let { it[(it.size * p / 100).coerceAtMost(it.lastIndex)] }

        override fun toString(): String = buildString {
            append("$label: roots $roots; ")
            append("frames ${frameMs.size} p50 %.1f p95 %.1f max %.1f ms; ".format(frameMs.pct(50), frameMs.pct(95), frameMs.max()))
            append("event-thread latency p50 ${latencyMs.pctL(50)} p95 ${latencyMs.pctL(95)} max ${latencyMs.max()} ms")
        }
    }

    private fun fixture(): DeckDocument = DeckDocument(
        id = "panel-root-recomposition",
        title = "Panel roots",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = (0 until SLIDES).map { s ->
            SlideSpec(
                id = "s$s",
                title = "Slide $s",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = (0 until 6).map { n ->
                    NodeSpec(
                        id = "s$s-n$n",
                        frame = FrameSpec(x = 120.0, y = 80.0 + n * 150.0, w = 1400.0, h = 120.0),
                        text = TextPayload(RichTextValue.Plain("Slide $s, line $n")),
                        builds = listOf(Build.Enter(beat = 1 + n % 2, effect = "fade", durationMs = 400)),
                    )
                },
            )
        },
    )

    @Test
    fun editingAPropertyAndScrubbingLeaveTheUnrelatedPanelRootsAlone(): Unit = runSpectreTest(timeout = 240.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            windowSize = DpSize(1440.dp, 920.dp),
            timelineDocked = true,
            timelineExpanded = true,
            documentFactory = { fixture() to DeckSpecimenRegistry.Empty },
            worker = "panel-root-recomposition",
        )
        val counts = ConcurrentHashMap<String, AtomicInteger>()
        try {
            with(studio) {
                openTimeline()
                onUi {
                    elementController.selectLocation("s0", 0)
                    elementController.selectNode("s0-n0")
                }
                settle()
                waitForWindowVisualIdle()
                StudioCompositionProbe.listener = { counts.computeIfAbsent(it) { AtomicInteger() }.incrementAndGet() }

                suspend fun phase(label: String, frames: Int, before: () -> Unit = {}, after: () -> Unit = {}, step: (Int) -> Unit): Phase {
                    settle()
                    val start = counts.mapValues { it.value.get() }
                    val latencies = ConcurrentLinkedQueue<Long>()
                    val probing = AtomicBoolean(true)
                    val probe = Thread {
                        while (probing.get()) {
                            val t0 = System.nanoTime()
                            SwingUtilities.invokeAndWait { }
                            latencies += (System.nanoTime() - t0) / 1_000_000
                            Thread.sleep(4)
                        }
                    }.apply { isDaemon = true; start() }
                    val intervals = onUi {
                        val out = ArrayList<Double>(frames)
                        before()
                        var last = withFrameNanos { it }
                        repeat(frames) { i ->
                            step(i)
                            val now = withFrameNanos { it }
                            out += (now - last) / 1_000_000.0
                            last = now
                        }
                        after()
                        out
                    }
                    probing.set(false)
                    probe.join()
                    settle()
                    val roots = counts.mapValues { (k, v) -> v.get() - (start[k] ?: 0) }.toSortedMap()
                    return Phase(label, roots, intervals, latencies.toList().ifEmpty { listOf(0L) })
                }

                val selected = phase("edit the selected element's opacity", frames = 60) { i ->
                    elementController.applyPatchAtCurrentBeat("Opacity", buildJsonObject { put("opacity", 1.0 - (i % 10) * 0.05) })
                }
                val other = phase("edit another element's opacity", frames = 60) { i ->
                    store.edit("Opacity of s0-n1") { d ->
                        d.copy(slides = d.slides.map { s -> s.copy(nodes = s.nodes.map { n -> if (n.id == "s0-n1") n.copy(opacity = 1.0 - (i % 10) * 0.05) else n }) })
                    }
                }
                val totalMs = controller.snapshot.snapshot.totalDurationMs
                fun scrubStep(i: Int) = controller.seekToMs(((i + 1) * totalMs / 121), isTimelineScrub = true)
                // A first pass shows every slide on the stage once, so the measured pass is not
                // dominated by first-time slide loads.
                phase("warm-up scrub", frames = 120, before = { controller.isScrubbingRuler = true }, after = { controller.isScrubbingRuler = false }) {
                    scrubStep(it)
                }
                onUi { controller.seekToMs(0) }
                val scrub = phase(
                    label = "scrub the playhead",
                    frames = 120,
                    before = { controller.isScrubbingRuler = true },
                    after = { controller.isScrubbingRuler = false },
                ) { i -> scrubStep(i) }

                val phases = listOf(selected, other, scrub)
                phases.forEach { println("PANEL_ROOTS $it") }
                val csv = File(evidenceDir, "panel-root-frame-intervals.csv")
                csv.parentFile.mkdirs()
                csv.writeText(
                    buildString {
                        appendLine("phase,frame,intervalMs")
                        phases.forEach { p -> p.frameMs.forEachIndexed { i, ms -> appendLine("\"${p.label}\",$i,$ms") } }
                    },
                )
                println("PANEL_ROOT_CSV ${csv.absolutePath}")

                val timelineRoot = StudioCompositionProbe.TimelinePanelRoot
                // The scrub crosses every slide: the root shows the active slide, so it recomposes once per
                // slide change and when the scrub starts and ends, never once per frame.
                assertTrue(
                    (scrub.roots[timelineRoot] ?: 0) <= SLIDES + 2,
                    "a scrub recomposes the Timeline panel root only when the slide changes: ${scrub.roots}",
                )
                assertTrue((other.roots[timelineRoot] ?: 0) <= 2, "another element's edit does not recompose the Timeline panel root: ${other.roots}")
                assertTrue(
                    (other.roots[StudioCompositionProbe.ElementInspectorRoot] ?: 0) <= 2,
                    "another element's edit does not recompose the Design root: ${other.roots}",
                )
            }
        } finally {
            StudioCompositionProbe.listener = null
        }
    }

    private companion object {
        const val SLIDES = 8
    }
}
