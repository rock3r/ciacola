package dev.sebastiano.ciacola.sim

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** [SimClockMode.Playhead]: Timeline scrubbing shows the simulation at the playhead's own time. */
class SimClockPlayheadTest {

    private fun clock() = SimClock(beatMs = 2000.0, stillMs = 1000.0)

    private fun fountain() = SimConfig(
        seed = 11,
        maxParticles = 500,
        lifespanSec = 2f,
        gravityY = 300f,
        emitters = listOf(
            EmitterConfig(shape = EmitterShape.Point(200f, 300f), rate = 120f, speed = 250f, directionDeg = -90f, spreadDeg = 30f),
        ),
    )

    /** Particle positions, for comparing two states. */
    private fun SimState.positions(): List<Float> =
        (0 until particles.count).flatMap { listOf(particles.x[it], particles.y[it]) }

    @Test
    fun aRestFollowsThePlayheadIntoTheBeat() {
        val c = clock()
        assertEquals(2000.0 + 200.0, c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Playhead, playheadHoldMs = 200.0))
        assertEquals(2000.0 + 900.0, c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Playhead, playheadHoldMs = 900.0))
        // Backward in the same rest lands on the same time again.
        assertEquals(2000.0 + 200.0, c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Playhead, playheadHoldMs = 200.0))
        assertEquals(1, c.scheduledThroughBeat)
    }

    @Test
    fun withoutAPlayheadTimeARestShowsTheStillPoint() {
        val c = clock()
        assertEquals(2000.0 + 1000.0, c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Playhead))
        // Canonical (stills, PDF, reduced motion) ignores the playhead time.
        assertEquals(2000.0 + 1000.0, c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Canonical, playheadHoldMs = 200.0))
    }

    @Test
    fun aLeavingSlideKeepsRunningThroughTheTransition() {
        val c = clock()
        val endOfHold = c.update(SimSegment.Rest(2), 0f, 0f, null, SimClockMode.Playhead, playheadHoldMs = 1500.0)
        val intoTransition = c.update(SimSegment.Leaving(2), 100f, 400f, null, SimClockMode.Playhead, playheadHoldMs = 1600.0)
        assertEquals(endOfHold + 100.0, intoTransition)
    }

    @Test
    fun liveTimeContinuesFromThePlayheadFrameOnceThePlayheadRests() {
        val c = clock()
        val scrubbed = c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Playhead, playheadHoldMs = 700.0)
        // The first live frame has no frame time yet, then real time elapses from the scrubbed frame.
        assertEquals(scrubbed, c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Live))
        c.update(SimSegment.Rest(1), 0f, 0f, 1000.0, SimClockMode.Live)
        assertEquals(scrubbed + 100.0, c.update(SimSegment.Rest(1), 0f, 0f, 1100.0, SimClockMode.Live), 0.001)
    }

    @Test
    fun twoPlayheadTimesInOneBeatShowDifferentStatesAndOneTimeAlwaysTheSameState() {
        val c = clock()
        val sim = ParticleSimulation(fountain())
        fun stateAt(holdMs: Double): List<Float> =
            sim.stateAtMs(c.update(SimSegment.Rest(0), 0f, 0f, null, SimClockMode.Playhead, playheadHoldMs = holdMs)).positions()

        val early = stateAt(300.0)
        val late = stateAt(1200.0)
        assertTrue(early.isNotEmpty() && late.isNotEmpty())
        assertNotEquals(early, late, "two playhead times in one beat show different particles")
        // Seeking back, and from a fresh simulation, lands on the same particles.
        assertEquals(early, stateAt(300.0))
        assertEquals(late, stateAt(1200.0))
        val fresh = ParticleSimulation(fountain())
        val again = fresh.stateAtMs(clock().update(SimSegment.Rest(0), 0f, 0f, null, SimClockMode.Playhead, playheadHoldMs = 300.0)).positions()
        assertEquals(early, again)
    }
    @Test
    fun liveTimingsRecordedBeforeAScrubDoNotComeBackWhenThePlayheadRests() {
        val c = clock()
        // Rest on beat 0 for 10 s live, then step to beat 1: beat 1 starts at about 10 s.
        var now = 0.0
        while (now <= 10_000.0) {
            c.update(SimSegment.Rest(0), 0f, 0f, now, SimClockMode.Live)
            now += 16.0
        }
        c.update(SimSegment.Beat(0), 0f, 400f, now, SimClockMode.Live)
        c.update(SimSegment.Beat(0), 400f, 400f, now + 400.0, SimClockMode.Live)
        c.update(SimSegment.Rest(1), 0f, 0f, now + 416.0, SimClockMode.Live)
        assertTrue(c.segmentStartMs(1) > 9_000.0)

        val scrubbed = c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Playhead, playheadHoldMs = 500.0)
        assertEquals(2000.0 + 500.0, scrubbed)
        c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Live)
        // Beat 1's builds stay where the scrub placed them, next to the scrubbed simulation time.
        assertEquals(2000.0, c.segmentStartMs(1))
        assertEquals(2000.0, c.restEntryMs(1))
    }
}
