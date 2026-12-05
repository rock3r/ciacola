package dev.sebastiano.ciacola.sim

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [SimAppearance]: a simulation's clock starts when its node appears, plus its pre-warm. */
class SimAppearanceTest {

    private fun clock() = SimClock(beatMs = 2000.0, stillMs = 1000.0)

    /**
     * One slide on the Timeline, in slide milliseconds: a 400 ms entrance and a hold on beat 0, a
     * 400 ms step (from 1400) and a hold on beat 1, a 500 ms step (from 2800) and a hold on beat 2.
     */
    private fun timing(slideMs: Double) = PlayheadSlideTiming(
        slideMs = slideMs,
        segmentStartsMs = listOf(0.0, 1400.0, 2800.0),
        restEntriesMs = listOf(400.0, 1800.0, 3300.0),
    )

    private fun segmentAt(slideMs: Double): Triple<SimSegment, Float, Float> = when {
        slideMs < 400.0 -> Triple(SimSegment.Entrance, slideMs.toFloat(), 400f)
        slideMs < 1400.0 -> Triple(SimSegment.Rest(0), 0f, 0f)
        slideMs < 1800.0 -> Triple(SimSegment.Beat(0), (slideMs - 1400.0).toFloat(), 400f)
        slideMs < 2800.0 -> Triple(SimSegment.Rest(1), 0f, 0f)
        slideMs < 3300.0 -> Triple(SimSegment.Beat(1), (slideMs - 2800.0).toFloat(), 500f)
        else -> Triple(SimSegment.Rest(2), 0f, 0f)
    }

    private fun SimClock.playheadAt(slideMs: Double): Double {
        val (segment, t, effMs) = segmentAt(slideMs)
        return update(segment, t, effMs, null, SimClockMode.Playhead, timing(slideMs))
    }

    private fun fountain(preRollMs: Double = 0.0) = SimConfig(
        seed = 11,
        maxParticles = 500,
        lifespanSec = 2f,
        gravityY = 300f,
        preRollMs = preRollMs,
        emitters = listOf(
            EmitterConfig(shape = EmitterShape.Point(200f, 300f), rate = 120f, speed = 250f, directionDeg = -90f, spreadDeg = 30f),
        ),
    )

    /** A node that enters on beat 1. */
    private val onBeat1 = SimAppearance(beat = 1)

    private fun ParticleSimulation.at(clock: SimClock, appearance: SimAppearance, slideMs: Double): SimState =
        stateAtMs(appearance.localMs(clock, clock.playheadAt(slideMs)))

    @Test
    fun aNodeThatAppearsOnABuildBeatHasNoParticlesOnItsFirstFrame() {
        val c = clock()
        val sim = ParticleSimulation(fountain())
        // Before the node appears, and on the frame the step into beat 1 begins.
        assertEquals(0, sim.at(c, onBeat1, 1000.0).particles.count)
        assertEquals(0, sim.at(c, onBeat1, 1400.0).particles.count)
        // It then ramps up from the moment it appeared.
        val early = sim.at(c, onBeat1, 1500.0).particles.count
        val later = sim.at(c, onBeat1, 2400.0).particles.count
        assertTrue(early in 1 until later, "ramps up: $early then $later")
        // The same moment on a slide-start clock is already full: the pop this fixes.
        assertTrue(sim.at(c, SimAppearance.SLIDE_START, 1400.0).particles.count > later)
    }

    @Test
    fun theLocalTimeIsTheTimeSinceTheNodeAppeared() {
        val c = clock()
        c.playheadAt(2000.0)
        assertEquals(1400.0, onBeat1.originMs(c))
        assertEquals(600.0, onBeat1.localMs(c, 2000.0))
        assertEquals(0.0, onBeat1.localMs(c, 900.0))
        assertEquals(1450.0, SimAppearance(beat = 1, delayMs = 50).originMs(c))
        assertEquals(2000.0, SimAppearance.SLIDE_START.localMs(c, 2000.0))
    }

    @Test
    fun aPreWarmOfNIsTheSameStateAsRunningN() {
        val warm = ParticleSimulation(fountain(preRollMs = 1500.0))
        val cold = ParticleSimulation(fountain())
        val c = clock()
        // On the appearing frame the warm system matches the cold one 1500 ms later.
        val appearing = warm.at(c, onBeat1, 1400.0)
        assertTrue(appearing.particles.count > 0)
        assertEquals(cold.stateAtMs(1500.0).contentHash(), appearing.contentHash())
        // And it keeps that 1500 ms lead.
        assertEquals(cold.stateAtMs(1500.0 + 900.0).contentHash(), warm.at(c, onBeat1, 2300.0).contentHash())
    }

    @Test
    fun scrubbingBackAndForthAlwaysShowsTheSameStateAtOnePlayheadTime() {
        val c = clock()
        val sim = ParticleSimulation(fountain(preRollMs = 300.0))
        val times = (0..36).map { it * 100.0 }
        val forward = times.map { sim.at(c, onBeat1, it).contentHash() }
        val backward = times.reversed().map { sim.at(c, onBeat1, it).contentHash() }.reversed()
        assertEquals(forward, backward)
        // Forward again, and from a fresh simulation and clock, lands on the same states.
        assertEquals(forward, times.map { sim.at(c, onBeat1, it).contentHash() })
        val fresh = ParticleSimulation(fountain(preRollMs = 300.0))
        val freshClock = clock()
        assertEquals(forward, times.map { fresh.at(freshClock, onBeat1, it).contentHash() })
        // Every time before the node appears is the same pre-warm state.
        assertEquals(1, times.filter { it <= 1400.0 }.map { forward[times.indexOf(it)] }.toSet().size)
    }

    @Test
    fun aStillOfTheAppearingBeatShowsTheStillPointAfterTheNodeAppeared() {
        val c = clock()
        val slideMs = c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Canonical)
        // Canonical: beat 1 starts at 2000, the still is 1000 ms into it.
        assertEquals(3000.0, slideMs)
        assertEquals(1000.0, onBeat1.localMs(c, slideMs))
    }

    @Test
    fun liveSteppingIntoTheAppearingBeatStartsTheClockAtTheStep() {
        val c = clock()
        c.update(SimSegment.Entrance, 0f, 400f, 0.0, SimClockMode.Live)
        c.update(SimSegment.Entrance, 400f, 400f, 400.0, SimClockMode.Live)
        c.update(SimSegment.Rest(0), 0f, 0f, 400.0, SimClockMode.Live)
        // Rest on beat 0 for 5 s, then step.
        var now = 400.0
        while (now < 5400.0) {
            now += 16.0
            c.update(SimSegment.Rest(0), 0f, 0f, now, SimClockMode.Live)
        }
        val atStep = c.update(SimSegment.Beat(0), 0f, 400f, now, SimClockMode.Live)
        assertEquals(0.0, onBeat1.localMs(c, atStep))
        val mid = c.update(SimSegment.Beat(0), 200f, 400f, now + 200.0, SimClockMode.Live)
        assertEquals(200.0, onBeat1.localMs(c, mid), 1e-6)
    }

    @Test
    fun buildsBeforeOrOnTheAppearingBeatAreScheduledFromTheAppearance() {
        val c = clock()
        c.playheadAt(1600.0)
        val events = listOf(
            BeatSimEvent(0, 200) { tick -> SimEvent.EmitterSwitch(tick, 0, false) },
            BeatSimEvent(1, 100) { tick -> SimEvent.Burst(tick, 0, 10) },
        )
        val schedule = SimScript.schedule(events, c, preRollMs = 0.0, originMs = onBeat1.originMs(c))
        // An earlier beat's build fires on the first step; the appearing beat's builds after its delay.
        assertEquals(listOf(0L, SimTime.ticksAt(100.0)), schedule.events.map { it.tick })
        // With a pre-warm, builds keep their place relative to the appearance.
        val warm = SimScript.schedule(events, c, preRollMs = 500.0, originMs = onBeat1.originMs(c))
        assertEquals(listOf(0L, SimTime.ticksAt(600.0)), warm.events.map { it.tick })
    }

    @Test
    fun buildsBeforeTheAppearanceKeepTheirTimeOrderOnTheFirstStep() {
        val c = clock()
        c.playheadAt(1600.0)
        // On beat 0 a stop (500 ms in) is declared before a start (no delay): really, the emitter
        // starts and then stops. The node enters on beat 1 with no pre-warm, so both fire on step 0.
        val events = listOf(
            BeatSimEvent(0, 500) { tick -> SimEvent.EmitterSwitch(tick, 0, false) },
            BeatSimEvent(0, 0) { tick -> SimEvent.EmitterSwitch(tick, 0, true) },
        )
        val schedule = SimScript.schedule(events, c, preRollMs = 0.0, originMs = onBeat1.originMs(c))
        assertEquals(
            listOf(SimEvent.EmitterSwitch(0L, 0, true), SimEvent.EmitterSwitch(0L, 0, false)),
            schedule.events,
        )
        // So the emitter ends up stopped and the system stays empty.
        val sim = ParticleSimulation(fountain())
        sim.schedule = schedule
        assertEquals(0, sim.at(c, onBeat1, 2500.0).particles.count)
        // Exact ties keep declaration order.
        val tied = listOf(
            BeatSimEvent(0, 0) { tick -> SimEvent.EmitterSwitch(tick, 0, false) },
            BeatSimEvent(0, 0) { tick -> SimEvent.EmitterSwitch(tick, 0, true) },
        )
        assertEquals(
            listOf(false, true),
            SimScript.schedule(tied, c, 0.0, onBeat1.originMs(c)).events.map { (it as SimEvent.EmitterSwitch).on },
        )
    }

    @Test
    fun aStillShowsAPopulatedSystemHoweverLateTheEntranceStarts() {
        // A 1500 ms entrance delay (past the 1000 ms still point), and an `after` chain that
        // starts the entrance 2100 ms into the beat; no pre-warm.
        for (delayMs in listOf(1500, 2100)) {
            val late = SimAppearance(beat = 1, delayMs = delayMs)
            val c = clock()
            val slideMs = c.update(SimSegment.Rest(1), 0f, 0f, null, SimClockMode.Canonical)
            // The still is measured from the start of the appearing beat, where the entrance is done.
            assertEquals(1000.0, late.localMs(c, slideMs))
            val sim = ParticleSimulation(fountain())
            sim.schedule = SimScript.schedule(emptyList(), c, preRollMs = 0.0, originMs = late.originMs(c))
            assertTrue(sim.stateAtMs(late.localMs(c, slideMs)).particles.count > 0)
            // A later beat's still is measured from the same start.
            val next = c.update(SimSegment.Rest(2), 0f, 0f, null, SimClockMode.Canonical)
            assertEquals(3000.0, late.localMs(c, next))
        }
    }

    @Test
    fun liveAndPlayheadTimeStillStartAtTheDelayedEntrance() {
        val late = SimAppearance(beat = 1, delayMs = 1500)
        val c = clock()
        val slideMs = c.playheadAt(2000.0)
        // Beat 1's step starts at 1400 on the Timeline, so the node appears at 2900.
        assertEquals(2900.0, late.originMs(c))
        assertEquals(0.0, late.localMs(c, slideMs))
    }
}
