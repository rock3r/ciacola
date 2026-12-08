package dev.sebastiano.ciacola.sim

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** [SimClockMode.Playhead]: Timeline scrubbing runs the simulation on the Timeline's own time. */
class SimClockPlayheadTest {

    private fun clock() = SimClock(beatMs = 2000.0, stillMs = 1000.0)

    /**
     * One slide on the Timeline, in slide milliseconds: a 400 ms entrance, then a 1000 ms hold on
     * beat 0; a 400 ms step and a hold on beat 1; a 500 ms step and a hold on beat 2.
     */
    private fun timing(slideMs: Double) = PlayheadSlideTiming(
        slideMs = slideMs,
        segmentStartsMs = listOf(0.0, 1400.0, 2800.0),
        restEntriesMs = listOf(400.0, 1800.0, 3300.0),
    )

    /** Where the playhead is on that slide at [slideMs]: segment, `t` and `effMs`. */
    private fun segmentAt(slideMs: Double): Triple<SimSegment, Float, Float> = when {
        slideMs < 400.0 -> Triple(SimSegment.Entrance, slideMs.toFloat(), 400f)
        slideMs < 1400.0 -> Triple(SimSegment.Rest(0), 0f, 0f)
        slideMs < 1800.0 -> Triple(SimSegment.Beat(0), (slideMs - 1400.0).toFloat(), 400f)
        slideMs < 2800.0 -> Triple(SimSegment.Rest(1), 0f, 0f)
        slideMs < 3300.0 -> Triple(SimSegment.Beat(1), (slideMs - 2800.0).toFloat(), 500f)
        slideMs < 4300.0 -> Triple(SimSegment.Rest(2), 0f, 0f)
        else -> Triple(SimSegment.Leaving(2), (slideMs - 4300.0).toFloat(), 600f)
    }

    private fun SimClock.playheadAt(slideMs: Double): Double {
        val (segment, t, effMs) = segmentAt(slideMs)
        return update(segment, t, effMs, null, SimClockMode.Playhead, timing(slideMs))
    }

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
        assertEquals(2000.0, c.playheadAt(2000.0))
        assertEquals(2500.0, c.playheadAt(2500.0))
        // Backward in the same rest lands on the same time again.
        assertEquals(2000.0, c.playheadAt(2000.0))
        assertEquals(1, c.scheduledThroughBeat)
    }

    @Test
    fun adjacentPlayheadPositionsGiveAdjacentSimulationTimesAcrossEveryBeatBoundary() {
        val c = clock()
        var previous = c.playheadAt(0.0)
        var ms = 25.0
        while (ms <= 5000.0) {
            val now = c.playheadAt(ms)
            val step = now - previous
            assertTrue(step in 0.0..25.0 + 1e-6, "at $ms ms (${segmentAt(ms).first}) the simulation moved by $step ms")
            previous = now
            ms += 25.0
        }
        // The end of a step and the start of the hold that follows it are the same moment.
        val endOfStep = c.update(SimSegment.Beat(0), 400f, 400f, null, SimClockMode.Playhead, timing(1800.0))
        val startOfHold = c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Playhead, timing(1800.0))
        assertEquals(endOfStep, startOfHold)
    }

    @Test
    fun buildsAreScheduledWhereTheTimelineStartsEachStep() {
        val c = clock()
        val simMs = c.playheadAt(1600.0)
        assertEquals(1600.0, simMs)
        assertEquals(1, c.scheduledThroughBeat)
        assertEquals(1400.0, c.segmentStartMs(1))
        assertEquals(1800.0, c.restEntryMs(1))
        assertEquals(2800.0, c.segmentStartMs(2))
    }

    @Test
    fun withoutATimingARestShowsTheStillPoint() {
        val c = clock()
        assertEquals(2000.0 + 1000.0, c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Playhead))
        // Canonical (stills, PDF, reduced motion) ignores the playhead.
        assertEquals(2000.0 + 1000.0, c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Canonical, timing(2000.0)))
    }

    @Test
    fun aLeavingSlideKeepsRunningThroughTheTransition() {
        val c = clock()
        val endOfHold = c.playheadAt(4250.0)
        assertEquals(endOfHold + 150.0, c.playheadAt(4400.0))
    }

    @Test
    fun liveTimeContinuesFromThePlayheadFrameOnceThePlayheadRests() {
        val c = clock()
        val scrubbed = c.playheadAt(2300.0)
        // The first live frame has no frame time yet, then real time elapses from the scrubbed frame.
        assertEquals(scrubbed, c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Live))
        c.update(SimSegment.Rest(1), 0f, 0f, 1000.0, SimClockMode.Live)
        assertEquals(scrubbed + 100.0, c.update(SimSegment.Rest(1), 0f, 0f, 1100.0, SimClockMode.Live), 0.001)
        // The Timeline's timings stay in force: builds already shown stay where the scrub placed them.
        assertEquals(1400.0, c.segmentStartMs(1))
        assertEquals(1800.0, c.restEntryMs(1))
    }

    @Test
    fun twoPlayheadTimesInOneBeatShowDifferentStatesAndOneTimeAlwaysTheSameState() {
        val c = clock()
        val sim = ParticleSimulation(fountain())
        fun stateAt(slideMs: Double): List<Float> = sim.stateAtMs(c.playheadAt(slideMs)).positions()

        val early = stateAt(700.0)
        val late = stateAt(1300.0)
        assertTrue(early.isNotEmpty() && late.isNotEmpty())
        assertNotEquals(early, late, "two playhead times in one beat show different particles")
        // Seeking back, and from a fresh simulation, lands on the same particles.
        assertEquals(early, stateAt(700.0))
        assertEquals(late, stateAt(1300.0))
        val fresh = ParticleSimulation(fountain())
        val again = fresh.stateAtMs(clock().playheadAt(700.0)).positions()
        assertEquals(early, again)
    }

    /** Rests on beat 0 for 10 s live, then steps to beat 1, so beat 1 starts at about 10 s. */
    private fun SimClock.recordLongLiveRest() {
        var now = 0.0
        while (now <= 10_000.0) {
            update(SimSegment.Rest(0), 0f, 0f, now, SimClockMode.Live)
            now += 16.0
        }
        update(SimSegment.Beat(0), 0f, 400f, now, SimClockMode.Live)
        update(SimSegment.Beat(0), 400f, 400f, now + 400.0, SimClockMode.Live)
        update(SimSegment.Rest(1), 0f, 0f, now + 416.0, SimClockMode.Live)
        assertTrue(segmentStartMs(1) > 9_000.0)
    }

    @Test
    fun liveTimingsRecordedBeforeAScrubGiveWayToTheTimelines() {
        val c = clock()
        c.recordLongLiveRest()
        assertEquals(2300.0, c.playheadAt(2300.0))
        c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Live)
        // Beat 1's builds stay where the Timeline placed them, next to the scrubbed simulation time.
        assertEquals(1400.0, c.segmentStartMs(1))
        assertEquals(1800.0, c.restEntryMs(1))
    }

    @Test
    fun withoutATimingLiveTimingsRecordedBeforeAScrubDoNotComeBack() {
        val c = clock()
        c.recordLongLiveRest()
        val scrubbed = c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Playhead)
        assertEquals(2000.0 + 1000.0, scrubbed)
        c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Live)
        // The canonical timings that placed the playhead stay in force.
        assertEquals(2000.0, c.segmentStartMs(1))
        assertEquals(2000.0, c.restEntryMs(1))
    }
    @Test
    fun aSimulationThatAppearsAfterASeekLandsAtThePlayheadNotAtTheBeatStart() {
        // A fresh clock (its node only appears on beat 1) first sees the stage resting at 2300 ms,
        // after a ruler click from the slide start has already landed.
        val c = clock()
        assertEquals(2300.0, c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Live, timing(2300.0)))
        c.update(SimSegment.Rest(1), 0f, 0f, 1000.0, SimClockMode.Live, timing(2300.0))
        assertEquals(2400.0, c.update(SimSegment.Rest(1), 0f, 0f, 1100.0, SimClockMode.Live, timing(2300.0)), 0.001)
    }

    @Test
    fun aStepPlayedLiveCarriesOnInsteadOfRewindingToTheTimelinesTime() {
        val c = clock()
        // Resting on beat 0 for 10 s while the Timeline's playhead sits at 900 ms.
        var now = 0.0
        var sim = 0.0
        while (now <= 10_000.0) {
            sim = c.update(SimSegment.Rest(0), 0f, 0f, now, SimClockMode.Live, timing(900.0))
            now += 16.0
        }
        assertTrue(sim > 9_000.0)
        // The click to beat 1 plays the step: the simulation keeps its live time (nothing that already
        // happened, a burst or a landing, replays), even though the Timeline places the step at 1400 ms.
        val stepped = c.update(SimSegment.Beat(0), 0f, 400f, now, SimClockMode.Live, timing(1400.0))
        assertEquals(sim, stepped, 20.0)
        val rested = c.update(SimSegment.Rest(1), 0f, 0f, now + 416.0, SimClockMode.Live, timing(1800.0))
        assertTrue(rested >= stepped, "rest $rested after step $stepped")
    }

    @Test
    fun aSimulationThatAppearsWithAPlayedStepStartsAtThatStepNotAtThePlayhead() {
        // A node that enters on beat 1 first draws on the first frame of the step into beat 1, while the
        // Timeline's playhead still reports somewhere else on the slide.
        val c = clock()
        val first = c.update(SimSegment.Beat(0), 0f, 400f, 1000.0, SimClockMode.Live, timing(5300.0))
        assertEquals(c.segmentStartMs(1), first)
        assertEquals(first + 16.0, c.update(SimSegment.Beat(0), 16f, 400f, 1016.0, SimClockMode.Live, timing(5300.0)), 0.001)
    }

    @Test
    fun aRestingSeekToAnotherBeatLandsAtThePlayhead() {
        val c = clock()
        c.update(SimSegment.Rest(0), 0f, 0f, null, SimClockMode.Live, timing(900.0))
        c.update(SimSegment.Rest(0), 0f, 0f, 1000.0, SimClockMode.Live, timing(900.0))
        // The seek lands on beat 2 without a Playhead frame in between.
        assertEquals(3700.0, c.update(SimSegment.Rest(2), 0f, 0f, 1016.0, SimClockMode.Live, timing(3700.0)))
        // Resting on the same segment keeps running live, whatever the timing says.
        assertEquals(3716.0, c.update(SimSegment.Rest(2), 0f, 0f, 1032.0, SimClockMode.Live, timing(3700.0)), 0.001)
    }
}
