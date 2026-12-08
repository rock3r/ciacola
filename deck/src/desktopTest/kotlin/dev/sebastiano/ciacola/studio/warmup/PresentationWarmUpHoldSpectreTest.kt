package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.event.KeyEvent
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Real-window checks of what holds the presentation warm-up while the user works in Studio, and a
 * frame-time measurement of a stage drag and a field-label scrub with and without the warm-up.
 */
class PresentationWarmUpHoldSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private val probe = FrameProbe()

    private fun launch(worker: String): QaStudio = qa.launchStudio(
        deckId = DeckCatalog.FOUNDATION_ID,
        timelineDocked = true,
        worker = worker,
        presentationWarmUp = true,
        storyWindowOverlay = { FrameProbeEffect(probe) },
    )

    private fun QaStudio.completedUnits(): Int = warmUpController.progress?.completedUnits ?: 0

    /**
     * Queues the deck's plan many times over, so the warm-up keeps running through a whole step of
     * the test. It first waits for any re-plan after an edit, which would replace this plan.
     */
    private suspend fun QaStudio.startLongWarmUp(copies: Int = 30) {
        automator.waitUntil(description = "no re-plan is pending", timeout = 10.seconds) {
            !warmUpController.awaitingPlan
        }
        onUi {
            val plan = PresentationWarmUpPlanner.plan(animatic.stateDescriptors)
            warmUpController.reset()
            warmUpController.schedule((0 until copies).flatMap { copy -> plan.map { it.copy(key = copy to it.key) } })
        }
        automator.waitUntil(description = "the long plan runs", timeout = 15.seconds) { completedUnits() >= 2 }
    }

    /** Runs [block] and checks that the warm-up drew at least [atLeast] more units meanwhile. */
    private suspend fun QaStudio.assertAdvancesDuring(what: String, atLeast: Int = 2, block: suspend () -> Unit) {
        val before = completedUnits()
        block()
        automator.waitUntil(description = "the warm-up advances during $what", timeout = 5.seconds) {
            completedUnits() >= before + atLeast
        }
        assertFalse(warmUpController.heldByPolicy, "nothing holds the warm-up during $what")
    }

    private suspend fun QaStudio.assertHeld(what: String) {
        automator.waitUntil(description = "$what holds the warm-up", timeout = 5.seconds) {
            warmUpController.heldByPolicy && !warmUpController.canRun
        }
        // A unit that was mid-way when the hold began may still finish; after that, nothing moves.
        delay(400)
        val heldAt = completedUnits()
        delay(800)
        assertTrue(completedUnits() == heldAt, "no unit is drawn while $what holds the warm-up")
        assertTrue(warmUpStatusText(warmUpController).contains("Waiting while you edit"))
    }

    private suspend fun QaStudio.selectEyebrow(): Point {
        automator.click(checkNotNull(automator.findOneByTestTag("ciacola-studio-tab-design")))
        settle()
        val eyebrow = stageText("FOUNDATION / PROVISIONAL", exact = true)
        automator.click(eyebrow)
        settle()
        assertTrue(elementController.selectedNodeIds.isNotEmpty(), "a click on the stage selects the element")
        return eyebrow.centerOnScreen
    }

    private suspend fun QaStudio.hover(over: List<Point>, steps: Int = 12) {
        for (target in over) {
            for (i in 0..steps) {
                input.mouseMove(target.x + (i % 4) * 6, target.y + (i % 3) * 5)
                delay(16)
            }
        }
    }

    @Test
    fun withNoHoldTheWarmUpGoesOnThroughMouseClicksSelectionAndKeys(): Unit = runSpectreTest(timeout = 240.seconds) {
        val studio = launch("warmup-no-hold")
        with(studio) {
            assertTrue(warmUpController.holdPolicy == WarmUpHoldPolicy.None, "Studio holds for nothing by default")
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            startLongWarmUp()
            val stage = checkNotNull(automator.findOneByTestTag("ciacola-preview-viewport")).centerOnScreen
            val inspector = checkNotNull(automator.findOneByTestTag("ciacola-studio-tab-design")).centerOnScreen
            val inspectorBody = Point(inspector.x, inspector.y + 160)

            val clip = record("warmup-no-hold") {
                assertAdvancesDuring("mouse moves over the stage and the inspector") {
                    hover(listOf(stage, inspectorBody, stage, inspectorBody))
                }
                assertAdvancesDuring("a click and a selection") { selectEyebrow() }
                assertTrue(elementController.selectedNodeIds.isNotEmpty())
                assertAdvancesDuring("key presses") {
                    repeat(6) {
                        input.tap(KeyEvent.VK_SHIFT)
                        input.tap(KeyEvent.VK_ALT)
                        delay(60)
                    }
                }
                assertAdvancesDuring("the wheel over the inspector") {
                    input.mouseMove(inspectorBody.x, inspectorBody.y)
                    repeat(4) { input.mouseWheel(1); delay(40) }
                    repeat(4) { input.mouseWheel(-1); delay(40) }
                }
            }
            println("PresentationWarmUpHoldSpectreTest clip: ${clip.mp4.absolutePath}")
        }
    }

    @Test
    fun theEditSelectionPolicyHoldsWhileAnElementIsSelectedInEdit(): Unit = runSpectreTest(timeout = 240.seconds) {
        val studio = launch("warmup-hold-selection")
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi { warmUpController.holdPolicy = WarmUpHoldPolicy.EditSelection }
            startLongWarmUp()
            val stage = checkNotNull(automator.findOneByTestTag("ciacola-preview-viewport")).centerOnScreen

            val clip = record("warmup-hold-selection") {
                assertAdvancesDuring("mouse moves with nothing selected") { hover(listOf(stage, stage)) }
                selectEyebrow()
                assertHeld("a selection in Edit")
                input.tap(KeyEvent.VK_ESCAPE)
                automator.waitUntil(description = "Esc clears the selection", timeout = 5.seconds) {
                    elementController.selectedNodeIds.isEmpty()
                }
                assertAdvancesDuring("the cleared selection") {}
            }
            println("PresentationWarmUpHoldSpectreTest clip: ${clip.mp4.absolutePath}")
        }
    }

    @Test
    fun theActiveGesturePolicyHoldsOnlyWhileADragIsOpen(): Unit = runSpectreTest(timeout = 240.seconds) {
        val studio = launch("warmup-hold-gesture")
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi { warmUpController.holdPolicy = WarmUpHoldPolicy.ActiveGesture }
            startLongWarmUp()
            val from = selectEyebrow()
            assertAdvancesDuring("a selection with no gesture") {}

            input.mouseMove(from.x, from.y)
            delay(30)
            input.mousePress()
            for (i in 1..10) {
                input.mouseMove(from.x + i * 4, from.y + i * 2)
                delay(16)
            }
            assertHeld("an open drag")
            input.mouseRelease()
            automator.waitUntil(description = "the drag ends", timeout = 5.seconds) { !studioWorkspace.hasAnyActiveGesture }
            assertTrue(store.canUndo, "the drag moved the element")
            startLongWarmUp()
            assertAdvancesDuring("the time after the drag") {}
        }
    }

    /**
     * Measures frame intervals in the Studio window while the user drags an element on the stage and
     * scrubs the X field by its label. It compares three cases: the warm-up paused, the warm-up with
     * no hold, and the warm-up with [WarmUpHoldPolicy.ActiveGesture]. It prints a table and writes it
     * to the evidence directory; it checks nothing about the numbers.
     */
    @Test
    fun measureFrameTimesWhileDraggingAndScrubbing(): Unit = runSpectreTest(timeout = 420.seconds) {
        val studio = launch("warmup-frame-times")
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            val refreshHz = onUi {
                window.graphicsConfiguration.device.displayMode.refreshRate.takeIf { it > 0 } ?: 60
            }
            val budgetNanos = 1_000_000_000L / refreshHz
            val from = selectEyebrow()
            val xLabel = automator.waitForNode(tag = "ciacola-scrub-label-ciacola-doc-frame-x", timeout = 5.seconds)
            val scrubFrom = xLabel.centerOnScreen

            val rows = ArrayList<String>()
            val cases = listOf("warm-up paused", "warm-up, no hold", "warm-up, ActiveGesture hold")
            repeat(ROUNDS) { round ->
                for (case in cases) {
                    for (gesture in listOf("stage drag", "label scrub")) {
                        startLongWarmUp()
                        onUi {
                            warmUpController.holdPolicy =
                                if (case.endsWith("ActiveGesture hold")) WarmUpHoldPolicy.ActiveGesture else WarmUpHoldPolicy.None
                            if ((case == "warm-up paused") != warmUpController.userPaused) warmUpController.togglePause()
                        }
                        settle()
                        val unitsBefore = completedUnits()
                        val start = if (gesture == "stage drag") from else scrubFrom
                        val intervals = measureGesture(start)
                        val units = completedUnits() - unitsBefore
                        automator.waitUntil(description = "the gesture ends", timeout = 5.seconds) {
                            !studioWorkspace.hasAnyActiveGesture
                        }
                        onUi {
                            if (warmUpController.userPaused) warmUpController.togglePause()
                            studioWorkspace.undo()
                        }
                        settle()
                        rows += FrameStats.of(intervals, budgetNanos).row("${round + 1}", case, gesture, units)
                    }
                }
            }
            val table = buildString {
                appendLine("Display refresh: $refreshHz Hz (frame budget ${"%.2f".format(budgetNanos / 1e6)} ms)")
                appendLine(FrameStats.HEADER)
                rows.forEach(::appendLine)
            }
            println(table)
            File(evidenceDir, "warmup-frame-times.txt").apply { parentFile.mkdirs() }.writeText(table)
            println("PresentationWarmUpHoldSpectreTest frame times: ${File(evidenceDir, "warmup-frame-times.txt")}")

            // A short clip of a drag with the warm-up running and no hold, for the record.
            startLongWarmUp()
            onUi { warmUpController.holdPolicy = WarmUpHoldPolicy.None }
            val clip = record("warmup-drag-no-hold") { measureGesture(from) }
            println("PresentationWarmUpHoldSpectreTest clip: ${clip.mp4.absolutePath}")
        }
    }

    /** Drags from [start] right and back twice, and returns the frame intervals while the button was down. */
    private suspend fun QaStudio.measureGesture(start: Point): List<Long> {
        input.mouseMove(start.x, start.y)
        delay(40)
        input.mousePress()
        delay(30)
        onUi {
            probe.intervals.clear()
            probe.recording = true
        }
        repeat(2) {
            for (i in 1..GESTURE_STEPS) {
                input.mouseMove(start.x + i * 3, start.y + i)
                delay(GESTURE_STEP_MS)
            }
            for (i in GESTURE_STEPS downTo 0) {
                input.mouseMove(start.x + i * 3, start.y + i)
                delay(GESTURE_STEP_MS)
            }
        }
        val intervals = onUi {
            probe.recording = false
            probe.intervals.toList()
        }
        input.mouseRelease()
        delay(60)
        return intervals
    }

    private companion object {
        const val ROUNDS = 2
        const val GESTURE_STEPS = 60
        const val GESTURE_STEP_MS = 8L
    }
}

/** Collects the time between frames of the window it is composed in, while [recording] is set. */
private class FrameProbe {
    var recording by mutableStateOf(false)
    val intervals = ArrayList<Long>()
}

@Composable
private fun FrameProbeEffect(probe: FrameProbe) {
    val recording = probe.recording
    LaunchedEffect(recording) {
        if (!recording) return@LaunchedEffect
        var previous = -1L
        while (true) {
            withFrameNanos {
                val now = System.nanoTime()
                if (previous >= 0) probe.intervals += now - previous
                previous = now
            }
        }
    }
}

private class FrameStats(
    val frames: Int,
    val p50: Double,
    val p95: Double,
    val p99: Double,
    val max: Double,
    val dropped: Int,
) {
    fun row(round: String, case: String, gesture: String, units: Int): String =
        "| $round | $case | $gesture | $frames | ${ms(p50)} | ${ms(p95)} | ${ms(p99)} | ${ms(max)} | $dropped | $units |"

    companion object {
        const val HEADER = "| Round | Case | Gesture | Frames | p50 ms | p95 ms | p99 ms | Max ms | Missed vsyncs | Units drawn |\n" +
            "|---|---|---|---|---|---|---|---|---|---|"

        private fun ms(nanos: Double) = "%.1f".format(nanos / 1e6)

        fun of(intervals: List<Long>, budgetNanos: Long): FrameStats {
            val sorted = intervals.sorted()
            fun pct(p: Double): Double =
                if (sorted.isEmpty()) 0.0 else sorted[((sorted.size - 1) * p).toInt()].toDouble()
            // An interval of 1.5 budgets or more missed at least one vsync; count every one it missed.
            val dropped = intervals.sumOf { interval ->
                val budgets = interval.toDouble() / budgetNanos
                if (budgets >= 1.5) (Math.round(budgets) - 1).toInt() else 0
            }
            return FrameStats(
                frames = intervals.size,
                p50 = pct(0.50),
                p95 = pct(0.95),
                p99 = pct(0.99),
                max = sorted.lastOrNull()?.toDouble() ?: 0.0,
                dropped = dropped,
            )
        }
    }
}
