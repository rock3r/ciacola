package dev.sebastiano.ciacola.timeline

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Play reveals the playhead when it is off screen, and playback then pages the timeline to follow
 * it until the user scrolls or zooms by hand. Playback starts through
 * [DocumentTimelineController.togglePlayback], the action that the transport button and the
 * Play/Pause shortcuts call.
 */
class TimelinePlayheadFollowTest {

    private val widthPx = 1_000f
    private val marginPx = widthPx * PLAYHEAD_FOLLOW_MARGIN_FRACTION

    /** A 30-slide deck zoomed so that one viewport shows about a sixth of it. */
    private fun controller(): DocumentTimelineController {
        val controller = TimelineFixtures.controller(TimelineFixtures.largeDeck())
        val viewport = controller.viewport
        viewport.updateSurfaceMetrics(TimelineSurface.Docked, widthPx, surfaceDensity = 1f)
        val totalMs = controller.snapshot.snapshot.totalDurationMs
        assertTrue(totalMs > 6_000, "The fixture deck is long enough to need paging ($totalMs ms)")
        viewport.setZoomDpPerMs(widthPx / (totalMs / 6f), anchorX = 0f)
        viewport.scrollHorizontallyTo(0f)
        return controller
    }

    private val DocumentTimelineController.totalMs: Int get() = snapshot.snapshot.totalDurationMs

    private fun DocumentTimelineController.playheadX(): Float = viewport.xForTime(playheadMs.toFloat())

    private fun DocumentTimelineController.assertPlayheadVisible(message: String) {
        val x = playheadX()
        assertTrue(x in 0f..widthPx, "$message (x=$x)")
    }

    @Test
    fun `play reveals a playhead that is off screen to the right`() {
        val controller = controller()
        val zoom = controller.viewport.dpPerMs
        controller.seekToMs(controller.totalMs / 2)
        assertTrue(controller.playheadX() > widthPx, "Precondition: the playhead is off screen to the right")

        controller.togglePlayback()

        assertTrue(controller.isPlaying)
        assertEquals(marginPx, controller.playheadX(), absoluteTolerance = 1f, message = "Lands near the left edge")
        assertEquals(zoom, controller.viewport.dpPerMs, "Play never changes the zoom")
    }

    @Test
    fun `play reveals a playhead that is off screen to the left`() {
        val controller = controller()
        controller.seekToMs(controller.totalMs / 4)
        controller.viewport.scrollHorizontallyTo(controller.viewport.maxScrollX)
        assertTrue(controller.playheadX() < 0f, "Precondition: the playhead is off screen to the left")

        controller.togglePlayback()

        assertEquals(marginPx, controller.playheadX(), absoluteTolerance = 1f, message = "Lands near the left edge")
    }

    @Test
    fun `play does not scroll when the playhead is already visible`() {
        val controller = controller()
        controller.viewport.scrollHorizontallyTo(2_000f)
        val visibleMs = controller.viewport.timeForX(widthPx / 2f).toInt()
        controller.seekToMs(visibleMs)
        val scrollBefore = controller.viewport.scrollX

        controller.togglePlayback()

        assertEquals(scrollBefore, controller.viewport.scrollX, "A visible playhead does not move the timeline")
    }

    @Test
    fun `play clamps the reveal at both ends of the timeline`() {
        val end = controller()
        end.seekToMs(end.totalMs)
        end.togglePlayback()
        assertEquals(end.viewport.maxScrollX, end.viewport.scrollX, "The end of the timeline clamps the scroll")
        end.assertPlayheadVisible("The playhead at the end is visible")

        val start = controller()
        start.viewport.scrollHorizontallyTo(start.viewport.maxScrollX)
        start.seekToMs(0)
        start.togglePlayback()
        assertEquals(0f, start.viewport.scrollX, "The start of the timeline clamps the scroll")
        start.assertPlayheadVisible("The playhead at the start is visible")
    }

    @Test
    fun `playback follows the playhead across several pages`() {
        val controller = controller()
        controller.togglePlayback()
        var pages = 0
        var lastScroll = controller.viewport.scrollX
        for (timeMs in 0..controller.totalMs step 16) {
            controller.syncPlayheadFromStage(timeMs)
            controller.assertPlayheadVisible("The playhead stays visible at $timeMs ms")
            val scroll = controller.viewport.scrollX
            if (scroll != lastScroll) {
                assertTrue(scroll > lastScroll, "Following only pages forward while playing forward")
                // A page jump, not a smooth per-frame scroll.
                assertTrue(scroll - lastScroll > widthPx / 2f || scroll == controller.viewport.maxScrollX)
                pages++
                lastScroll = scroll
            }
        }
        assertTrue(pages >= 4, "Following turned several pages ($pages)")
        assertEquals(controller.viewport.maxScrollX, controller.viewport.scrollX, "Following ends at the end")
    }

    @Test
    fun `playback reveals a playhead that jumps off screen`() {
        val controller = controller()
        controller.togglePlayback()
        controller.syncPlayheadFromStage(controller.totalMs / 2)
        assertEquals(marginPx, controller.playheadX(), absoluteTolerance = 1f)
    }

    @Test
    fun `a manual scroll stops following until the next play`() {
        val controller = controller()
        controller.togglePlayback()
        assertFalse(controller.isPlaybackFollowOptedOut, "Play alone does not opt out")
        controller.viewport.userScrollHorizontallyBy(10f)
        val scrollAfterUser = controller.viewport.scrollX

        controller.syncPlayheadFromStage(controller.totalMs / 2)
        assertEquals(scrollAfterUser, controller.viewport.scrollX, "Following never fights the user")
        assertTrue(controller.isPlaybackFollowOptedOut, "Slide auto-framing also leaves the user's view alone")

        controller.togglePlayback()
        assertFalse(controller.isPlaying)
        assertFalse(controller.isPlaybackFollowOptedOut, "The opt-out ends with the playback")
        controller.togglePlayback()
        assertEquals(marginPx, controller.playheadX(), absoluteTolerance = 1f, message = "The next Play follows again")
    }

    @Test
    fun `a manual zoom stops following until the next play`() {
        val controller = controller()
        controller.togglePlayback()
        controller.viewport.zoomBy(1.1f, anchorX = 0f)
        val scrollAfterUser = controller.viewport.scrollX

        controller.syncPlayheadFromStage(controller.totalMs / 2)
        assertEquals(scrollAfterUser, controller.viewport.scrollX, "Following never fights the user")
    }

    @Test
    fun `scrubbing or seeking while paused never scrolls`() {
        val controller = controller()
        controller.seekToMs(controller.totalMs / 2)
        controller.seekToMs(controller.totalMs, isTimelineScrub = true)
        controller.syncPlayheadFromStage(controller.totalMs / 3)
        assertEquals(0f, controller.viewport.scrollX)

        controller.togglePlayback()
        controller.togglePlayback()
        assertFalse(controller.isPlaying)
        val scrollAfterPause = controller.viewport.scrollX
        controller.seekToMs(0)
        controller.syncPlayheadFromStage(controller.totalMs)
        assertEquals(scrollAfterPause, controller.viewport.scrollX, "Pausing stops following")
    }
}
