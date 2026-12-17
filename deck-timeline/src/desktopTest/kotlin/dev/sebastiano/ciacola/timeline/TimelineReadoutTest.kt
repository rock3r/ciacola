package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The playhead readout (#204): plain, explained in words, opens Go to Slide, and agrees with the ruler. */
@OptIn(ExperimentalTestApi::class)
class TimelineReadoutTest {

    @Test
    fun `the readout and the ruler share one time format`() {
        // A long deck: both in m:ss.
        assertEquals("7:10.650", formatTimelineReadoutTime(430_650, totalMs = 600_000))
        assertEquals("7:12", formatTimelineRulerLabel(432_000, 6_000, maxVisibleMs = 600_000))
        // A short deck: both in seconds.
        assertEquals("2.950s", formatTimelineReadoutTime(2_950, totalMs = 14_000))
        assertEquals("3.0s", formatTimelineRulerLabel(3_000, 500, maxVisibleMs = 14_000))
        // A deck under 2 s: both in milliseconds.
        assertEquals("950ms", formatTimelineReadoutTime(950, totalMs = 1_800))
        assertEquals("1500ms", formatTimelineRulerLabel(1_500, 500, maxVisibleMs = 1_800))
        // The readout always uses the unit the ruler uses across the whole timeline.
        for (total in listOf(1_800, 14_000, 59_999, 60_000, 600_000)) {
            assertEquals(timelineRulerUnitFor(500, total), timelineReadoutUnit(total), "unit for a $total ms timeline")
        }
        assertEquals("1:00.000", formatTimelineReadoutTime(60_000, totalMs = 90_000))
    }

    @Test
    fun `zoomed-in ruler ticks on a long deck keep distinct labels`() {
        assertEquals(listOf("0:00.00", "0:00.05", "0:00.10", "0:00.15"), listOf(0, 50, 100, 150).map { formatTimelineRulerLabel(it, 50, maxVisibleMs = 90_000) })
        assertEquals("0:00.5", formatTimelineRulerLabel(500, 500, maxVisibleMs = 90_000))
    }

    @Test
    fun `adjacent ruler ticks never share a label at any zoom`() {
        val collisions = mutableListOf<String>()
        for (total in listOf(1_500, 14_000, 59_000, 60_000, 90_000, 900_000)) {
            for (step in MASTER_RULER_TICK_STEPS_MS) {
                val ticks = (0..60).map { it * step }.filter { it <= total }
                val labels = ticks.map { formatTimelineRulerLabel(it, step, maxVisibleMs = total) }
                labels.zipWithNext().forEachIndexed { i, (a, b) -> if (a == b) collisions += "total $total, step $step: ${ticks[i]} and ${ticks[i + 1]} both '$a'" }
            }
        }
        assertTrue(collisions.isEmpty(), collisions.take(10).joinToString("\n"))
    }

    @Test
    fun `locations read in words`() {
        assertEquals("Slide 125, Build Step 1 of 1", TimelinePlayheadLocation.Hold(124, 0, 1).description())
        assertEquals("Slide 3 · 2/4", TimelinePlayheadLocation.Hold(2, 1, 4).readoutLabel())
        assertEquals("From slide 3 to slide 4", TimelinePlayheadLocation.SlideChange(2, 4, 3).description())
        assertEquals("Slide 3 → 4", TimelinePlayheadLocation.SlideChange(2, 4, 3).readoutLabel())
        assertEquals("Slide 3, from Build Step 1 to 2", TimelinePlayheadLocation.StepChange(2, 0).description())
    }

    private fun ComposeUiTest.showPanel(controller: DocumentTimelineController, onGoToSlide: (() -> Unit)? = null) {
        // Under a shortcut host, as in a window: the transport group's keys dispatch only below one.
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_100.dp, 220.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false, onGoToSlide = onGoToSlide) }
            }
        }
        waitForIdle()
    }

    @Test
    fun `the readout is plain, explained in words, and opens Go to Slide`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        var opened = 0
        controller.seekToMs(2_950, allowCrossSlide = true)
        showPanel(controller) { opened++ }

        val readout = onNodeWithTag("ciacola-doc-timeline-playhead-readout")
        val config = readout.fetchSemanticsNode().config
        val text = config[SemanticsProperties.Text].joinToString { it.text }
        assertTrue(text.startsWith(formatTimelineReadoutTime(2_950, controller.snapshot.snapshot.totalDurationMs)) && "S1:" !in text, "readout: $text")
        val said = config[SemanticsProperties.ContentDescription].joinToString()
        assertTrue(said.startsWith("Playhead · Slide 1, Build Step"), "described as: $said")
        assertEquals(Role.Button, config[SemanticsProperties.Role])

        readout.performClick()
        waitForIdle()
        assertEquals(1, opened, "clicking the readout opens Go to Slide")

        // The readout is a control of the transport group (#240): the click highlighted it, so
        // Space and Enter on the focused group open Go to Slide too.
        val group = onNodeWithTag("ciacola-timeline-transport-group", useUnmergedTree = true)
        group.requestFocus()
        waitForIdle()
        group.performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        assertEquals(2, opened, "Space on the highlighted readout opens Go to Slide")
        group.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(3, opened, "Enter on the highlighted readout opens Go to Slide")

        // Hovering shows the same words in a tooltip.
        readout.performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        onNodeWithText(said, substring = true, useUnmergedTree = true).fetchSemanticsNode()
    }

    @Test
    fun `without Go to Slide the readout is not a button`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showPanel(controller)
        val config = onNodeWithTag("ciacola-doc-timeline-playhead-readout").fetchSemanticsNode().config
        assertTrue(SemanticsProperties.Role !in config, "no button without a Go to Slide command")
    }
}
