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
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.event.KeyEvent
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import org.jetbrains.skiko.hostOs
import org.junit.Rule

/**
 * Real-window measurement of the automatic Issues check after an edit, in a Studio window with the
 * Issues dock open and a 24-slide deck of 12 text lines each.
 *
 * Three phases: a real pointer drag of a line off the stage, typing into the inspector's text field,
 * and one discrete edit per frame. During each phase a UI coroutine asks for every frame and records
 * the intervals between them, so a frame that the check holds up shows as a long interval. Each phase
 * then measures how long after the edit ends the Issues list shows the result. Prints
 * `LINT_AFTER_EDIT` lines and writes the intervals to a CSV file in the QA evidence directory.
 */
class LintAfterEditSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private class Phase(
        val label: String,
        val during: List<Double>,
        val after: List<Double>,
        val checks: Int,
        val latencyMs: Double,
    ) {
        private fun List<Double>.pct(p: Int): Double =
            if (isEmpty()) 0.0 else sorted().let { it[(it.size * p / 100).coerceAtMost(it.lastIndex)] }

        override fun toString(): String =
            "$label: during ${during.size} frames p50 %.1f p95 %.1f max %.1f ms; after the edit ends %d frames p95 %.1f max %.1f ms; checks published %d; edit end to Issues updated %.0f ms"
                .format(
                    during.pct(50), during.pct(95), during.maxOrNull() ?: 0.0,
                    after.size, after.pct(95), after.maxOrNull() ?: 0.0, checks, latencyMs,
                )
    }

    private fun fixture(): DeckDocument = DeckDocument(
        id = "lint-after-edit",
        title = "Lint after edit",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = (0 until SLIDES).map { s ->
            SlideSpec(
                id = "s$s",
                title = "Slide $s",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = (0 until NODES).map { n ->
                    NodeSpec(
                        id = "s$s-n$n",
                        frame = FrameSpec(x = 120.0, y = 40.0 + n * 80.0, w = 1400.0, h = 70.0),
                        // Every third line is dark on dark, so the Issues list has rows to show.
                        text = TextPayload(RichTextValue.Plain("Slide $s, line $n"), color = if (n % 3 == 0) "#121212" else null),
                        builds = listOf(Build.Enter(beat = 1 + n % 2, effect = "fade", durationMs = 400)),
                    )
                },
            )
        },
    )

    @Test
    fun theIssuesCheckStaysOffTheFramePathAndLandsSoonAfterTheEdit(): Unit = runSpectreTest(timeout = 300.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            windowSize = DpSize(1440.dp, 920.dp),
            timelineDocked = true,
            timelineExpanded = true,
            documentFactory = { fixture() to DeckSpecimenRegistry.Empty },
            worker = "lint-after-edit",
        )
        with(studio) {
            openTimeline()
            onUi { studioWorkspace.issuesDockOpen = true }
            settle()
            // The last build, where every line is on the stage.
            restOnBeat(sceneIndex = 0, frameIndex = 2)
            onUi { elementController.selectNode("s0-n1") }
            settle()
            waitForWindowVisualIdle()
            awaitIssues({ "the first check lands" }, timeoutMs = 10_000) { lintController.issues.isNotEmpty() }

            /**
             * Records frame intervals while [drive] runs and for [AFTER_MS] after it returns. [drive]
             * returns the moment the edit ended; the phase then waits until [updated] holds.
             */
            suspend fun phase(label: String, updated: () -> Boolean, drive: suspend () -> Long): Phase = coroutineScope {
                settle()
                val stop = AtomicBoolean(false)
                val endMark = AtomicBoolean(false)
                val sampler = async {
                    onUi {
                        val during = ArrayList<Double>()
                        val after = ArrayList<Double>()
                        var checks = 0
                        var stats = lintController.lastStats
                        var last = withFrameNanos { it }
                        while (!stop.get()) {
                            val now = withFrameNanos { it }
                            (if (endMark.get()) after else during) += (now - last) / 1_000_000.0
                            last = now
                            if (lintController.lastStats !== stats) {
                                checks++
                                stats = lintController.lastStats
                            }
                        }
                        Triple(during, after, checks)
                    }
                }
                delay(100)
                val endedAt = drive()
                endMark.set(true)
                val latencyMs = awaitIssues(
                    what = {
                        val node = store.document.slides[0].nodes.first { it.id == "s0-n1" }
                        "$label: the Issues list updates (s0-n1 frame ${node.frame}, opacity ${node.opacity}, " +
                            "issues on s0-n1 ${lintController.allIssues.filter { it.nodeId == "s0-n1" }.map { it.code }}, " +
                            "revision ${store.revision}, open gesture ${store.hasOpenTransaction})"
                    },
                    since = endedAt,
                    condition = updated,
                )
                val remaining = AFTER_MS - (System.nanoTime() - endedAt) / 1_000_000
                if (remaining > 0) delay(remaining)
                stop.set(true)
                val (during, after, checks) = sampler.await()
                Phase(label, during, after, checks, latencyMs)
            }

            // 1. A real pointer drag that moves a line off the stage's right edge.
            val hand = inputFor(window)
            val stage = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-direct-edit", timeout = 10.seconds).boundsOnScreen)
            val unitsPerPoint = 1920.0 / stage.width
            fun at(x: Double, y: Double) = Point(stage.x + (x / unitsPerPoint).roundToInt(), stage.y + (y / unitsPerPoint).roundToInt())
            fun outOfBounds(nodeId: String) = lintController.allIssues.any { it.nodeId == nodeId && it.code == "STAGE_OUT_OF_BOUNDS" }
            val drag = phase("drag a line off the stage", updated = { outOfBounds("s0-n1") }) {
                val from = at(400.0, 155.0)
                val to = at(400.0 + 700.0, 155.0 + 3.0)
                hand.mouseMove(from.x, from.y)
                delay(40)
                hand.mousePress()
                delay(40)
                repeat(DRAG_STEPS) { i ->
                    val k = i + 1
                    hand.mouseMove(from.x + (to.x - from.x) * k / DRAG_STEPS, from.y + (to.y - from.y) * k / DRAG_STEPS)
                    delay(16)
                }
                delay(40)
                hand.mouseRelease()
                System.nanoTime()
            }
            val moved = onUi { store.document.slides[0].nodes.first { it.id == "s0-n1" }.frame!!.x!! }
            assertTrue(moved > 600.0, "the drag moved the line (x = $moved)")

            // 2. Undo of the drag: the finding must go.
            val undo = phase("undo the drag", updated = { !outOfBounds("s0-n1") }) {
                onUi { elementController.performUndo() }
                System.nanoTime()
            }

            // 3. Typing into the inspector's text field, then committing with Cmd/Ctrl+Enter.
            onUi { elementController.selectNode("s0-n4") }
            settle()
            automator.click(automator.waitForNode(tag = "ciacola-studio-tab-element", timeout = 10.seconds))
            settle()
            automator.click(scrollIntoView("ciacola-doc-text-value-input"))
            settle()
            var statsBeforeCommit: Any? = null
            val typing = phase("type in the text field", updated = { lintController.lastStats !== statsBeforeCommit }) {
                repeat(TYPED_KEYS) { i ->
                    hand.tap(KeyEvent.VK_A + i % 26)
                    delay(45)
                }
                statsBeforeCommit = lintController.lastStats
                val primary = if (hostOs.isMacOS) KeyEvent.VK_META else KeyEvent.VK_CONTROL
                hand.keyPress(primary)
                delay(20)
                hand.tap(KeyEvent.VK_ENTER)
                delay(20)
                hand.keyRelease(primary)
                System.nanoTime()
            }
            val typed = onUi { store.document.slides[0].nodes.first { it.id == "s0-n4" }.text!!.value.plainText }
            println("LINT_AFTER_EDIT typed text: \"$typed\"")

            // 4. One discrete edit per frame on this slide (the #549 phase), then a pause.
            var statsAtLastEdit: Any? = null
            val perFrame = phase("one edit per frame on this slide", updated = { lintController.lastStats !== statsAtLastEdit }) {
                onUi {
                    repeat(EDIT_FRAMES) { i ->
                        // The check that counts is the one for the last edit.
                        if (i == EDIT_FRAMES - 1) statsAtLastEdit = lintController.lastStats
                        store.edit("Opacity of s0-n1") { d -> d.withNode("s0-n1", 1.0 - (i % 10) * 0.05) }
                        withFrameNanos { }
                    }
                }
                System.nanoTime()
            }

            val phases = listOf(drag, undo, typing, perFrame)
            phases.forEach { println("LINT_AFTER_EDIT $it") }
            val csv = File(evidenceDir, "lint-after-edit-frame-intervals.csv")
            csv.parentFile.mkdirs()
            csv.writeText(
                buildString {
                    appendLine("phase,part,frame,intervalMs")
                    phases.forEach { p ->
                        p.during.forEachIndexed { i, ms -> appendLine("\"${p.label}\",during,$i,$ms") }
                        p.after.forEachIndexed { i, ms -> appendLine("\"${p.label}\",after,$i,$ms") }
                    }
                },
            )
            println("LINT_AFTER_EDIT_CSV ${csv.absolutePath}")
        }
    }

    /** Scrolls the Element inspector until the node tagged [tag] is on screen. */
    private suspend fun QaStudio.scrollIntoView(tag: String): AutomatorNode {
        automator.waitForNode(tag = tag, timeout = 10.seconds)
        val pane = checkNotNull(automator.waitForNode(tag = "ciacola-doc-element-inspector-root", timeout = 10.seconds).boundsOnScreen)
        val wheel = inputFor(window)
        repeat(40) {
            val box = automator.findOneByTestTag(tag)?.boundsOnScreen
            if (box != null && box.height > 4 && box.y > pane.y + 40 && box.y + box.height < pane.y + pane.height - 40) {
                return checkNotNull(automator.findOneByTestTag(tag))
            }
            val down = box == null || box.height <= 4 || box.y > pane.y + pane.height / 2
            wheel.mouseMove(pane.x + pane.width / 2, pane.y + pane.height / 2)
            wheel.mouseWheel(if (down) 1 else -1)
            delay(60)
            settle()
        }
        return checkNotNull(automator.findOneByTestTag(tag)) { "$tag is on screen" }
    }

    /** Polls [condition] every 2 ms and returns how long after [since] it first held. */
    private suspend fun awaitIssues(
        what: () -> String,
        since: Long = System.nanoTime(),
        timeoutMs: Long = 5_000,
        condition: () -> Boolean,
    ): Double {
        val deadline = since + timeoutMs * 1_000_000
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out: ${what()}" }
            delay(2)
        }
        return (System.nanoTime() - since) / 1_000_000.0
    }

    private fun DeckDocument.withNode(id: String, opacity: Double): DeckDocument = copy(
        slides = slides.map { s -> s.copy(nodes = s.nodes.map { n -> if (n.id == id) n.copy(opacity = opacity) else n }) },
    )

    private companion object {
        const val SLIDES = 24
        const val NODES = 12
        const val DRAG_STEPS = 40
        const val TYPED_KEYS = 24
        const val EDIT_FRAMES = 60
        const val AFTER_MS = 600L
    }
}
