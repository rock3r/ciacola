package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.presenter.rememberPresenterWindow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * The ambient loop clock is ticked by every window that shows loops: the Story window (stage and
 * Present mode) and the Presenter window (current and next slide previews). These tests check that
 * each of those consumers sees the loop advance, also when the Story window draws no frames.
 */
@OptIn(ExperimentalTestApi::class)
class FreeLoopClockTest {

    // The Foundation deck's "ambient-loop" slide runs this loop (period 6000 ms in the deck).
    private val loopId = "foundation.ambientMesh/time"
    private val periodMs = 6_000L

    private val frameNanos = 8_333_333L // One frame at 120 Hz.

    @Test
    fun twoWindowsDrawingTheSameFramesCountTheTimeOnce() {
        val clock = FreeLoopClock()
        var storyPrev = -1L
        var presenterPrev = -1L
        for (frame in 0..120) {
            val nanos = frame * frameNanos
            clock.onFrame(storyPrev, nanos)
            storyPrev = nanos
            clock.onFrame(presenterPrev, nanos + 200_000L) // The Presenter draws 0.2 ms later.
            presenterPrev = nanos + 200_000L
        }
        val elapsed = clock.millis.longValue
        assertTrue(elapsed in 995L..1_005L, "Loops must run at real speed, not twice as fast: $elapsed ms in 1 s")
    }

    @Test
    fun clockKeepsAdvancingWhileOnlyOneWindowDraws() {
        val clock = FreeLoopClock()
        var storyPrev = -1L
        var presenterPrev = -1L
        var nanos = 0L
        // Both windows draw for 0.5 s.
        while (nanos <= 500_000_000L) {
            clock.onFrame(storyPrev, nanos); storyPrev = nanos
            clock.onFrame(presenterPrev, nanos); presenterPrev = nanos
            nanos += frameNanos
        }
        val afterBoth = clock.millis.longValue
        // The Story window is minimised: only the Presenter draws for the next second.
        val minimisedUntil = nanos + 1_000_000_000L
        while (nanos <= minimisedUntil) {
            clock.onFrame(presenterPrev, nanos); presenterPrev = nanos
            nanos += frameNanos
        }
        val afterPresenterOnly = clock.millis.longValue
        assertTrue(afterPresenterOnly - afterBoth in 990L..1_010L, "Presenter alone must keep the clock running")
        // The Story window comes back. Its stale previous frame must not count the gap again.
        clock.onFrame(storyPrev, nanos)
        clock.onFrame(presenterPrev, nanos)
        val afterRestore = clock.millis.longValue
        assertTrue(afterRestore - afterPresenterOnly in 0L..10L, "Restoring a window must not make loops jump")
    }

    @Test
    fun aTickerThatStartsAddsNothingOnItsFirstFrame() {
        val clock = FreeLoopClock()
        clock.onFrame(-1L, 5_000_000_000L)
        assertEquals(0L, clock.millis.longValue)
        clock.onFrame(5_000_000_000L, 5_100_000_000L)
        assertEquals(100L, clock.millis.longValue)
    }

    @Test
    fun aWindowWhoseFrameTimesLagFarBehindStillAdvancesTheClock() {
        val clock = FreeLoopClock()
        clock.onFrame(-1L, 50_000_000_000L)
        clock.onFrame(50_000_000_000L, 50_016_000_000L)
        val before = clock.millis.longValue
        // A second window on a frame-time base 20 s behind keeps ticking alone.
        clock.onFrame(-1L, 30_000_000_000L)
        clock.onFrame(30_000_000_000L, 30_100_000_000L)
        assertEquals(before + 100L, clock.millis.longValue)
    }

    @Test
    fun aTickerStopsAskingForFramesOnceNothingReadsTheClock() = runTest {
        val frames = BroadcastFrameClock()
        val clock = FreeLoopClock()
        val ticker = launch(frames) { clock.tickWhileRead() }
        var nanos = 0L
        fun frame() {
            nanos += frameNanos
            frames.sendFrame(nanos)
            runCurrent()
        }
        runCurrent()
        // A loop on the stage reads the clock on every frame: the ticker keeps asking for frames.
        repeat(120) {
            clock.millis.longValue
            frame()
        }
        assertTrue(frames.hasAwaiters, "A read clock keeps ticking")
        val readMillis = clock.millis.longValue
        assertTrue(readMillis in 980L..1_000L, "The read clock runs at real speed: $readMillis ms")
        // Nothing reads the clock any more, as on a slide with no loops. After about a second the
        // ticker asks for no more frames, so an idle window draws nothing.
        repeat(130) { frame() }
        assertFalse(frames.hasAwaiters, "An unread clock must not keep asking for frames")
        ticker.cancel()
    }

    @Test
    fun aReadWakesAnIdleTickerAndTheLoopsGoOnWithoutAJump() = runTest {
        val frames = BroadcastFrameClock()
        val clock = FreeLoopClock()
        val ticker = launch(frames) { clock.tickWhileRead() }
        var nanos = 0L
        fun frame() {
            nanos += frameNanos
            frames.sendFrame(nanos)
            runCurrent()
        }
        runCurrent()
        repeat(200) { frame() }
        assertFalse(frames.hasAwaiters, "The unread ticker is idle")
        val idleMillis = clock.millis.longValue
        runCurrent()
        assertTrue(frames.hasAwaiters, "A read wakes the ticker")
        // Ten seconds pass while the ticker sleeps: the loops must not jump by that time.
        nanos += 10_000_000_000L
        repeat(61) {
            clock.millis.longValue
            frame()
        }
        val advanced = clock.millis.longValue - idleMillis
        assertTrue(advanced in 480L..510L, "The clock goes on from where it stopped: advanced $advanced ms")
        ticker.cancel()
    }

    @Test
    fun storyWindowTickerAdvancesTheStageAndBothPresenterPreviews() = runComposeUiTest {
        mainClock.autoAdvance = false
        val store = createLoadedTestDeckStore()
        lateinit var sessions: PresentSessions
        setContent {
            val clock = rememberFreeLoopClock("foundation")
            sessions = remember(store) { PresentSessions(store, clock) }
            // The Story window's decorator wraps the stage (it shows Present mode too).
            val storyWindow = rememberFreeLoopClockWindow(clock, animate = true)
            storyWindow.decorator.decorate {}
        }
        assertEveryConsumerAdvances(sessions)
    }

    @Test
    fun presenterWindowTicksThePreviewsWhileTheStoryWindowDrawsNothing() = runComposeUiTest {
        mainClock.autoAdvance = false
        val store = createLoadedTestDeckStore()
        lateinit var sessions: PresentSessions
        setContent {
            val clock = rememberFreeLoopClock("foundation")
            sessions = remember(store) { PresentSessions(store, clock) }
            val deck = remember { buildFoundationTestStoryboard() }
            val animatic = rememberAnimatic(storyboard = { deck })
            // No Story window ticker at all, as when that window is minimised or hidden.
            val presenterWindow = rememberPresenterWindow(animatic = animatic)
            presenterWindow.windowContentDecorator = rememberFreeLoopClockDecorator(clock, animate = true)
            Box(Modifier.size(1120.dp, 680.dp).shortcutTestHost()) { presenterWindow.Content() }
        }
        assertEveryConsumerAdvances(sessions)
    }

    @Test
    fun pausedLoopsStayStillInEveryWindow() = runComposeUiTest {
        mainClock.autoAdvance = false
        val store = createLoadedTestDeckStore()
        var animate by mutableStateOf(true)
        lateinit var sessions: PresentSessions
        setContent {
            val clock = rememberFreeLoopClock("foundation")
            sessions = remember(store) { PresentSessions(store, clock) }
            rememberFreeLoopClockWindow(clock, animate).decorator.decorate {}
            rememberFreeLoopClockDecorator(clock, animate).decorate {}
        }
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(300L)
        mainClock.advanceTimeByFrame()
        runOnIdle { animate = false }
        mainClock.advanceTimeByFrame()
        // The tickers take the new argument once the frame is applied (#228). Here they share the
        // caller's composition, so they stop one frame later. In the app each ticker runs in its own
        // window's composition, which sees the change at the same time as before.
        mainClock.advanceTimeByFrame()
        val paused = sessions.live.loopMillis(loopId, periodMs)
        mainClock.advanceTimeBy(500L)
        mainClock.advanceTimeByFrame()
        assertEquals(paused, sessions.live.loopMillis(loopId, periodMs), "Paused loops must not move")
    }

    private fun ComposeUiTest.assertEveryConsumerAdvances(sessions: PresentSessions) {
        mainClock.advanceTimeByFrame()
        val before = sessions.all.map { it.loopMillis(loopId, periodMs) }
        mainClock.advanceTimeBy(500L)
        mainClock.advanceTimeByFrame()
        val after = sessions.all.map { it.loopMillis(loopId, periodMs) }
        val names = listOf("stage (Story and Present)", "Presenter current", "Presenter next")
        for (i in names.indices) {
            val advanced = after[i] - before[i]
            assertTrue(advanced in 400L..700L, "${names[i]} loop must advance about 500 ms, advanced $advanced ms")
        }
    }

    /** The three Present sessions that the app builds in `rememberMainRenderPipelines`. */
    private class PresentSessions(store: DeckDocumentStore, clock: FreeLoopClock) {
        val live = RenderSession.forPresent(store, freeClockMillis = { clock.millis.longValue })
        val presenterCurrent = RenderSession.forPresent(store, freeClockMillis = { clock.millis.longValue }).also {
            it.clipMirrorSource = live
            it.playsHeldLoops = false
        }
        val presenterNext = RenderSession.forPresent(store, freeClockMillis = { clock.millis.longValue }).also {
            it.playsHeldLoops = false
        }
        val all = listOf(live, presenterCurrent, presenterNext)
    }
}
