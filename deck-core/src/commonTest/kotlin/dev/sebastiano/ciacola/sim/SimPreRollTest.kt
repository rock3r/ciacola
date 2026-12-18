package dev.sebastiano.ciacola.sim

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A pre-roll computed on its own ([ParticleSimulation.computePreRoll]) and adopted
 * ([ParticleSimulation.adoptPreRoll]) gives bit-identical states to simulating the pre-roll in place.
 */
class SimPreRollTest {

    /**
     * Every field that keeps per-simulation data (turbulence, path, goal) plus a vortex, with a
     * pre-roll of 1.5 s. Bursts and a switch on the schedule exercise the events.
     */
    private fun config(preRollMs: Double = 1500.0): SimConfig {
        val path = EmitterShape.Polyline(floatArrayOf(100f, 500f, 400f, 200f, 800f, 450f, 1100f, 150f, 1500f, 500f))
        val targets = FloatArray(200) { i -> if (i % 2 == 0) 600f + (i % 40) * 10f else 300f + (i / 40) * 25f }
        return SimConfig(
            seed = 11,
            maxParticles = 1500,
            lifespanSec = 2.5f,
            lifespanVariance = 0.3f,
            drag = 0.2f,
            preRollMs = preRollMs,
            emitters = listOf(
                EmitterConfig(EmitterShape.Line(0f, 600f, 1600f, 600f), rate = 400f, speed = 120f, directionDeg = -90f, spreadDeg = 60f),
                EmitterConfig(EmitterShape.Rect(800f, 300f, 600f, 300f), rate = 0f, speed = 40f, spreadDeg = 360f),
            ),
            forces = listOf(
                PathField(path, capture = 300f, flow = 500f, captureMargin = 20f, flowVariance = 0.3f, damping = 2f),
                TurbulenceField(scale = 180f, force = 250f),
                GoalField(targets, force = 4f, damping = 2f, affects = booleanArrayOf(false, true)),
                VortexField(800f, 400f, 500f, spiral = 200f, centripetal = 50f),
            ),
        )
    }

    private fun schedule(config: SimConfig): SimSchedule {
        val end = SimTime.ticksAt(config.preRollMs)
        return SimSchedule(
            listOf(
                SimEvent.Burst(end / 3, emitter = 1, count = 300),
                SimEvent.EmitterSwitch(end + 200, emitter = 0, on = false),
                SimEvent.Burst(end + 400, emitter = 1, count = 200),
            ),
        )
    }

    /** Local times (ms after the node appeared) visited forwards, backwards and by seeking. */
    private val visits = listOf(0.0, 8.3, 16.7, 400.0, 1200.0, 900.0, 0.0, 2500.0, 5000.0, 30.0, 4000.0, 12000.0, 0.0)

    private fun reference(localMs: Double): Long {
        val c = config()
        return ParticleSimulation(c, schedule(c)).stateAtMs(localMs).contentHash()
    }

    @Test
    fun anAdoptedPreRollGivesTheSameStatesAsSimulatingItInPlace() {
        val c = config()
        val preRoll = ParticleSimulation.computePreRoll(c, schedule(c))
        val inPlace = ParticleSimulation(c, schedule(c))
        val adopted = ParticleSimulation(c, schedule(c))
        assertFalse(adopted.isPreRollReady)
        assertTrue(adopted.adoptPreRoll(preRoll))
        assertTrue(adopted.isPreRollReady)
        assertEquals(inPlace.stateAt(inPlace.preRollTick).contentHash(), preRoll.contentHash())
        for (ms in visits) {
            val expected = reference(ms)
            assertEquals(expected, inPlace.stateAtMs(ms).contentHash(), "in place at $ms ms")
            assertEquals(expected, adopted.stateAtMs(ms).contentHash(), "adopted at $ms ms")
        }
    }

    /**
     * Hashes of [config]'s states recorded with the simulation code from before pre-rolls could be
     * computed ahead (forces then kept their scratch data in themselves). Moving that data into the
     * force context must not change a single bit.
     */
    @Test
    fun statesMatchTheOnesRecordedBeforeThePreRollCouldBeComputedAhead() {
        val golden = listOf(
            0.0 to 2751841037360466361L,
            16.7 to 689562875508523200L,
            400.0 to -3381561610966066459L,
            1200.0 to -7186675353723311953L,
            900.0 to 4735073926597060855L,
            0.0 to 2751841037360466361L,
            5000.0 to 6095355760234987459L,
            30.0 to -8606252730098879941L,
            12000.0 to 6095355760234989139L,
        )
        val c = config()
        val inPlace = ParticleSimulation(c, schedule(c))
        val adopted = ParticleSimulation(c, schedule(c)).also { it.adoptPreRoll(ParticleSimulation.computePreRoll(c, schedule(c))) }
        for ((ms, hash) in golden) {
            assertEquals(hash, inPlace.stateAtMs(ms).contentHash(), "in place at $ms ms")
            assertEquals(hash, adopted.stateAtMs(ms).contentHash(), "adopted at $ms ms")
        }
    }

    @Test
    fun anAdoptedPreRollIsNotSimulatedAgain() {
        val c = config()
        val sim = ParticleSimulation(c, schedule(c))
        sim.adoptPreRoll(ParticleSimulation.computePreRoll(c, schedule(c)))
        sim.stateAtMs(0.0)
        assertEquals(0L, sim.stepsSimulated)
        sim.stateAtMs(100.0)
        assertEquals(SimTime.ticksAt(100.0), sim.stepsSimulated)
    }

    @Test
    fun oneComputedPreRollServesSeveralSimulations() {
        val c = config()
        val preRoll = ParticleSimulation.computePreRoll(c, schedule(c))
        val first = ParticleSimulation(c, schedule(c)).also { it.adoptPreRoll(preRoll) }
        first.stateAtMs(3000.0)
        // The first simulation stepped on from the adopted state; the pre-roll itself is unchanged.
        val second = ParticleSimulation(c, schedule(c)).also { it.adoptPreRoll(preRoll) }
        assertEquals(reference(500.0), second.stateAtMs(500.0).contentHash())
    }

    @Test
    fun theEndOfThePreRollSurvivesCheckpointThinning() {
        val c = config()
        val sim = ParticleSimulation(c, schedule(c), initialCheckpointInterval = 4L, maxCheckpoints = 6)
        sim.stateAtMs(10_000.0)
        assertTrue(sim.currentCheckpointInterval > 4L, "checkpoints were thinned")
        val before = sim.stepsSimulated
        assertEquals(reference(0.0), sim.stateAtMs(0.0).contentHash())
        assertEquals(before, sim.stepsSimulated, "seeking back to the start re-simulated the pre-roll")
    }

    @Test
    fun aPreRollUnderAnotherScheduleIsRefused() {
        val c = config()
        val end = SimTime.ticksAt(c.preRollMs)
        val sim = ParticleSimulation(c, schedule(c))
        // An extra event inside the pre-roll changes its end state.
        val earlier = SimSchedule(schedule(c).events + SimEvent.Burst(end - 1, emitter = 1, count = 50))
        assertFalse(sim.adoptPreRoll(ParticleSimulation.computePreRoll(c, earlier)))
        assertFalse(sim.isPreRollReady)
        // Events from the end of the pre-roll on do not change it.
        val later = SimSchedule(schedule(c).events + SimEvent.Burst(end, emitter = 1, count = 50))
        assertTrue(sim.adoptPreRoll(ParticleSimulation.computePreRoll(c, later)))
        assertEquals(reference(250.0), sim.stateAtMs(250.0).contentHash())
    }

    @Test
    fun aPreRollOfAnotherLengthIsRefused() {
        val c = config()
        val sim = ParticleSimulation(c, schedule(c))
        val other = config(preRollMs = 1000.0)
        assertFalse(sim.adoptPreRoll(ParticleSimulation.computePreRoll(other, schedule(c))))
    }

    @Test
    fun aScheduleChangeInsideThePreRollDropsIt() {
        val c = config()
        val sim = ParticleSimulation(c, schedule(c))
        sim.adoptPreRoll(ParticleSimulation.computePreRoll(c, schedule(c)))
        sim.stateAtMs(1000.0)
        sim.schedule = SimSchedule(schedule(c).events + SimEvent.Burst(5, emitter = 1, count = 50))
        assertFalse(sim.isPreRollReady)
    }

    @Test
    fun withoutAPreRollThereIsNothingToWaitFor() {
        val sim = ParticleSimulation(config(preRollMs = 0.0))
        assertTrue(sim.isPreRollReady)
        assertFalse(sim.adoptPreRoll(ParticleSimulation.computePreRoll(config(preRollMs = 0.0), SimSchedule.EMPTY)))
    }
}
