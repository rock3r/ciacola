package dev.sebastiano.ciacola.sim

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SimClockTest {

    private class Driver(val clock: SimClock = SimClock(beatMs = 2000.0, stillMs = 1000.0)) {
        var now = 0.0

        fun rest(beat: Int, forMs: Double, mode: SimClockMode = SimClockMode.Live): Double {
            var sim = clock.update(SimSegment.Rest(beat), 0f, 0f, now, mode)
            var elapsed = 0.0
            while (elapsed < forMs) {
                now += FRAME
                elapsed += FRAME
                sim = clock.update(SimSegment.Rest(beat), 0f, 0f, now, mode)
            }
            return sim
        }

        fun segment(segment: SimSegment, effMs: Float, backward: Boolean = false): Double {
            var t = if (backward) effMs else 0f
            var sim = 0.0
            while (if (backward) t >= 0f else t <= effMs) {
                sim = clock.update(segment, t, effMs, now, SimClockMode.Live)
                now += FRAME
                t += if (backward) -FRAME.toFloat() else FRAME.toFloat()
            }
            val end = if (backward) 0f else effMs
            return clock.update(segment, end, effMs, now, SimClockMode.Live).also { sim = it }
        }

        companion object {
            const val FRAME = 1000.0 / 60.0
        }
    }

    @Test
    fun forwardStepsContinueTheLiveSimulation() {
        val d = Driver()
        d.segment(SimSegment.Entrance, 500f)
        val atRest0 = d.rest(0, 3000.0)
        assertTrue(atRest0 in 3400.0..3600.0, "$atRest0")
        val segStart = d.clock.simMs
        d.segment(SimSegment.Beat(0), 400f)
        assertEquals(segStart, d.clock.segmentStartMs(1), 20.0)
        assertEquals(1, d.clock.scheduledThroughBeat)
        val atRest1 = d.rest(1, 100.0)
        assertTrue(atRest1 > segStart + 400.0)
    }

    @Test
    fun aCancelledStepResumesFromWhereTheStepBegan() {
        val d = Driver()
        d.segment(SimSegment.Entrance, 500f)
        val stepStart = d.rest(0, 3000.0)
        // The step into beat 1 starts, runs a few frames, snaps back to beat 0's rest...
        d.clock.update(SimSegment.Beat(0), 0f, 400f, d.now, SimClockMode.Live)
        d.clock.update(SimSegment.Beat(0), 97f, 400f, d.now + 97.0, SimClockMode.Live)
        val snapped = d.clock.update(SimSegment.Rest(0), 0f, 0f, d.now + 97.0, SimClockMode.Live)
        // ...and lands where the step began, not on beat 0's first arrival long before.
        assertEquals(stepStart, snapped, 1e-9)
        assertTrue(snapped > d.clock.restEntryMs(0) + 2000.0)
        // Starting the step again continues from there.
        val restarted = d.clock.update(SimSegment.Beat(0), 0f, 400f, d.now + 120.0, SimClockMode.Live)
        assertEquals(stepStart, restarted, 1e-9)
    }

    @Test
    fun aCancelledStepToTheNextSlideKeepsTheLiveTime() {
        val d = Driver()
        d.segment(SimSegment.Entrance, 500f)
        val rested = d.rest(0, 3000.0)
        val leaving = d.clock.update(SimSegment.Leaving(0), 0f, 600f, d.now + 50.0, SimClockMode.Live)
        assertEquals(rested + 50.0, leaving, 1e-9)
        // Snapping back to the rest keeps the time instead of rewinding to beat 0's first arrival.
        val snapped = d.clock.update(SimSegment.Rest(0), 0f, 0f, d.now + 50.0, SimClockMode.Live)
        assertEquals(leaving, snapped, 1e-9)
    }

    @Test
    fun zeroDurationBeatChangesKeepTheLiveTime() {
        val d = Driver()
        d.segment(SimSegment.Entrance, 500f)
        val rested = d.rest(0, 5000.0)
        // A beat with only sim builds has no transition: the next frame is already beat 1's rest.
        val entry1 = d.clock.update(SimSegment.Rest(1), 0f, 0f, d.now, SimClockMode.Live)
        assertEquals(rested, entry1, 1e-9)
        assertEquals(entry1, d.clock.segmentStartMs(1), 1e-9)
        d.rest(1, 3000.0)
        // Stepping straight back lands on the state beat 0 was first entered with.
        val back = d.clock.update(SimSegment.Rest(0), 0f, 0f, d.now, SimClockMode.Live)
        assertEquals(d.clock.restEntryMs(0), back, 1e-9)
        assertTrue(back < entry1)
    }

    @Test
    fun aFrameWithoutFreshTimeResetsTheElapsedAnchor() {
        val d = Driver()
        d.segment(SimSegment.Entrance, 500f)
        val rested = d.rest(0, 1000.0)
        // Ticking stops (paused loops) and resumes much later: the first draw has no fresh time.
        val resumed = d.clock.update(SimSegment.Rest(0), 0f, 0f, null, SimClockMode.Live)
        assertEquals(rested, resumed, 1e-9)
        val first = d.clock.update(SimSegment.Rest(0), 0f, 0f, d.now + 60_000.0, SimClockMode.Live)
        assertEquals(rested, first, 1e-9)
        val next = d.clock.update(SimSegment.Rest(0), 0f, 0f, d.now + 60_016.0, SimClockMode.Live)
        assertEquals(rested + 16.0, next, 1e-9)
    }

    @Test
    fun steppingBackRewindsToTheBeatEntryState() {
        val d = Driver()
        d.segment(SimSegment.Entrance, 500f)
        d.rest(0, 1000.0)
        val entry0 = d.clock.restEntryMs(0)
        d.segment(SimSegment.Beat(0), 400f)
        val entry1 = d.clock.restEntryMs(1)
        d.rest(1, 5000.0)
        assertTrue(d.clock.simMs > entry1 + 4900.0)

        // Backward segment: simulation time falls monotonically to beat 0's entry.
        val clock = d.clock
        var previous = clock.simMs
        var t = 400f
        while (t >= 0f) {
            val sim = clock.update(SimSegment.Beat(0), t, 400f, d.now, SimClockMode.Live)
            assertTrue(sim <= previous + 1e-9, "rewind went forward: $sim > $previous")
            previous = sim
            d.now += Driver.FRAME
            t -= 16f
        }
        clock.update(SimSegment.Beat(0), 0f, 400f, d.now, SimClockMode.Live)
        assertEquals(entry0, clock.simMs, 1e-9)
        assertEquals(entry0, clock.update(SimSegment.Rest(0), 0f, 0f, d.now, SimClockMode.Live), 1e-9)
        // Beat 1 builds stay scheduled while rewinding, and drop once beat 0 is reached.
        assertEquals(0, clock.scheduledThroughBeat)

        // Resting on beat 0 again replays the same times.
        val replay = d.rest(0, 1000.0)
        assertEquals(entry0 + 1000.0, replay, 2 * Driver.FRAME)
    }

    @Test
    fun jumpsUseCanonicalTimesAfterTheLastRecordedBeat() {
        val d = Driver()
        d.segment(SimSegment.Entrance, 500f)
        d.rest(0, 10_000.0)
        val entry0 = d.clock.restEntryMs(0)
        // Jump straight to beat 3.
        val sim = d.clock.update(SimSegment.Rest(3), 0f, 0f, d.now, SimClockMode.Live)
        assertEquals(entry0 + 3 * 2000.0, sim, 1e-9)
        assertTrue(d.clock.segmentStartMs(3) > entry0)
    }

    @Test
    fun canonicalModeIsAPureFunctionOfTheSegment() {
        val a = SimClock(beatMs = 2000.0, stillMs = 1000.0)
        val b = SimClock(beatMs = 2000.0, stillMs = 1000.0)
        b.update(SimSegment.Rest(1), 0f, 0f, 99.0, SimClockMode.Canonical)
        for (segment in listOf(SimSegment.Rest(2), SimSegment.Beat(1), SimSegment.Entrance, SimSegment.AtStart)) {
            assertEquals(
                a.update(segment, 120f, 400f, 0.0, SimClockMode.Canonical),
                b.update(segment, 120f, 400f, 12345.0, SimClockMode.Canonical),
            )
        }
        assertEquals(2 * 2000.0 + 1000.0, a.update(SimSegment.Rest(2), 0f, 0f, 0.0, SimClockMode.Canonical))
    }

    @Test
    fun canonicalModeIgnoresRecordedLiveTimings() {
        val fresh = SimClock(beatMs = 2000.0, stillMs = 1000.0)
        val d = Driver()
        d.segment(SimSegment.Entrance, 500f)
        d.rest(0, 7000.0)
        d.segment(SimSegment.Beat(0), 400f)
        d.rest(1, 5000.0)
        for (segment in listOf(SimSegment.Rest(1), SimSegment.Beat(1), SimSegment.Leaving(3))) {
            assertEquals(
                fresh.update(segment, 120f, 400f, 0.0, SimClockMode.Canonical),
                d.clock.update(segment, 120f, 400f, d.now, SimClockMode.Canonical),
            )
            assertEquals(fresh.segmentStartMs(2), d.clock.segmentStartMs(2))
        }
        // Back to live, the recorded history is still there.
        assertTrue(d.clock.update(SimSegment.Rest(1), 0f, 0f, d.now, SimClockMode.Live) > 7000.0)
    }

    @Test
    fun pausedRestsDoNotAdvance() {
        val d = Driver()
        d.segment(SimSegment.Entrance, 500f)
        val before = d.rest(0, 0.0)
        val after = d.rest(0, 2000.0, SimClockMode.Paused)
        assertEquals(before, after, 1e-9)
    }

    @Test
    fun beatEventsResolveAgainstRecordedTimings() {
        val d = Driver()
        val events = listOf(
            BeatSimEvent(beat = 0) { SimEvent.EmitterSwitch(it, 0, true) },
            BeatSimEvent(beat = 1, delayMs = 250) { SimEvent.Burst(it, 0, 50) },
        )
        d.segment(SimSegment.Entrance, 500f)
        d.rest(0, 2000.0)
        assertEquals(1, SimScript.schedule(events, d.clock, 0.0).events.size)
        d.segment(SimSegment.Beat(0), 400f)
        val schedule = SimScript.schedule(events, d.clock, 0.0)
        assertEquals(2, schedule.events.size)
        val burst = schedule.events[1] as SimEvent.Burst
        assertEquals(SimTime.ticksAt(d.clock.segmentStartMs(1) + 250.0), burst.tick)
    }

    @Test
    fun liveClockWithSimulationReplaysTheBeatEntryStateExactly() {
        val config = SimConfig(
            seed = 3,
            lifespanSec = 3f,
            gravityY = 300f,
            emitters = listOf(EmitterConfig(EmitterShape.Point(0f, 0f), rate = 200f, speed = 300f, spreadDeg = 90f)),
        )
        val events = listOf(BeatSimEvent(beat = 1) { SimEvent.Burst(it, 0, 300) })
        val d = Driver()
        val sim = ParticleSimulation(config)
        fun show(): Long {
            sim.schedule = SimScript.schedule(events, d.clock, config.preRollMs)
            return sim.stateAtMs(d.clock.simMs).contentHash()
        }
        d.segment(SimSegment.Entrance, 500f)
        d.rest(0, 0.0)
        val atEntry0 = show()
        d.rest(0, 1500.0)
        show()
        d.segment(SimSegment.Beat(0), 400f)
        d.rest(1, 3000.0)
        show()
        d.segment(SimSegment.Beat(0), 400f, backward = true)
        d.rest(0, 0.0)
        assertEquals(atEntry0, show())
    }

    @Test
    fun comingBackToASlideThatLeftTheStageLandsOnTheBeatEntryState() {
        val d = Driver()
        d.segment(SimSegment.Entrance, 500f)
        d.rest(0, 1000.0)
        d.segment(SimSegment.Beat(0), 400f)
        d.rest(1, 5000.0)
        // The beat was reached after the entrance, the first rest and the step.
        val entry1 = d.clock.restEntryMs(1)
        assertEquals(500.0 + 1000.0 + 400.0, entry1, 2 * Driver.FRAME)
        d.segment(SimSegment.Leaving(1), 600f)
        d.clock.leaveStage()
        assertEquals(entry1, d.clock.update(SimSegment.Rest(1), 0f, 0f, d.now, SimClockMode.Live), 1e-9)
        assertEquals(1, d.clock.scheduledThroughBeat)
        assertEquals(entry1 + 1000.0, d.rest(1, 1000.0), 2 * Driver.FRAME)
    }
}
