package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.lang.management.ManagementFactory
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Frame rate of table delivery in a real window (#166). A 12-row by 8-column table with a header row
 * fills a 1600x900 dp Story window in Present mode. The test plays each build with the presenter's
 * own navigation call ([dev.bnorm.storyboard.easel.Animatic.advance]) and a frame probe in the same
 * window logs the time of every frame the window draws.
 *
 * The scenes cover delivery by row, column and cell, each with a stagger, with a reversed stagger and
 * with `perBeat` (stepping forward, then back). They also cover a staggered exit by cell, the
 * table at rest while a dissolve and a push transition play, and, as controls, the same two
 * transitions between empty slides.
 *
 * Each scene plays once to warm up, then [REPEATS] measured times. The test prints one
 * `TABLE_FPS` line per scene and a Markdown table (`TABLE_FPS_TABLE`), and writes the frame
 * intervals as CSV to the QA evidence directory. For each scene it reports the p50, p95 and p99 frame
 * interval, and the dropped frames: the 60 fps frames that an interval skipped, so a 33 ms interval
 * drops one frame. It also prints the 1-minute load average before and after the run, and for
 * each scene the highest one seen when a measured pass started: other work on the machine changes
 * these numbers a lot, so a scene measured under load says little about the table.
 *
 * Frame times depend on the machine and on its load, so the budget (p95 within 16.7 ms) fails the
 * test only with `-Pciacola.enforceFrameBudgets=true`. The run is opt-in: `:deck:spectreTest` is not
 * part of `check`. See docs/TABLES.md, "Frame rate".
 *
 * ```
 * ./gradlew :deck:spectreTest --tests '*TableDeliveryFrameRateSpectreTest*'
 * ```
 */
class TableDeliveryFrameRateSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    /** Frames the Story window drew while [recording]. */
    private class FrameProbe {
        @Volatile var recording = false
        val frames = ConcurrentLinkedQueue<Long>()

        @Composable
        fun Content() {
            LaunchedEffect(Unit) {
                while (true) {
                    withFrameNanos { now -> if (recording) frames += now }
                }
            }
        }

        fun take(): List<Long> = frames.toList().also { frames.clear() }
    }

    /** One measured scene: which slide it starts on, and how it steps. */
    private data class Scene(val name: String, val slide: Int, val steps: Int = 1, val direction: AdvanceDirection = AdvanceDirection.Forward)

    private fun table(seed: Int) = TablePayload(
        rows = List(ROWS) { r ->
            List(COLUMNS) { c -> if (r == 0) "Metric $c" else "${(r * 37 + c * 11 + seed) % 997}.${(r + c + seed) % 10} ms" }
        },
        headerRows = 1,
        headerColumns = 1,
        columnWidths = listOf(2.0) + List(COLUMNS - 1) { 1.0 },
        banded = true,
        textSize = 30.0,
    )

    private fun tableNode(id: String, seed: Int, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 80.0, y = 90.0, w = 1760.0, h = 900.0),
        table = table(seed),
        builds = builds,
    )

    private fun enter(by: DeliveryBy, stagger: Stagger? = null, perBeat: Boolean = false, durationMs: Int = PIECE_MS) =
        Build.Enter(beat = 1, effect = "fadeMove", by = by, stagger = stagger, perBeat = perBeat, durationMs = durationMs)

    private fun slide(id: String, beats: Int, node: NodeSpec?, transition: TransitionSpec? = null) = SlideSpec(
        id = id,
        title = id,
        beats = List(beats) { BeatSpec() },
        nodes = listOfNotNull(node),
        transition = transition ?: TransitionSpec(type = TransitionType.None),
    )

    private val cells = ROWS * COLUMNS

    private fun fixture(): DeckDocument = DeckDocument(
        id = "table-delivery-frame-rate",
        title = "Table delivery frame rate",
        slides = listOf(
            slide("row-stagger", 2, tableNode("t0", 0, listOf(enter(DeliveryBy.Row, Stagger(ms = 80))))),
            slide("row-reverse", 2, tableNode("t1", 1, listOf(enter(DeliveryBy.Row, Stagger(ms = 80, reverse = true))))),
            slide("row-perbeat", ROWS + 1, tableNode("t2", 2, listOf(enter(DeliveryBy.Row, perBeat = true)))),
            slide("column-stagger", 2, tableNode("t3", 3, listOf(enter(DeliveryBy.Column, Stagger(ms = 80))))),
            slide("column-reverse", 2, tableNode("t4", 4, listOf(enter(DeliveryBy.Column, Stagger(ms = 80, reverse = true))))),
            slide("column-perbeat", COLUMNS + 1, tableNode("t5", 5, listOf(enter(DeliveryBy.Column, perBeat = true)))),
            slide("cell-stagger", 2, tableNode("t6", 6, listOf(enter(DeliveryBy.Cell, Stagger(totalMs = 1200), durationMs = CELL_MS)))),
            slide(
                "cell-reverse",
                2,
                tableNode("t7", 7, listOf(enter(DeliveryBy.Cell, Stagger(totalMs = 1200, reverse = true), durationMs = CELL_MS))),
            ),
            slide("cell-perbeat", cells + 1, tableNode("t8", 8, listOf(enter(DeliveryBy.Cell, perBeat = true, durationMs = CELL_MS)))),
            slide(
                "cell-exit",
                2,
                tableNode(
                    "t9",
                    9,
                    listOf(Build.Exit(beat = 1, effect = "fadeMove", by = DeliveryBy.Cell, stagger = Stagger(totalMs = 1200), durationMs = CELL_MS)),
                ),
            ),
            // A slide's transition plays when the deck leaves it.
            slide("rest-dissolve", 1, tableNode("t10", 10), TransitionSpec(type = TransitionType.Dissolve, durationMs = TRANSITION_MS)),
            slide("rest-push", 1, tableNode("t11", 11), TransitionSpec(type = TransitionType.Push, durationMs = TRANSITION_MS)),
            slide("rest-end", 1, tableNode("t12", 12)),
            // Controls: the same transitions between empty slides. A control that misses the budget
            // too shows that the machine, not the table, is slow at that moment.
            slide("control-dissolve", 1, null, TransitionSpec(type = TransitionType.Dissolve, durationMs = TRANSITION_MS)),
            slide("control-push", 1, null, TransitionSpec(type = TransitionType.Push, durationMs = TRANSITION_MS)),
            slide("control-end", 1, null),
        ),
    )

    private val scenes = listOf(
        Scene("row, stagger", slide = 0),
        Scene("row, stagger reversed", slide = 1),
        Scene("row, perBeat forward", slide = 2, steps = PER_BEAT_STEPS),
        Scene("row, perBeat back", slide = 2, steps = PER_BEAT_STEPS, direction = AdvanceDirection.Backward),
        Scene("column, stagger", slide = 3),
        Scene("column, stagger reversed", slide = 4),
        Scene("column, perBeat forward", slide = 5, steps = COLUMNS),
        Scene("column, perBeat back", slide = 5, steps = COLUMNS, direction = AdvanceDirection.Backward),
        Scene("cell, stagger", slide = 6),
        Scene("cell, stagger reversed", slide = 7),
        Scene("cell, perBeat forward", slide = 8, steps = PER_BEAT_STEPS),
        Scene("cell, perBeat back", slide = 8, steps = PER_BEAT_STEPS, direction = AdvanceDirection.Backward),
        Scene("cell exit, stagger", slide = 9),
        Scene("at rest, dissolve transition", slide = 10),
        Scene("at rest, push transition", slide = 11),
        Scene("control: dissolve, no table", slide = 13),
        Scene("control: push, no table", slide = 14),
    )

    @Test
    fun tableDeliveryFrameRate(): Unit = runSpectreTest(timeout = 600.seconds) {
        val probe = FrameProbe()
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            windowSize = DpSize(1600.dp, 900.dp),
            timelineDocked = false,
            initialMode = StudioMode.Present,
            worker = "table-delivery-frame-rate",
            storyWindowOverlay = { probe.Content() },
            documentFactory = { fixture() to DeckSpecimenRegistry.Empty },
        )
        val loadBefore = loadAverage()
        val intervals = scenes.associate { it.name to mutableListOf<Double>() }
        // The highest 1-minute load average seen when a measured pass of each scene started.
        val peakLoad = scenes.associate { it.name to DoubleArray(1) }
        with(studio) {
            settle()
            for (pass in 0..REPEATS) {
                for (scene in scenes) {
                    val load = loadAverage()
                    val frames = play(scene, probe)
                    if (pass > 0) {
                        intervals.getValue(scene.name) += frames.zipWithNext { a, b -> (b - a) / 1e6 }
                        peakLoad.getValue(scene.name).let { it[0] = maxOf(it[0], load) }
                    }
                }
            }
        }
        val loadAfter = loadAverage()

        val reports = scenes.map { it.name to FrameReport(intervals.getValue(it.name)) }
        val csv = File(studio.evidenceDir.apply { mkdirs() }, "table-delivery-frame-intervals.csv")
        csv.writeText(
            buildString {
                appendLine("scene,intervalMs")
                for ((name, report) in reports) report.intervalsMs.forEach { appendLine(String.format(Locale.ROOT, "\"%s\",%.3f", name, it)) }
            },
        )
        val header = String.format(
            Locale.ROOT,
            "java=%s %s, os=%s %s %s, cpus=%d, load1 before=%.1f after=%.1f, window=1600x900 dp, %d measured passes",
            System.getProperty("java.vendor"),
            System.getProperty("java.version"),
            System.getProperty("os.name"),
            System.getProperty("os.version"),
            System.getProperty("os.arch"),
            Runtime.getRuntime().availableProcessors(),
            loadBefore,
            loadAfter,
            REPEATS,
        )
        println("TABLE_FPS_ENV $header csv=${csv.absolutePath}")
        reports.forEach { (name, report) ->
            println("TABLE_FPS $name ${report.summary()} load1=%.1f".format(Locale.ROOT, peakLoad.getValue(name)[0]))
        }
        println(
            buildString {
                appendLine("TABLE_FPS_TABLE")
                appendLine("| Scene | Frames | p50 (ms) | p95 (ms) | p99 (ms) | Max (ms) | Dropped frames | Load (1 min) | Meets 60 fps |")
                appendLine("|---|---|---|---|---|---|---|---|---|")
                for ((name, r) in reports) {
                    appendLine(
                        String.format(
                            Locale.ROOT,
                            "| %s | %d | %.1f | %.1f | %.1f | %.1f | %d | %.1f | %s |",
                            name,
                            r.intervalsMs.size,
                            r.percentile(0.50),
                            r.percentile(0.95),
                            r.percentile(0.99),
                            r.max,
                            r.droppedFrames,
                            peakLoad.getValue(name)[0],
                            if (r.meetsBudget) "yes" else "no",
                        ),
                    )
                }
            },
        )

        // The deterministic part: every scene drew frames while it played.
        reports.forEach { (name, r) -> assertTrue(r.intervalsMs.size >= REPEATS, "scene '$name' drew frames while it played") }
        val over = reports.filterNot { it.second.meetsBudget }
        if (over.isNotEmpty() && System.getProperty(ENFORCE_PROPERTY)?.toBooleanStrictOrNull() == true) {
            fail("Over the 60 fps budget (p95 > $BUDGET_MS ms): " + over.joinToString { "${it.first} p95=%.1f ms".format(Locale.ROOT, it.second.percentile(0.95)) })
        }
    }

    /**
     * Rests on the scene's first beat (or, for a backward scene, its last measured beat), then plays
     * its steps with the presenter's navigation call, recording every frame the window draws.
     */
    private suspend fun QaStudio.play(scene: Scene, probe: FrameProbe): List<Long> {
        val startBeat = if (scene.direction == AdvanceDirection.Forward) 0 else scene.steps
        restOnBeat(sceneIndex = scene.slide, frameIndex = startBeat)
        delay(200)
        probe.take()
        probe.recording = true
        repeat(scene.steps) { onUi { animatic.advance(scene.direction) } }
        // A backward step rests at once; keep recording a little so its frame is drawn and counted.
        if (scene.direction == AdvanceDirection.Backward) delay(100)
        probe.recording = false
        val expected = when {
            scene.direction == AdvanceDirection.Backward -> Storyboard.Index(scene.slide, 0)
            scene.slide >= REST_SLIDE -> Storyboard.Index(scene.slide + 1, 0)
            else -> Storyboard.Index(scene.slide, scene.steps)
        }
        assertEquals(expected, onUi { animatic.currentIndex }, "scene '${scene.name}' ends where it should")
        return probe.take()
    }

    private fun loadAverage(): Double = ManagementFactory.getOperatingSystemMXBean().systemLoadAverage

    /** Frame intervals of one scene, over every measured pass. */
    private class FrameReport(val intervalsMs: List<Double>) {
        val max: Double = intervalsMs.maxOrNull() ?: 0.0

        /** The 60 fps frames the intervals skipped: an interval of about two frames drops one. */
        val droppedFrames: Int = intervalsMs.sumOf { (it / BUDGET_MS).roundToInt().minus(1).coerceAtLeast(0) }

        val meetsBudget: Boolean get() = percentile(0.95) <= BUDGET_MS

        fun percentile(p: Double): Double {
            if (intervalsMs.isEmpty()) return 0.0
            val sorted = intervalsMs.sorted()
            return sorted[(ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.lastIndex)]
        }

        fun summary(): String = String.format(
            Locale.ROOT,
            "frames=%d p50=%.1fms p95=%.1fms p99=%.1fms max=%.1fms dropped=%d over16.7ms=%d",
            intervalsMs.size,
            percentile(0.50),
            percentile(0.95),
            percentile(0.99),
            max,
            droppedFrames,
            intervalsMs.count { it > BUDGET_MS },
        )
    }

    private companion object {
        const val ROWS = 12
        const val COLUMNS = 8
        const val PIECE_MS = 500
        const val CELL_MS = 400
        const val TRANSITION_MS = 1000

        /** perBeat scenes step through this many pieces (all of a row build's twelve). */
        const val PER_BEAT_STEPS = 12

        /** The first slide whose scene is a slide transition. */
        const val REST_SLIDE = 10

        /** Measured passes after the warm-up pass. */
        const val REPEATS = 3

        /** One frame at 60 fps. */
        const val BUDGET_MS = 16.667

        const val ENFORCE_PROPERTY = "ciacola.enforceFrameBudgets"
    }
}
