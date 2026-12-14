package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ExperimentalComposeRuntimeApi
import androidx.compose.runtime.RecomposeScope
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.tooling.CompositionObserver
import androidx.compose.runtime.tooling.ObservableComposition
import androidx.compose.runtime.tooling.setObserver
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Real-window measurement of scrubbing the Timeline playhead across a slide with 200 nodes, each
 * with a build. The Studio window has the Timeline docked and expanded. The test seeks the
 * playhead once per frame across the slide's beats, forward and back, and counts the recompose
 * scopes the Story window enters ([CompositionObserver]) and the intervals between frames.
 *
 * The numbers go to standard output with the `SCRUB_NODES` prefix and the frame intervals to a
 * CSV file in the QA evidence directory (`SCRUB_NODES_CSV`). A last, slower pass names each scope
 * by the composable that entered it (`SCRUB_TOP`). An entered scope may still skip its body, so that
 * pass also reports the Studio composition probes (`SCRUB_PROBE`), which count bodies that ran, and
 * the Design inspector's build step after every frame (`SCRUB_BEATS`). It asserts that the scrub drew
 * frames and composed, and that one pass stays under a ceiling of recompose scopes
 * ([MAX_SCRUB_SCOPES]). Otherwise it is a measurement, run before and after a change to compare.
 */
@OptIn(ExperimentalComposeRuntimeApi::class)
class ScrubNodeRecompositionSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    /** Counts the recompose scopes and compositions of the window it is composed in. */
    private class ScopeCounter : CompositionObserver {
        val scopes = AtomicInteger()
        val compositions = AtomicInteger()

        /** When `true`, scopes are also counted by the composable that entered them (slow). */
        @Volatile
        var naming = false
        val byComposable = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()

        @Composable
        fun Attach() {
            val composition = currentComposer.composition
            DisposableEffect(composition) {
                val handle = composition.setObserver(this@ScopeCounter)
                onDispose { handle?.dispose() }
            }
        }

        override fun onBeginComposition(composition: ObservableComposition) {
            compositions.incrementAndGet()
        }

        override fun onScopeEnter(scope: RecomposeScope) {
            scopes.incrementAndGet()
            if (naming) byComposable.computeIfAbsent(composableName()) { AtomicInteger() }.incrementAndGet()
        }

        /** The composable function that entered the scope: the first frame outside the Compose runtime. */
        private fun composableName(): String {
            val frame = Thread.currentThread().stackTrace.firstOrNull { frame ->
                !frame.className.startsWith("androidx.compose.runtime.") &&
                    !frame.className.startsWith("java.") &&
                    !frame.className.contains("ScrubNodeRecompositionSpectreTest")
            }
            return frame?.let { "${it.className.substringAfterLast('.')}.${it.methodName}" } ?: "?"
        }

        override fun onReadInScope(scope: RecomposeScope, value: Any) = Unit

        override fun onScopeExit(scope: RecomposeScope) = Unit

        override fun onEndComposition(composition: ObservableComposition) = Unit

        override fun onScopeInvalidated(scope: RecomposeScope, value: Any?) = Unit

        override fun onScopeDisposed(scope: RecomposeScope) = Unit
    }

    private fun fixture(): DeckDocument {
        val perContainer = NODE_COUNT / CONTAINERS
        val containers = (0 until CONTAINERS).map { c ->
            NodeSpec(
                id = "c$c",
                frame = FrameSpec(x = 40.0 + (c % 5) * 370.0, y = 60.0 + (c / 5) * 500.0, w = 340.0, h = 460.0),
                stack = ContainerPayload(
                    clip = true,
                    children = (0 until perContainer).map { i ->
                        NodeSpec(
                            id = "c$c-n$i",
                            frame = FrameSpec(x = (i % 5) * 66.0, y = (i / 5) * 110.0, w = 60.0, h = 100.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#38BDF8")),
                            builds = listOf(Build.Enter(beat = 1 + (i % BEATS), effect = "fade", durationMs = 300)),
                        )
                    },
                ),
            )
        }
        return DeckDocument(
            id = "scrub-node-recomposition",
            title = "Scrub nodes",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("canvas" to "#111827", "ink" to "#F8FAFC"))),
            slides = listOf(
                SlideSpec(id = "s0", title = "Empty", background = Fill.Solid("#111827")),
                SlideSpec(
                    id = "s1",
                    title = "Many nodes",
                    background = Fill.Solid("#111827"),
                    beats = List(BEATS + 1) { BeatSpec() },
                    nodes = containers,
                ),
            ),
        )
    }

    @Test
    fun scrubbingASlideWithManyNodesReportsItsCost(): Unit = runSpectreTest(timeout = 300.seconds) {
        val counter = ScopeCounter()
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            windowSize = DpSize(1440.dp, 920.dp),
            timelineDocked = true,
            timelineExpanded = true,
            documentFactory = { fixture() to DeckSpecimenRegistry.Empty },
            storyWindowOverlay = { counter.Attach() },
            worker = "scrub-node-recomposition",
        )
        with(studio) {
            openTimeline()
            restOnBeat(sceneIndex = 1, frameIndex = 0)
            settle()
            waitForWindowVisualIdle()

            val (startMs, endMs) = onUi {
                val snapshot = controller.snapshot
                val first = checkNotNull(snapshot.beatHeader("s1", 0)).startMs
                first to snapshot.snapshot.totalDurationMs
            }
            // Forward across every beat of the slide, then back.
            val forward = (0 until STEPS).map { startMs + (endMs - startMs) * it / (STEPS - 1) }
            val positions = forward + forward.reversed()

            suspend fun pass(label: String, afterFrame: () -> Unit = {}): String {
                settle()
                val scopesBefore = counter.scopes.get()
                val compositionsBefore = counter.compositions.get()
                val intervals = onUi {
                    controller.isScrubbingRuler = true
                    val out = ArrayList<Double>(positions.size)
                    var last = withFrameNanos { it }
                    for (ms in positions) {
                        controller.seekToMs(ms, isTimelineScrub = true)
                        val now = withFrameNanos { it }
                        afterFrame()
                        out += (now - last) / 1_000_000.0
                        last = now
                    }
                    controller.isScrubbingRuler = false
                    out
                }
                settle()
                val scopes = counter.scopes.get() - scopesBefore
                val compositions = counter.compositions.get() - compositionsBefore
                val csv = File(evidenceDir.apply { mkdirs() }, "scrub-node-frames-$label.csv")
                csv.writeText(buildString {
                    appendLine("frame,intervalMs")
                    intervals.forEachIndexed { i, ms -> appendLine(String.format(Locale.ROOT, "%d,%.3f", i, ms)) }
                })
                println("SCRUB_NODES_CSV ${csv.absolutePath}")
                assertTrue(intervals.isNotEmpty() && compositions > 0, "the scrub drew frames and composed")
                assertTrue(
                    scopes <= MAX_SCRUB_SCOPES,
                    "the $label scrub entered $scopes recompose scopes, more than $MAX_SCRUB_SCOPES",
                )
                return String.format(
                    Locale.ROOT,
                    "%s nodes=%d steps=%d scopesEntered=%d scopesPerStep=%.1f compositions=%d " +
                        "frameP50=%.1fms frameP95=%.1fms frameMax=%.1fms over25ms=%d",
                    label,
                    NODE_COUNT,
                    positions.size,
                    scopes,
                    scopes.toDouble() / positions.size,
                    compositions,
                    intervals.pct(0.50),
                    intervals.pct(0.95),
                    intervals.max(),
                    intervals.count { it > 25.0 },
                )
            }

            // The first pass loads every beat once; the next ones are measured.
            val results = listOf(pass("warm-up"), pass("measured-1"), pass("measured-2"))
            results.forEach { println("SCRUB_NODES $it") }

            // One more pass names every scope by its composable. Naming walks the stack for every
            // scope, so its frame times are not comparable and it is reported apart.
            // It also counts the bodies the Studio's composition probes report, which run only when a
            // scope does not skip, and the Design inspector's build step after every frame.
            counter.byComposable.clear()
            val probes = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
            StudioCompositionProbe.listener = { probes.computeIfAbsent(it) { AtomicInteger() }.incrementAndGet() }
            val beats = ArrayList<Int>()
            counter.naming = true
            try {
                println("SCRUB_NODES ${pass("by-composable") { beats += elementController.activeBeat }}")
            } finally {
                counter.naming = false
                StudioCompositionProbe.listener = null
            }
            val beatChanges = beats.zipWithNext().count { (a, b) -> a != b }
            println("SCRUB_BEATS inspectorBuildStepChanges=$beatChanges sequence=${beats.distinctConsecutive()}")
            probes.entries.sortedBy { it.key }.forEach { (name, count) -> println("SCRUB_PROBE ${count.get()} $name") }
            counter.byComposable.entries
                .sortedByDescending { it.value.get() }
                .take(TOP_SCOPES)
                .forEach { (name, count) -> println("SCRUB_TOP ${count.get()} $name") }
        }
    }

    /**
     * Plays the same slide for one second from its first build and counts the scopes the Story
     * window enters and the intervals between frames (`PLAY_NODES`).
     */
    @Test
    fun playingASlideWithManyNodesForOneSecondReportsItsCost(): Unit = runSpectreTest(timeout = 300.seconds) {
        val counter = ScopeCounter()
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            windowSize = DpSize(1440.dp, 920.dp),
            timelineDocked = true,
            timelineExpanded = true,
            documentFactory = { fixture() to DeckSpecimenRegistry.Empty },
            storyWindowOverlay = { counter.Attach() },
            worker = "play-node-recomposition",
        )
        with(studio) {
            openTimeline()
            restOnBeat(sceneIndex = 1, frameIndex = 0)
            settle()
            waitForWindowVisualIdle()
            val startMs = onUi { checkNotNull(controller.snapshot.beatHeader("s1", 0)).startMs }

            suspend fun pass(label: String): String {
                onUi { controller.seekToMs(startMs) }
                settle()
                val scopesBefore = counter.scopes.get()
                val compositionsBefore = counter.compositions.get()
                val intervals = onUi {
                    controller.togglePlayback()
                    val out = ArrayList<Double>()
                    val first = withFrameNanos { it }
                    var last = first
                    while (last - first < PLAY_NANOS) {
                        val now = withFrameNanos { it }
                        out += (now - last) / 1_000_000.0
                        last = now
                    }
                    controller.togglePlayback()
                    out
                }
                val scopes = counter.scopes.get() - scopesBefore
                val compositions = counter.compositions.get() - compositionsBefore
                settle()
                assertTrue(intervals.isNotEmpty(), "playback drew frames")
                return String.format(
                    Locale.ROOT,
                    "%s nodes=%d frames=%d scopesEntered=%d scopesPerFrame=%.1f compositions=%d " +
                        "frameP50=%.1fms frameP95=%.1fms frameMax=%.1fms over25ms=%d",
                    label,
                    NODE_COUNT,
                    intervals.size,
                    scopes,
                    scopes.toDouble() / intervals.size,
                    compositions,
                    intervals.pct(0.50),
                    intervals.pct(0.95),
                    intervals.max(),
                    intervals.count { it > 25.0 },
                )
            }

            listOf(pass("warm-up"), pass("measured-1"), pass("measured-2")).forEach { println("PLAY_NODES $it") }
        }
    }

    private fun List<Int>.distinctConsecutive(): List<Int> =
        filterIndexed { i, v -> i == 0 || this[i - 1] != v }

    private fun List<Double>.pct(p: Double): Double {
        val sorted = sorted()
        return sorted[(ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)]
    }

    private companion object {
        const val NODE_COUNT = 200
        const val CONTAINERS = 10
        const val BEATS = 4
        const val STEPS = 120
        const val TOP_SCOPES = 40
        const val PLAY_NANOS = 1_000_000_000L

        /**
         * Recompose scopes one scrub pass may enter. A pass entered about 24,400 while the stage
         * chrome recomposed one box per node on every segment, and about 21,200 after. It entered
         * about 18,050 while the Layers tree and its rows in view recomposed on every build step
         * change, and about 17,300 after.
         */
        const val MAX_SCRUB_SCOPES = 17_700
    }
}
