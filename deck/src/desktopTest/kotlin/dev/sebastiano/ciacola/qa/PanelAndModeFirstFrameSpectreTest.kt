package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Frame cost of opening Studio panels and of switching modes, in a real Story window with the
 * talk deck (#514).
 *
 * For each action the test changes the state on the UI thread at the start of a frame, then times
 * the next [FRAMES] frames with the wall clock. The frame that composes, lays out and draws the
 * change is the slow one, if any. Each panel opens once cold (the first time in this JVM) and then
 * [REPEATS] more times. The mode cycle Edit, Review, Present, Review, Edit also runs once cold and
 * then [REPEATS] more times.
 *
 * The test prints one `PANEL_FIRST_FRAME` line per action and writes a CSV file to the QA evidence
 * directory, printed as `PANEL_FIRST_FRAME_CSV`. The assertion is generous on purpose (no frame over
 * [LIMIT_MS] after a repeated open), so a busy machine does not make it flake. The numbers are the
 * real output.
 */
class PanelAndModeFirstFrameSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private data class Sample(val action: String, val run: Int, val framesMs: List<Double>) {
        /** The longest frame among the first ones after the change: the frame that built it. */
        val firstFrameMs: Double get() = framesMs.take(FIRST_FRAMES).max()
        val maxMs: Double get() = framesMs.max()
        val cold: Boolean get() = run == 0

        /**
         * The system slowed the window down: frames with nothing to draw took far longer than a
         * display refresh. macOS does this, for example, to a window that other windows cover.
         * Such a sample says nothing about Studio, so it is measured again or left out.
         */
        val throttled: Boolean get() = framesMs.drop(FIRST_FRAMES).sorted().let { it[it.size / 2] } > IDLE_FRAME_LIMIT_MS

        override fun toString(): String = String.format(
            Locale.ROOT,
            "%-28s run=%d %-8s%s first=%.1fms max=%.1fms frames=%s",
            action,
            run,
            if (cold) "cold" else "repeated",
            if (throttled) " THROTTLED" else "",
            firstFrameMs,
            maxMs,
            framesMs.joinToString(prefix = "[", postfix = "]") { String.format(Locale.ROOT, "%.1f", it) },
        )
    }

    @Test
    fun panelOpensAndModeSwitchesHaveShortFirstFrames(): Unit = runSpectreTest(timeout = 300.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            windowSize = DpSize(1440.dp, 920.dp),
            deckId = "not-just-plain-text-2024",
            timelineDocked = true,
            timelineExpanded = false,
            worker = "panel-first-frame",
        )
        val samples = mutableListOf<Sample>()
        with(studio) {
            settle()
            waitForWindowVisualIdle()
            // A person opens a panel some seconds after Studio starts, not in its first frames.
            delay(STARTUP_IDLE_MS)

            val panels = listOf(
                PanelAction("open Deck Theme", { studioWorkspace.themeSheetOpen = true }, { studioWorkspace.themeSheetOpen = false }),
                PanelAction("open timeline tracks", { timelineWindow.timelineExpanded = true }, { timelineWindow.timelineExpanded = false }),
                PanelAction("open Issues", { studioWorkspace.issuesDockOpen = true }, { studioWorkspace.issuesDockOpen = false }),
                PanelAction("open inspector", { studioWorkspace.toggleInspector() }, { studioWorkspace.toggleInspector() }),
            )
            for (panel in panels) {
                // The inspector is open by default: hide it first, so that "open" shows it.
                if (panel === panels.last()) onUi { if (studioWorkspace.isInspectorVisible) studioWorkspace.toggleInspector() }
                settle()
                repeat(REPEATS + 1) { run ->
                    var attempt = 0
                    var sample: Sample
                    do {
                        awaitUnthrottled()
                        sample = Sample(panel.name, run, measure(panel.open))
                        settle()
                        onUi { panel.close() }
                        settle()
                        waitForWindowVisualIdle()
                    } while (sample.throttled && !sample.cold && ++attempt < RETRIES)
                    samples += sample
                }
            }

            // The mode switch starts from a full Edit layout: inspector and timeline tracks open.
            onUi {
                if (!studioWorkspace.isInspectorVisible) studioWorkspace.toggleInspector()
                timelineWindow.timelineExpanded = true
            }
            settle()
            waitForWindowVisualIdle()

            val modes = listOf(StudioMode.Review, StudioMode.Present, StudioMode.Review, StudioMode.Edit)
            repeat(REPEATS + 1) { run ->
                var from = onUi { studioWorkspace.mode }
                for (to in modes) {
                    awaitUnthrottled()
                    samples += Sample("mode ${from.name} to ${to.name}", run, measure { studioWorkspace.switchMode(to) })
                    settle()
                    waitForWindowVisualIdle()
                    from = to
                }
            }
        }

        samples.forEach { println("PANEL_FIRST_FRAME $it") }
        val csv = File(studio.evidenceDir.apply { mkdirs() }, "panel-first-frame.csv")
        csv.writeText(
            buildString {
                appendLine("action,run,kind,throttled,firstFrameMs,maxMs")
                samples.forEach {
                    val kind = if (it.cold) "cold" else "repeated"
                    appendLine(
                        String.format(Locale.ROOT, "\"%s\",%d,%s,%b,%.2f,%.2f", it.action, it.run, kind, it.throttled, it.firstFrameMs, it.maxMs),
                    )
                }
            },
        )
        println("PANEL_FIRST_FRAME_CSV ${csv.absolutePath}")

        val slowRepeats = samples.filter { !it.cold && !it.throttled && it.firstFrameMs > LIMIT_MS }
        assertTrue(slowRepeats.isEmpty(), "repeated opens and mode switches draw their first frame within $LIMIT_MS ms: $slowRepeats")
    }

    private class PanelAction(val name: String, val open: () -> Unit, val close: () -> Unit)

    /** Waits, up to a limit, until idle frames come at the display rate again. */
    private suspend fun QaStudio.awaitUnthrottled() {
        repeat(RETRIES * 4) {
            val idle = measure { }.sorted()
            if (idle[idle.size / 2] <= IDLE_FRAME_LIMIT_MS) return
            delay(500)
        }
    }

    /** Applies [change] at the start of a frame and returns the wall-clock length of the next [FRAMES] frames. */
    private suspend fun QaStudio.measure(change: () -> Unit): List<Double> = onUi {
        withFrameNanos { }
        var last = System.nanoTime()
        change()
        List(FRAMES) {
            withFrameNanos { }
            val now = System.nanoTime()
            ((now - last) / 1e6).also { last = now }
        }
    }

    private companion object {
        const val REPEATS = 3
        const val FRAMES = 8
        const val FIRST_FRAMES = 3
        const val LIMIT_MS = 400.0
        const val IDLE_FRAME_LIMIT_MS = 60.0
        const val RETRIES = 5
        const val STARTUP_IDLE_MS = 4_000L
    }
}
