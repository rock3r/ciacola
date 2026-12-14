package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.ui.LocalStudioMotion
import dev.sebastiano.ciacola.ui.StudioMotion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Zoom, Fit and scroll that Studio starts animate with `StudioMotion.Layout` (#506). The canvas
 * draws and hit-tests with the displayed values, a new move retargets the running one, a direct
 * change stops it, and Reduce motion makes every move snap.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineViewportMotionTest {

    private val surface = TimelineSurface.Docked
    private val widthPx = 1_000f

    private fun viewport() = TimelineViewportState().apply {
        contentDurationMs = 60_000
        updateSurfaceMetrics(surface, widthPx, 1f)
        applyStickyFitIfNeeded(surface)
    }

    private fun ComposeUiTest.composeMotion(vp: TimelineViewportState, reduced: Boolean = false) {
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(LocalStudioMotion provides StudioMotion.values(reduced)) {
                TimelineViewportMotionEffect(vp, surface)
            }
        }
        mainClock.advanceTimeByFrame()
    }

    private fun TimelineViewportState.centreTime() = timeForX(widthPx / 2f, surface)

    @Test
    fun interpolationEndsExactlyAndKeepsAZoomAnchorStill() {
        val from = TimelineViewportFrame(dpPerMs = 0.02f, scrollDp = 0f)
        val to = TimelineViewportFrame(dpPerMs = 0.2f, scrollDp = 5_000f)
        assertEquals(to, interpolateTimelineFrame(from, to, widthDp = 1_000f, fraction = 1f))
        val start = interpolateTimelineFrame(from, to, widthDp = 1_000f, fraction = 0f)
        assertEquals(from.dpPerMs, start.dpPerMs, 1e-6f)
        assertEquals(from.scrollDp, start.scrollDp, 0.01f)

        // A zoom about the centre: the centre time is the same in every frame.
        val vp = viewport()
        val anchorTime = vp.centreTime()
        val zoomFrom = TimelineViewportFrame(vp.dpPerMs, vp.scrollDp(surface))
        vp.zoomBy(4f, anchorX = widthPx / 2f, surface = surface)
        val zoomTo = TimelineViewportFrame(vp.dpPerMs, vp.scrollDp(surface))
        for (fraction in listOf(0.25f, 0.5f, 0.75f)) {
            val frame = interpolateTimelineFrame(zoomFrom, zoomTo, widthDp = widthPx, fraction = fraction)
            val centre = (widthPx / 2f + frame.scrollDp - TIMELINE_LEFT_PAD_DP) / frame.dpPerMs
            assertEquals(anchorTime, centre, 1f, "anchor moved at $fraction")
        }

        // A plain scroll moves at one speed.
        val half = interpolateTimelineFrame(
            TimelineViewportFrame(0.1f, 0f),
            TimelineViewportFrame(0.1f, 800f),
            widthDp = widthPx,
            fraction = 0.5f,
        )
        assertEquals(0.1f, half.dpPerMs, 1e-5f)
        assertEquals(400f, half.scrollDp, 0.05f)
    }

    @Test
    fun withoutAComposedSurfaceAMoveAppliesAtOnce() {
        val vp = viewport()
        val before = vp.dpPerMs
        vp.animated(surface) { zoomBy(1.4f, anchorX = widthPx / 2f, surface = surface) }
        assertEquals(before * 1.4f, vp.dpPerMs, 1e-6f)
        assertFalse(vp.isMoving(surface))
    }

    @Test
    fun aZoomButtonAnimatesAndTheDisplayedValueIsWhatTheCanvasHitTests() = runComposeUiTest {
        val vp = viewport()
        composeMotion(vp)
        val fromDp = vp.dpPerMs
        val anchorTime = vp.centreTime()

        runOnUiThread { vp.animated(surface) { zoomBy(1.4f, anchorX = widthPx / 2f, surface = surface) } }
        val targetDp = fromDp * 1.4f
        // The end is known at once, and nothing is drawn there yet.
        assertTrue(vp.isMoving(surface))
        assertEquals(targetDp, vp.targetDpPerMs(surface), 1e-6f)
        assertEquals(fromDp, vp.dpPerMs, 1e-6f)

        mainClock.advanceTimeBy(100)
        val mid = vp.dpPerMs
        assertTrue(mid > fromDp && mid < targetDp, "mid-move zoom $mid is not between $fromDp and $targetDp")
        // Hit-testing reads the displayed zoom: the time under the pointer is the time drawn there.
        assertEquals(anchorTime, vp.centreTime(), 1f)
        assertEquals(vp.xForTime(anchorTime, surface), widthPx / 2f, 0.5f)

        mainClock.advanceTimeBy(200)
        assertFalse(vp.isMoving(surface))
        assertEquals(targetDp, vp.dpPerMs, 1e-6f)
    }

    @Test
    fun aSecondMoveRetargetsTheRunningOneAndNeverQueues() = runComposeUiTest {
        val vp = viewport()
        composeMotion(vp)
        val fromDp = vp.dpPerMs

        runOnUiThread { vp.animated(surface) { zoomBy(1.4f, anchorX = widthPx / 2f, surface = surface) } }
        mainClock.advanceTimeBy(100)
        val shown = vp.dpPerMs
        runOnUiThread { vp.animated(surface) { zoomBy(1.4f, anchorX = widthPx / 2f, surface = surface) } }
        // Two presses add up from where the first one ends, and the drawn zoom does not jump.
        assertEquals(fromDp * 1.4f * 1.4f, vp.targetDpPerMs(surface), 1e-5f)
        assertEquals(shown, vp.dpPerMs, 1e-6f)

        // One Layout duration after the second press, the move is over: nothing ran after it.
        mainClock.advanceTimeBy(220)
        assertFalse(vp.isMoving(surface))
        assertEquals(fromDp * 1.4f * 1.4f, vp.dpPerMs, 1e-5f)
    }

    @Test
    fun aDirectZoomOrPlaybackFollowStopsTheMoveWhereItIs() = runComposeUiTest {
        val vp = viewport()
        composeMotion(vp)
        runOnUiThread { vp.animated(surface) { zoomToRange(20_000, 22_000, surface = surface) } }
        mainClock.advanceTimeBy(100)

        // A wheel zoom (a direct change) starts from what is drawn and stops the move.
        val shown = vp.dpPerMs
        runOnUiThread { vp.zoomBy(1.1f, anchorX = widthPx / 2f, surface = surface) }
        assertFalse(vp.isMoving(surface))
        assertEquals(shown * 1.1f, vp.dpPerMs, 1e-6f)
        mainClock.advanceTimeBy(300)
        assertEquals(shown * 1.1f, vp.dpPerMs, 1e-6f)

        // Playback follow pages at once and stops a running move.
        runOnUiThread { vp.animated(surface) { zoomToFit(surface) } }
        mainClock.advanceTimeBy(60)
        assertTrue(vp.isMoving(surface))
        runOnUiThread { vp.pageToTimeIfNeeded(59_000f, surface = surface) }
        assertFalse(vp.isMoving(surface))
        val paged = vp.scrollDp(surface)
        mainClock.advanceTimeBy(300)
        assertEquals(paged, vp.scrollDp(surface), 1e-3f)
    }

    @Test
    fun aFitThatFinishesStaysStickyAcrossAResize() = runComposeUiTest {
        val vp = viewport()
        composeMotion(vp)
        runOnUiThread { vp.zoomToRange(20_000, 22_000, surface = surface) }
        runOnUiThread { vp.animated(surface) { zoomToFit(surface) } }
        mainClock.advanceTimeBy(300)
        assertFalse(vp.isMoving(surface))
        assertTrue(vp.isFitLocked)

        runOnUiThread {
            vp.updateSurfaceMetrics(surface, 1_500f, 1f)
            vp.applyStickyFitIfNeeded(surface)
        }
        assertEquals(vp.fitDpPerMs(surface), vp.dpPerMs, 1e-7f)
        assertEquals(0f, vp.scrollDp(surface))
    }

    @Test
    fun aFitStoppedPartWayIsNotStickyAndAResizeKeepsTheView() = runComposeUiTest {
        val vp = viewport()
        composeMotion(vp)
        runOnUiThread { vp.zoomToRange(20_000, 22_000, surface = surface) }
        runOnUiThread { vp.animated(surface) { zoomToFit(surface) } }
        mainClock.advanceTimeBy(80)
        runOnUiThread { vp.stopMotion() }
        val heldDp = vp.dpPerMs
        val heldScroll = vp.scrollDp(surface)
        assertFalse(vp.isFitLocked)

        runOnUiThread {
            vp.updateSurfaceMetrics(surface, 1_500f, 1f)
            vp.applyStickyFitIfNeeded(surface)
        }
        mainClock.advanceTimeBy(300)
        assertEquals(heldDp, vp.dpPerMs, 1e-7f)
        assertEquals(heldScroll, vp.scrollDp(surface), 1e-3f)
    }

    @Test
    fun reduceMotionMakesEveryMoveSnap() = runComposeUiTest {
        val vp = viewport()
        composeMotion(vp, reduced = true)
        val fromDp = vp.dpPerMs
        runOnUiThread { vp.animated(surface) { zoomBy(1.4f, anchorX = widthPx / 2f, surface = surface) } }
        assertFalse(vp.isMoving(surface))
        assertEquals(fromDp * 1.4f, vp.dpPerMs, 1e-6f)
        runOnUiThread { vp.animated(surface) { zoomToFit(surface) } }
        assertFalse(vp.isMoving(surface))
        assertEquals(vp.fitDpPerMs(surface), vp.dpPerMs, 1e-6f)
    }
}
