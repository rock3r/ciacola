package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** An edit of a loop that plays in its own timeline applies at once, and the cycles it played already still count. */
@OptIn(ExperimentalTestApi::class)
class LoopEditWhilePlayingTest {

    private val controller = TimelineFixtures.controller()
    private val loopId = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().first().loopId

    /** Plays the loop, with cycles of one second that repeat [count] times, on a clock that only the test moves. */
    private fun ComposeUiTest.play(count: Int) {
        controller.setLoopPeriodMs(loopId, 1_000L)
        controller.setLoopIterations(loopId, count)
        controller.enterLoopSubComp(loopId)
        controller.isPlaying = true
        mainClock.autoAdvance = false
        setContent { LoopSubCompPlaybackEffect(controller) }
    }

    private fun ComposeUiTest.advance(millis: Int) = repeat(millis / 16) { mainClock.advanceTimeByFrame() }

    /** Plays until about the middle of the second cycle. */
    private fun ComposeUiTest.playIntoTheSecondCycle(count: Int) {
        play(count)
        advance(1_500)
        assertTrue(controller.isPlaying)
        assertTrue((controller.subCompositionScrubMillis ?: 0L) in 300L..600L, "in the second cycle, at ${controller.subCompositionScrubMillis}")
    }

    @Test
    fun `a new period does not start the count of repeats again`() = runComposeUiTest {
        playIntoTheSecondCycle(count = 2)
        runOnUiThread { controller.setLoopPeriodMs(loopId, 900L) }
        advance(800)
        assertFalse(controller.isPlaying, "the second cycle was the last one")
        assertEquals(900L, controller.subCompositionScrubMillis, "it stops at the end of the new period")
    }

    @Test
    fun `a new repeat count includes the cycles that played already`() = runComposeUiTest {
        playIntoTheSecondCycle(count = 5)
        runOnUiThread { controller.setLoopIterations(loopId, 2) }
        advance(900)
        assertFalse(controller.isPlaying, "the second cycle was the last one")
    }

    @Test
    fun `a higher repeat count plays more cycles`() = runComposeUiTest {
        playIntoTheSecondCycle(count = 2)
        runOnUiThread { controller.setLoopIterations(loopId, 3) }
        advance(900)
        assertTrue(controller.isPlaying, "the third cycle plays")
        advance(1_000)
        assertFalse(controller.isPlaying)
    }

    @Test
    fun `playing again after the end starts a new count`() = runComposeUiTest {
        playIntoTheSecondCycle(count = 2)
        advance(900)
        assertFalse(controller.isPlaying, "both cycles played")
        runOnUiThread { controller.isPlaying = true }
        advance(1_500)
        assertTrue(controller.isPlaying, "the second cycle of the new count plays")
        advance(900)
        assertFalse(controller.isPlaying)
    }
}
