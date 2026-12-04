package dev.sebastiano.ciacola.sim

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A reprise slide on the Timeline. It shows its hub settled on the hub's last beat (beat 2 here),
 * so its simulation runs as resting on that beat, on the reprise's own Timeline time.
 */
class SimClockRepriseTest {

    private val settledBeat = 2

    private fun clock() = SimClock(beatMs = 2000.0, stillMs = 1000.0)

    /**
     * The reprise's own timing, in reprise milliseconds: a 500 ms arrival before it (negative time),
     * a 300 ms entrance, then a hold on its single beat until 2000 ms, then it leaves.
     */
    private fun ownTiming(slideMs: Double) = PlayheadSlideTiming(
        slideMs = slideMs,
        segmentStartsMs = listOf(0.0),
        restEntriesMs = listOf(300.0),
    )

    /** What the particles view passes the clock at reprise time [slideMs]: every segment but Leaving rests on the settled beat. */
    private fun segmentAt(slideMs: Double): Triple<SimSegment, Float, Float> = when {
        slideMs < 2000.0 -> Triple(SimSegment.Rest(settledBeat), 0f, 0f)
        else -> Triple(SimSegment.Leaving(settledBeat), (slideMs - 2000.0).toFloat(), 600f)
    }

    private fun SimClock.repriseAt(slideMs: Double, mode: SimClockMode = SimClockMode.Playhead, nowMs: Double? = null): Double {
        val (segment, t, effMs) = segmentAt(slideMs)
        return update(segment, t, effMs, nowMs, mode, settledPlayheadTiming(ownTiming(slideMs), settledBeat))
    }

    /** Where a reprise shown live (no Timeline) starts: its hub's last beat entry. */
    private fun liveStart(): Double = clock().update(SimSegment.Rest(settledBeat), 0f, 0f, null, SimClockMode.Live)

    @Test
    fun aRepriseScrubbedOntoShowsItsHubSettledOnTheLastBeat() {
        val c = clock()
        val onArrival = c.repriseAt(0.0)
        assertEquals(liveStart(), onArrival, "a scrubbed reprise starts where a live one does")
        assertEquals(4000.0, onArrival)
        // Every hub beat's builds are in the schedule, at the hub's canonical times.
        assertEquals(settledBeat, c.scheduledThroughBeat)
        assertEquals(2000.0, c.segmentStartMs(1))
        assertEquals(4000.0, c.segmentStartMs(2))
        // The reprise's own time then runs on from the settled moment.
        assertEquals(4900.0, c.repriseAt(900.0))
    }

    @Test
    fun theRepriseHoldsItsSettledStateWhileItArrives() {
        val c = clock()
        assertEquals(4000.0, c.repriseAt(-500.0))
        assertEquals(4000.0, c.repriseAt(-1.0))
        assertEquals(4000.0, c.repriseAt(0.0))
    }

    @Test
    fun scrubbingOntoAcrossAndOffTheRepriseNeverJumpsBack() {
        val c = clock()
        var previous = c.repriseAt(-500.0)
        var ms = -475.0
        while (ms <= 2600.0) {
            val now = c.repriseAt(ms)
            val step = now - previous
            assertTrue(step in 0.0..25.0 + 1e-6, "at $ms ms (${segmentAt(ms).first}) the simulation moved by $step ms")
            previous = now
            ms += 25.0
        }
        // Leaving runs on from the hold.
        assertEquals(c.repriseAt(1999.0) + 101.0, c.repriseAt(2100.0), 1e-6)
    }

    @Test
    fun oneRepriseTimeAlwaysShowsTheSameState() {
        val config = SimConfig(
            seed = 3,
            maxParticles = 400,
            lifespanSec = 2f,
            emitters = listOf(EmitterConfig(shape = EmitterShape.Point(100f, 100f), rate = 80f, speed = 120f, spreadDeg = 360f)),
        )
        val c = clock()
        val sim = ParticleSimulation(config)
        fun stateAt(slideMs: Double) = sim.stateAtMs(c.repriseAt(slideMs)).particles.count
        val at = stateAt(700.0)
        stateAt(1800.0)
        stateAt(-200.0)
        assertEquals(at, stateAt(700.0), "seeking back lands on the same state")
        assertEquals(at, ParticleSimulation(config).stateAtMs(clock().repriseAt(700.0)).particles.count, "a fresh clock agrees")
    }

    @Test
    fun aRestingPlayheadRunsTheRepriseLiveFromThePlayheadFrame() {
        val c = clock()
        // A seek lands on the reprise while the playhead rests (Live with a timing): it seeds there.
        assertEquals(4600.0, c.repriseAt(600.0, SimClockMode.Live))
        c.repriseAt(600.0, SimClockMode.Live, nowMs = 1000.0)
        assertEquals(4700.0, c.repriseAt(600.0, SimClockMode.Live, nowMs = 1100.0), 1e-6)
        assertEquals(4000.0, c.segmentStartMs(2))
    }

    @Test
    fun theSettledTimingKeepsTheHubBeatsCanonical() {
        val timing = clock().settledPlayheadTiming(ownTiming(250.0), settledBeat)
        assertEquals(listOf(0.0, 2000.0, 4000.0), timing.segmentStartsMs)
        assertEquals(listOf(0.0, 2000.0, 4000.0), timing.restEntriesMs)
        assertEquals(4250.0, timing.slideMs)
        // A hub with a single beat settles at its start.
        assertEquals(250.0, clock().settledPlayheadTiming(ownTiming(250.0), 0).slideMs)
    }
}
