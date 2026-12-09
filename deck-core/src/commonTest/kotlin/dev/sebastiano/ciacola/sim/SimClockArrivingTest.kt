package dev.sebastiano.ciacola.sim

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A simulation starts when its node appears and then runs at 1x real time, with no fast-forward
 * and no catch-up, across a cross-slide arrival, the slide's first rest and its next beat:
 *
 * - shown with its slide (no `enter` build), it appears when the transition into the slide starts
 *   and runs through the arrival;
 * - entering on beat 0, it appears when the arrival has landed on the slide's first beat;
 * - entering on a later beat, it appears when the step into that beat starts.
 *
 * Each case runs in Live mode with and without the Timeline's timings, and in Playhead mode.
 */
class SimClockArrivingTest {

    private fun clock() = SimClock(beatMs = 2000.0, stillMs = 1000.0)

    /** One frame of the run: the segment and its time, and wall time since the arrival started. */
    private data class Frame(val segment: SimSegment, val t: Float, val effMs: Float, val wallMs: Double)

    /**
     * The destination slide on the Timeline, in slide milliseconds: the 680 ms arrival before beat 0
     * (slide time -680 to 0), no entrance, a 2000 ms hold on beat 0, a 400 ms step and a hold on beat 1.
     */
    private fun timing(slideMs: Double) = PlayheadSlideTiming(
        slideMs = slideMs,
        segmentStartsMs = listOf(0.0, HOLD_MS),
        restEntriesMs = listOf(0.0, HOLD_MS + STEP_MS),
        arrivalMs = ARRIVAL_MS,
    )

    /** Frames from the start of the arrival through beat 0's hold, the step to beat 1 and a hold there. */
    private fun frames(startWallMs: Double = 0.0): List<Frame> {
        val out = ArrayList<Frame>()
        var w = 0.0
        while (w < ARRIVAL_MS + HOLD_MS + STEP_MS + 800.0) {
            val slideMs = w - ARRIVAL_MS
            out += when {
                slideMs < 0.0 -> Frame(SimSegment.Arriving, w.toFloat(), ARRIVAL_MS.toFloat(), startWallMs + w)
                slideMs < HOLD_MS -> Frame(SimSegment.Rest(0), 0f, 0f, startWallMs + w)
                slideMs < HOLD_MS + STEP_MS -> Frame(SimSegment.Beat(0), (slideMs - HOLD_MS).toFloat(), STEP_MS.toFloat(), startWallMs + w)
                else -> Frame(SimSegment.Rest(1), 0f, 0f, startWallMs + w)
            }
            w += FRAME
        }
        return out
    }

    private enum class Run { LiveWithTimeline, LiveWithoutTimeline, Playhead }

    /** Plays [frames] on [clock] and returns, per frame, the time since the node appeared. */
    private fun SimClock.play(frames: List<Frame>, run: Run, appearance: SimAppearance, startWallMs: Double = 0.0): List<Double> =
        frames.map { f ->
            val slideMs = f.wallMs - startWallMs - ARRIVAL_MS
            val sim = when (run) {
                Run.LiveWithTimeline -> update(f.segment, f.t, f.effMs, f.wallMs, SimClockMode.Live, timing(slideMs))
                Run.LiveWithoutTimeline -> update(f.segment, f.t, f.effMs, f.wallMs, SimClockMode.Live)
                Run.Playhead -> update(f.segment, f.t, f.effMs, null, SimClockMode.Playhead, timing(slideMs))
            }
            appearance.localMs(this, sim)
        }

    /** Checks every frame against [expected] (from wall time since the arrival started), within one frame. */
    private fun assertRunsAt1x(frames: List<Frame>, local: List<Double>, label: String, startWallMs: Double = 0.0, expected: (Double) -> Double) {
        frames.zip(local).forEachIndexed { i, (f, ms) ->
            val want = expected(f.wallMs - startWallMs)
            assertTrue(
                abs(ms - want) <= FRAME + 1.0,
                "$label: frame $i (${f.segment} t=${f.t}) shows $ms ms since the node appeared, expected $want",
            )
        }
        // No snap anywhere, the handover to beat 0 included: a frame never moves more than about a frame.
        local.zipWithNext().forEachIndexed { i, (a, b) ->
            assertTrue(b - a in -1.0..2 * FRAME + 1.0, "$label: frame ${i + 1} (${frames[i + 1].segment}) jumped from $a to $b")
        }
    }

    @Test
    fun aSystemShownWithItsSlideRunsAt1xThroughTheArrivalAndOn() {
        for (run in Run.entries) {
            val c = clock()
            val frames = frames()
            val local = c.play(frames, run, SimAppearance.SLIDE_START)
            assertRunsAt1x(frames, local, "with slide, $run") { wall -> wall }
        }
    }

    @Test
    fun aSystemEnteringOnBeat0WaitsForTheArrivalThenRunsAt1x() {
        for (run in Run.entries) {
            val c = clock()
            val frames = frames()
            val local = c.play(frames, run, SimAppearance(beat = 0, delayMs = 0))
            assertRunsAt1x(frames, local, "after the transition, $run") { wall -> (wall - ARRIVAL_MS).coerceAtLeast(0.0) }
        }
    }

    @Test
    fun aSystemEnteringOnItsBeatStartsWithThatBeatThenRunsAt1x() {
        for (run in Run.entries) {
            val c = clock()
            val frames = frames()
            val local = c.play(frames, run, SimAppearance(beat = 1, delayMs = 0))
            assertRunsAt1x(frames, local, "with beat 1, $run") { wall -> (wall - ARRIVAL_MS - HOLD_MS).coerceAtLeast(0.0) }
        }
    }

    @Test
    fun scrubbingMapsTimelineTimeToSimulationTimeAt1x() {
        val c = clock()
        val shown = SimAppearance.SLIDE_START
        fun at(segment: SimSegment, t: Float, effMs: Float, slideMs: Double) =
            shown.localMs(c, c.update(segment, t, effMs, null, SimClockMode.Playhead, timing(slideMs)))
        // Into the middle of the arrival, back to its start, past it and back into it.
        assertEquals(340.0, at(SimSegment.Arriving, 340f, 680f, -340.0), 1e-6)
        assertEquals(0.0, at(SimSegment.Arriving, 0f, 680f, -680.0), 1e-6)
        assertEquals(680.0 + 1200.0, at(SimSegment.Rest(0), 0f, 0f, 1200.0), 1e-6)
        assertEquals(600.0, at(SimSegment.Arriving, 600f, 680f, -80.0), 1e-6)
        // The playhead rests mid-arrival: the live clock lands there and runs on at 1x.
        val live1 = shown.localMs(c, c.update(SimSegment.Arriving, 340f, 680f, 9000.0, SimClockMode.Live, timing(-340.0)))
        val live2 = shown.localMs(c, c.update(SimSegment.Arriving, 340f + 16f, 680f, 9016.0, SimClockMode.Live, timing(-324.0)))
        assertEquals(340.0, live1, 1e-6)
        assertEquals(356.0, live2, 1e-6)
    }

    @Test
    fun steppingBackOutOfTheSlideAndForwardAgainRunsTheSecondArrivalAt1x() {
        for (run in listOf(Run.LiveWithTimeline, Run.LiveWithoutTimeline)) {
            val c = clock()
            val first = frames().takeWhile { it.segment != SimSegment.Beat(0) }
            c.play(first, run, SimAppearance.SLIDE_START)
            // Back to the previous slide: the arrival plays backward. Its last frame drawn here is
            // not exactly at t 0, and the slide then leaves the stage.
            var now = first.last().wallMs + FRAME
            var t = ARRIVAL_MS
            while (t >= 30.0) {
                val timed = if (run == Run.LiveWithTimeline) timing(t - ARRIVAL_MS) else null
                c.update(SimSegment.Arriving, t.toFloat(), ARRIVAL_MS.toFloat(), now, SimClockMode.Live, timed)
                now += FRAME
                t -= FRAME
            }
            // Forward again a while later.
            val start = now + 1500.0
            val again = frames(startWallMs = start)
            val local = c.play(again, run, SimAppearance.SLIDE_START, startWallMs = start)
            assertRunsAt1x(again, local, "forward again, $run", startWallMs = start) { wall -> wall }
        }
    }

    @Test
    fun aSlideShownBeforeRunsAt1xWhenItArrivesAgain() {
        for (run in listOf(Run.LiveWithTimeline, Run.LiveWithoutTimeline)) {
            val c = clock()
            val first = frames()
            c.play(first, run, SimAppearance.SLIDE_START)
            // It leaves forward to the next slide...
            var now = first.last().wallMs + FRAME
            var t = 0.0
            while (t <= ARRIVAL_MS) {
                val timed = if (run == Run.LiveWithTimeline) timing(HOLD_MS + STEP_MS + 800.0 + t) else null
                c.update(SimSegment.Leaving(1), t.toFloat(), ARRIVAL_MS.toFloat(), now, SimClockMode.Live, timed)
                now += FRAME
                t += FRAME
            }
            // ... and the deck later comes back to it from the slide before it.
            val start = now + 10_000.0
            val again = frames(startWallMs = start)
            val local = c.play(again, run, SimAppearance.SLIDE_START, startWallMs = start)
            assertRunsAt1x(again, local, "second visit, $run", startWallMs = start) { wall -> wall }
        }
    }

    @Test
    fun steppingBackOutOfTheSlideRewindsToTheStartOfTheArrival() {
        val c = clock()
        val shown = SimAppearance.SLIDE_START
        val first = frames().takeWhile { it.segment != SimSegment.Beat(0) }
        val rested = c.play(first, Run.LiveWithoutTimeline, shown).last()
        val now = first.last().wallMs + FRAME
        // Played backward, the arrival takes the slide out again and rewinds it to the moment it appeared.
        val atEnd = shown.localMs(c, c.update(SimSegment.Arriving, 680f, 680f, now, SimClockMode.Live))
        assertEquals(rested, atEnd, FRAME + 1.0)
        val halfway = shown.localMs(c, c.update(SimSegment.Arriving, 340f, 680f, now + 340.0, SimClockMode.Live))
        assertEquals(rested / 2, halfway, FRAME + 1.0)
        assertEquals(0.0, shown.localMs(c, c.update(SimSegment.Arriving, 0f, 680f, now + 680.0, SimClockMode.Live)), 1e-6)
    }

    @Test
    fun anArrivalReversedMidFlightCarriesOnFromWhereItIs() {
        val c = clock()
        val shown = SimAppearance.SLIDE_START
        val first = frames().takeWhile { it.segment != SimSegment.Beat(0) }
        c.play(first, Run.LiveWithoutTimeline, shown)
        var now = first.last().wallMs + FRAME
        // Step back: the arrival plays backward, rewinding the simulation...
        var last = shown.localMs(c, c.update(SimSegment.Arriving, 680f, 680f, now, SimClockMode.Live))
        var t = 680.0
        while (t > 340.0) {
            t -= FRAME
            now += FRAME
            val ms = shown.localMs(c, c.update(SimSegment.Arriving, t.toFloat(), 680f, now, SimClockMode.Live))
            assertTrue(ms <= last + 1e-6, "the rewind moved forward from $last to $ms at t=$t")
            last = ms
        }
        // ... then reverses forward halfway, and back again: each frame carries on from the last.
        repeat(10) {
            t += FRAME
            now += FRAME
            val ms = shown.localMs(c, c.update(SimSegment.Arriving, t.toFloat(), 680f, now, SimClockMode.Live))
            assertEquals(last + FRAME, ms, 1.0, "reversed forward at t=$t")
            last = ms
        }
        repeat(5) {
            t -= FRAME
            now += FRAME
            val ms = shown.localMs(c, c.update(SimSegment.Arriving, t.toFloat(), 680f, now, SimClockMode.Live))
            assertTrue(ms <= last + 1e-6 && last - ms < 4 * FRAME, "reversed backward again at t=$t: $last to $ms")
            last = ms
        }
        // Forward once more, through the hand-over to beat 0: no snap.
        while (t < 680.0) {
            t = (t + FRAME).coerceAtMost(680.0)
            now += FRAME
            val ms = shown.localMs(c, c.update(SimSegment.Arriving, t.toFloat(), 680f, now, SimClockMode.Live))
            assertTrue(ms - last in -1e-6..FRAME + 1.0, "forward at t=$t: $last to $ms")
            last = ms
        }
        now += FRAME
        val rested = shown.localMs(c, c.update(SimSegment.Rest(0), 0f, 0f, now, SimClockMode.Live))
        assertTrue(rested - last in -1e-6..FRAME + 1.0, "hand-over to beat 0: $last to $rested")
    }

    @Test
    fun aSlideNeverEnteredThroughItsArrivalRewindsWithoutAJumpWhenPlayedBackward() {
        // A backward export starts on the slide's last beat: the clock has never seen the arrival.
        val c = clock()
        val shown = SimAppearance.SLIDE_START
        var now = 0.0
        var held = 0.0
        while (now < 1500.0) {
            held = shown.localMs(c, c.update(SimSegment.Rest(1), 0f, 0f, now, SimClockMode.Live))
            now += FRAME
        }
        // The first backward frame of the arrival must not move the node's time forward.
        val first = shown.localMs(c, c.update(SimSegment.Arriving, 680f, 680f, now, SimClockMode.Live))
        assertTrue(first <= held + FRAME + 1.0, "the first backward frame jumped from $held to $first")
        var last = first
        var t = 680.0 - FRAME
        while (t >= 0.0) {
            now += FRAME
            val ms = shown.localMs(c, c.update(SimSegment.Arriving, t.toFloat(), 680f, now, SimClockMode.Live))
            assertTrue(ms <= last + 1e-6, "the rewind moved forward from $last to $ms at t=$t")
            last = ms
            t -= FRAME
        }
    }

    private companion object {
        const val ARRIVAL_MS = 680.0
        const val HOLD_MS = 2000.0
        const val STEP_MS = 400.0
        const val FRAME = 1000.0 / 60.0
    }
}
