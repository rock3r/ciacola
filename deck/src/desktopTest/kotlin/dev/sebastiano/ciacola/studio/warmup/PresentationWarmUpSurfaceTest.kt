package dev.sebastiano.ciacola.studio.warmup

import dev.bnorm.storyboard.easel.Animatic
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The warm-up must pause while the window that draws it gets no frames (Studio minimised, covered,
 * or on another Space), resume when frames come back, and never count the paused time as work.
 */
class PresentationWarmUpSurfaceTest {

    private val ms = 1_000_000L

    private val states = listOf(
        Animatic.StateDescriptor(0, 0, 0, isBoundaryStart = false, isBoundaryEnd = false),
        Animatic.StateDescriptor(1, 0, 1, isBoundaryStart = false, isBoundaryEnd = true),
        Animatic.StateDescriptor(2, 1, 0, isBoundaryStart = true, isBoundaryEnd = false),
        Animatic.StateDescriptor(3, 2, 0, isBoundaryStart = true, isBoundaryEnd = false),
    )

    /** A controller wired to a watch, the way the preview wires them. */
    private fun wired(): Pair<PresentationWarmUpController, WarmUpSurfaceWatch> {
        val controller = PresentationWarmUpController()
        controller.schedule(PresentationWarmUpPlanner.plan(states, sceneKey = { "slide-$it" }))
        val watch = WarmUpSurfaceWatch(onHiddenChanged = { controller.surfaceHidden = it })
        return controller to watch
    }

    /** Delivers frames every [stepMs] from [fromMs] until [toMs]; returns the time of the last. */
    private fun WarmUpSurfaceWatch.frames(fromMs: Long, toMs: Long, stepMs: Long): Long {
        var t = fromMs
        while (t <= toMs) {
            onFrame(t * ms)
            t += stepMs
        }
        return t - stepMs
    }

    @Test
    fun slowFramesPauseTheWarmUpAndNormalFramesResumeIt() {
        val (controller, watch) = wired()
        watch.beginFrames(0L)
        watch.frames(fromMs = 16, toMs = 160, stepMs = 16)
        assertTrue(controller.canRun, "normal frames: the warm-up runs")

        // Studio is covered: the renderer waits about 300 ms after each frame.
        watch.onFrame(470 * ms)
        assertTrue(controller.canRun, "one slow frame is not enough to pause")
        watch.onFrame(780 * ms)
        assertTrue(watch.stalled)
        assertTrue(controller.surfaceHidden)
        assertFalse(controller.canRun, "frames every 300 ms pause the warm-up")
        assertEquals("0% · Paused while Studio is not visible", warmUpStatusText(controller))

        // Studio is visible again: frames are back to normal.
        watch.onFrame(796 * ms)
        watch.onFrame(812 * ms)
        assertTrue(controller.surfaceHidden, "two normal frames are not enough to resume")
        watch.onFrame(828 * ms)
        assertFalse(controller.surfaceHidden)
        assertTrue(controller.canRun, "normal frames resume the warm-up")
    }

    @Test
    fun noFrameAtAllWhileOneIsDuePausesTheWarmUp() {
        val (controller, watch) = wired()
        watch.beginFrames(0L)
        watch.onFrame(16 * ms)
        watch.check(900 * ms)
        assertTrue(controller.canRun, "a frame can take a while")
        watch.check(1_100 * ms)
        assertTrue(controller.surfaceHidden, "no frame for over a second pauses the warm-up")
        assertEquals(1_100 * ms - 16 * ms, watch.pausedNanos(1_100 * ms), "the pause counts from the last frame")
    }

    @Test
    fun gapsWhileTheWarmUpIsHeldForAnotherReasonMeanNothing() {
        val (controller, watch) = wired()
        watch.beginFrames(0L)
        watch.onFrame(16 * ms)
        watch.endFrames()
        watch.check(10_000 * ms)
        assertTrue(controller.canRun, "a hold (input, Pause) asks for no frames, so no frames is fine")
        watch.beginFrames(10_000 * ms)
        watch.frames(fromMs = 10_016, toMs = 10_100, stepMs = 16)
        assertTrue(controller.canRun)
    }

    @Test
    fun aMinimisedWindowPausesAtOnceAndResumesOnlyWhenFramesReturn() {
        val (controller, watch) = wired()
        watch.beginFrames(0L)
        watch.onFrame(16 * ms)
        watch.setWindowHidden(true, 20 * ms)
        assertTrue(controller.surfaceHidden, "minimised: paused at once, without waiting for a gap")
        watch.setWindowHidden(false, 5_020 * ms)
        assertTrue(controller.surfaceHidden, "restored: still paused until frames come back")
        watch.frames(fromMs = 5_040, toMs = 5_090, stepMs = 16)
        assertFalse(controller.surfaceHidden, "frames came back: resumed")
        val paused = watch.pausedNanos(6_000 * ms)
        assertTrue(paused in (5_000 * ms)..(5_040 * ms), "the whole minimised time is paused, got ${paused / ms} ms")
    }

    @Test
    fun theEstimateLeavesOutThePausedTime() {
        val (controller, watch) = wired()
        val unit = checkNotNull(controller.nextUnit)
        // One unit: 100 ms of drawing, then Studio is minimised for 30 s in the middle of it.
        val start = 0L
        val pausedAtStart = watch.pausedNanos(start)
        watch.beginFrames(start)
        watch.frames(fromMs = 16, toMs = 48, stepMs = 16)
        watch.setWindowHidden(true, 50 * ms)
        watch.setWindowHidden(false, 30_050 * ms)
        val end = watch.frames(fromMs = 30_066, toMs = 30_130, stepMs = 16)
        val active = watch.activeNanos(start, pausedAtStart, end * ms)
        controller.completeUnit(unit, active)

        val mean = checkNotNull(controller.progress?.meanUnitNanos)
        assertTrue(mean < 200 * ms, "the unit took ${mean / ms} ms of work, not 30 s")
        val eta = checkNotNull(controller.progress?.etaMillis)
        val left = controller.pending.size
        assertTrue(eta <= left * 200L, "about $left units left at ~100 ms each, the estimate says $eta ms")
    }

    @Test
    fun theEstimateDoesNotGrowWhileNothingIsDone() {
        val (controller, watch) = wired()
        controller.completeUnit(checkNotNull(controller.nextUnit), 100 * ms)
        val before = controller.progress?.etaMillis
        watch.beginFrames(0L)
        watch.check(5_000 * ms)
        assertTrue(controller.surfaceHidden)
        assertEquals(before, controller.progress?.etaMillis, "time passing with no work leaves the estimate as it was")
    }
}
