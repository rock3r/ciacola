package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.BroadcastFrameClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

/** Playing a loop in its own timeline, on frames that do not last a whole number of milliseconds. */
class LoopSubCompPlaybackTest {

    private fun openLoop(): DocumentTimelineController {
        val controller = TimelineFixtures.controller()
        val loop = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().first()
        controller.enterLoopSubComp(loop.loopId)
        assertTrue(loop.effectivePeriodMs > 1_100L, "the loop is longer than the test plays")
        controller.isPlaying = true
        return controller
    }

    @Test
    fun `a loop plays at real speed on a 144 Hz display`() = runBlocking {
        val controller = openLoop()
        val frames = BroadcastFrameClock()
        val periodMs = assertNotNull(controller.activeSubCompLoopRef()).effectivePeriodMs
        val player = launch(frames) { playLoopSubComp(controller, periodMs, activeMs = periodMs, iterations = null) }
        yield()
        for (frame in 0..144) {
            frames.sendFrame(frame * 6_944_444L)
            yield()
        }
        val played = controller.subCompositionScrubMillis ?: 0L
        player.cancel()
        assertTrue(played in 995L..1_000L, "one second of frames plays one second of the loop, got $played ms")
    }

    @Test
    fun `going to the start or the end of a playing loop stops there`() = runBlocking {
        for (atStart in listOf(true, false)) {
            val controller = openLoop()
            val frames = BroadcastFrameClock()
            val periodMs = assertNotNull(controller.activeSubCompLoopRef()).effectivePeriodMs
            val player = launch(frames) { playLoopSubComp(controller, periodMs, activeMs = periodMs, iterations = null) }
            yield()
            for (frame in 0..40) {
                if (frame == 20) controller.goToTimelineEdge(atStart)
                frames.sendFrame(frame * 10_000_000L)
                yield()
            }
            val shown = controller.subCompositionScrubMillis
            player.cancel()
            assertEquals(if (atStart) 0L else periodMs, shown)
            assertFalse(controller.isPlaying, "as in the timeline of the deck")
        }
    }

    @Test
    fun `a loop with a repeat count stops at the end of its last cycle`() = runBlocking {
        val controller = openLoop()
        val frames = BroadcastFrameClock()
        val player = launch(frames) { playLoopSubComp(controller, periodMs = 100L, activeMs = 80L, iterations = 2) }
        yield()
        for (frame in 0..30) {
            frames.sendFrame(frame * 10_000_000L)
            yield()
        }
        assertTrue(player.isCompleted)
        assertFalse(controller.isPlaying)
        assertEquals(80L, controller.subCompositionScrubMillis)
    }
}
