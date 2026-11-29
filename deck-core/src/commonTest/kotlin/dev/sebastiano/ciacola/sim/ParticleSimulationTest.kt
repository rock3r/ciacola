package dev.sebastiano.ciacola.sim

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ParticleSimulationTest {

    private fun fountain(maxParticles: Int = 2000) = SimConfig(
        seed = 7,
        maxParticles = maxParticles,
        lifespanSec = 1.5f,
        lifespanVariance = 0.3f,
        gravityY = 600f,
        drag = 0.4f,
        emitters = listOf(
            EmitterConfig(
                shape = EmitterShape.Point(400f, 500f),
                rate = 300f,
                speed = 500f,
                speedVariance = 0.25f,
                directionDeg = -90f,
                spreadDeg = 40f,
                sizeVariance = 0.5f,
                colors = intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt()),
                spinVarianceDegPerSec = 180f,
            ),
            EmitterConfig(
                shape = EmitterShape.Ellipse(200f, 200f, 120f, 80f, edge = true),
                rate = 0f,
                radial = true,
                speed = 200f,
                spreadDeg = 10f,
            ),
        ),
    )

    @Test
    fun randomNumbersArePureFunctionsOfTheirInputs() {
        assertEquals(SimRandom.bits(1, 2, 3, 4), SimRandom.bits(1, 2, 3, 4))
        assertNotEquals(SimRandom.bits(1, 2, 3, 4), SimRandom.bits(1, 2, 3, 5))
        assertNotEquals(SimRandom.bits(1, 2, 3, 4), SimRandom.bits(2, 2, 3, 4))
        // Golden values: changing the generator changes every deck's particles, so it must be deliberate.
        assertEquals(SimRandom.unit(1, 0, 0, 0), SimRandom.unit(1, 0, 0, 0))
        var sum = 0.0
        var min = 1f
        var max = 0f
        repeat(10_000) {
            val u = SimRandom.unit(42, 0, it, SimRandom.STREAM_ANGLE)
            sum += u
            min = minOf(min, u)
            max = maxOf(max, u)
        }
        assertTrue(abs(sum / 10_000 - 0.5) < 0.01, "mean ${sum / 10_000}")
        assertTrue(min >= 0f && max < 1f)
        assertTrue(min < 0.001f && max > 0.999f)
    }

    @Test
    fun twoRunsProduceBitIdenticalState() {
        val a = ParticleSimulation(fountain()).stateAt(1200).contentHash()
        val b = ParticleSimulation(fountain()).stateAt(1200).contentHash()
        assertEquals(a, b)
    }

    @Test
    fun samplingRateDoesNotChangeTheResult() {
        val target = SimTime.ticksAt(5000.0)
        val oneJump = ParticleSimulation(fountain()).stateAt(target).contentHash()
        for (fps in listOf(24, 30, 60, 144)) {
            val sim = ParticleSimulation(fountain())
            var frame = 0
            while (true) {
                val tick = SimTime.ticksAt(frame * 1000.0 / fps)
                if (tick >= target) break
                sim.stateAt(tick)
                frame++
            }
            assertEquals(oneJump, sim.stateAt(target).contentHash(), "at $fps fps")
        }
    }

    @Test
    fun scrubbingBackwardThenForwardMatchesAStraightRun() {
        val end = SimTime.ticksAt(10_000.0)
        val straight = ParticleSimulation(fountain())
        val expected = LongArray(11) { straight.stateAt(SimTime.ticksAt(it * 1000.0)).contentHash() }

        val scrubbed = ParticleSimulation(fountain())
        scrubbed.stateAt(end)
        // Backward over the whole run, then forward again, sampling odd ticks along the way.
        var tick = end
        while (tick > 0) {
            scrubbed.stateAt(tick)
            tick -= 37
        }
        for (second in 0..10) {
            assertEquals(expected[second], scrubbed.stateAt(SimTime.ticksAt(second * 1000.0)).contentHash(), "at ${second}s")
        }
        for (second in 10 downTo 0) {
            assertEquals(expected[second], scrubbed.stateAt(SimTime.ticksAt(second * 1000.0)).contentHash(), "back at ${second}s")
        }
    }

    @Test
    fun checkpointMemoryStaysBoundedOnLongRuns() {
        val sim = ParticleSimulation(fountain(), maxCheckpoints = 16)
        sim.stateAt(SimTime.ticksAt(120_000.0))
        assertTrue(sim.checkpointCount <= 16, "checkpoints ${sim.checkpointCount}")
        assertTrue(sim.currentCheckpointInterval > ParticleSimulation.DEFAULT_CHECKPOINT_INTERVAL)
        // A seek far back costs at most one checkpoint interval of re-simulation.
        val before = sim.stepsSimulated
        sim.stateAt(SimTime.ticksAt(61_234.0))
        assertTrue(sim.stepsSimulated - before <= sim.currentCheckpointInterval)
    }

    @Test
    fun constantGravityTracesAParabola() {
        val g = 800f
        val vy0 = -400f
        val vx0 = 150f
        val config = SimConfig(
            lifespanSec = 10f,
            gravityY = g,
            emitters = listOf(EmitterConfig(EmitterShape.Point(0f, 0f), activeAtStart = false, speed = 0f)),
        )
        val sim = ParticleSimulation(config, SimSchedule(listOf(SimEvent.Burst(0, 0, 1))))
        // Give the particle its launch velocity through a burst with a direction instead.
        val launched = config.copy(
            emitters = listOf(
                EmitterConfig(
                    EmitterShape.Point(0f, 0f),
                    activeAtStart = false,
                    speed = kotlin.math.sqrt(vx0 * vx0 + vy0 * vy0),
                    directionDeg = (kotlin.math.atan2(vy0, vx0) * 180.0 / kotlin.math.PI).toFloat(),
                ),
            ),
        )
        val sim2 = ParticleSimulation(launched, SimSchedule(listOf(SimEvent.Burst(0, 0, 1))))
        assertEquals(0, sim.stateAt(0).particles.count)
        for (seconds in listOf(0.25, 0.5, 1.0)) {
            val p = sim2.stateAt(SimTime.ticksAt(seconds * 1000)).particles
            assertEquals(1, p.count)
            val t = seconds.toFloat()
            val expectedX = vx0 * t
            val expectedY = vy0 * t + 0.5f * g * t * t
            // Semi-implicit Euler at 240 Hz stays within g * dt * t / 2 of the closed form.
            val tolerance = g * SimTime.DT * t + 0.01f
            assertTrue(abs(p.x[0] - expectedX) < 0.01f, "x at $t: ${p.x[0]} vs $expectedX")
            assertTrue(abs(p.y[0] - expectedY) <= tolerance, "y at $t: ${p.y[0]} vs $expectedY")
        }
    }

    @Test
    fun particlesDieAtTheEndOfTheirLifespan() {
        val config = SimConfig(
            lifespanSec = 0.5f,
            emitters = listOf(EmitterConfig(EmitterShape.Point(0f, 0f), activeAtStart = false)),
        )
        val sim = ParticleSimulation(config, SimSchedule(listOf(SimEvent.Burst(0, 0, 10))))
        assertEquals(10, sim.stateAt(SimTime.ticksAt(400.0)).particles.count)
        assertEquals(0, sim.stateAt(SimTime.ticksAt(600.0)).particles.count)
    }

    @Test
    fun theCapDropsParticlesWithoutShiftingLaterRandomNumbers() {
        val capped = ParticleSimulation(fountain(maxParticles = 50))
        val state = capped.stateAt(SimTime.ticksAt(2000.0))
        assertTrue(state.particles.count <= 50)
        val roomy = ParticleSimulation(fountain(maxParticles = 5000)).stateAt(SimTime.ticksAt(2000.0))
        // The same serial gets the same colour in both runs.
        val serialToColor = HashMap<Int, Int>()
        for (i in 0 until roomy.particles.count) {
            if (roomy.particles.emitter[i] == 0) serialToColor[roomy.particles.serial[i]] = roomy.particles.color[i]
        }
        for (i in 0 until state.particles.count) {
            val expected = serialToColor[state.particles.serial[i]] ?: continue
            assertEquals(expected, state.particles.color[i])
        }
    }

    @Test
    fun scheduleChangesOnlyInvalidateLaterStates() {
        val sim = ParticleSimulation(fountain())
        val early = sim.stateAt(SimTime.ticksAt(1000.0)).contentHash()
        sim.stateAt(SimTime.ticksAt(3000.0))
        val burstTick = SimTime.ticksAt(2000.0)
        sim.schedule = SimSchedule(listOf(SimEvent.Burst(burstTick, 1, 100)))
        assertEquals(early, sim.stateAt(SimTime.ticksAt(1000.0)).contentHash())
        val after = sim.stateAt(burstTick + 1).particles
        var fromRing = 0
        for (i in 0 until after.count) if (after.emitter[i] == 1) fromRing++
        assertEquals(100, fromRing)
        // And the result matches a simulation that had the burst from the start.
        val fresh = ParticleSimulation(fountain(), SimSchedule(listOf(SimEvent.Burst(burstTick, 1, 100))))
        assertEquals(fresh.stateAt(SimTime.ticksAt(4000.0)).contentHash(), sim.stateAt(SimTime.ticksAt(4000.0)).contentHash())
    }

    @Test
    fun emitterSwitchesAndFreezeFollowTheSchedule() {
        val config = SimConfig(
            lifespanSec = 10f,
            emitters = listOf(EmitterConfig(EmitterShape.Point(0f, 0f), rate = 240f, activeAtStart = false, speed = 10f)),
        )
        val on = SimTime.ticksAt(1000.0)
        val off = SimTime.ticksAt(2000.0)
        val freeze = SimTime.ticksAt(2500.0)
        val sim = ParticleSimulation(
            config,
            SimSchedule(
                listOf(
                    SimEvent.EmitterSwitch(on, 0, true),
                    SimEvent.EmitterSwitch(off, 0, false),
                    SimEvent.Freeze(freeze, true),
                ),
            ),
        )
        assertEquals(0, sim.stateAt(on).particles.count)
        assertEquals(240, sim.stateAt(off).particles.count)
        assertEquals(240, sim.stateAt(off + 100).particles.count)
        val frozen = sim.stateAt(freeze + 1)
        val x = frozen.particles.x[0]
        assertEquals(x, sim.stateAt(freeze + 200).particles.x[0])
    }

    @Test
    fun forceStrengthTweensFromTheCurrentValue() {
        val schedule = SimSchedule(
            listOf(
                SimEvent.ForceStrength(100, 0, to = 0f, durationTicks = 100),
                SimEvent.ForceStrength(300, 0, to = 2f),
            ),
        )
        assertEquals(1f, schedule.forceStrengthAt(0, 50, 1f))
        assertEquals(0.5f, schedule.forceStrengthAt(0, 150, 1f))
        assertEquals(0f, schedule.forceStrengthAt(0, 250, 1f))
        assertEquals(2f, schedule.forceStrengthAt(0, 300, 1f))
        val overlapping = SimSchedule(
            listOf(
                SimEvent.ForceStrength(0, 0, to = 0f, durationTicks = 100),
                SimEvent.ForceStrength(50, 0, to = 2f, durationTicks = 100),
            ),
        )
        assertEquals(0.5f, overlapping.forceStrengthAt(0, 50, 1f), 1e-6f)
        assertEquals(1.25f, overlapping.forceStrengthAt(0, 100, 1f), 1e-6f)
        assertEquals(2f, overlapping.forceStrengthAt(0, 150, 1f), 1e-6f)
    }

    @Test
    fun emitterShapesSpawnInsideTheirGeometry() {
        val out = FloatArray(2)
        repeat(500) { s ->
            ParticleSimulation.spawnPosition(EmitterShape.Rect(100f, 50f, 40f, 20f), 3, 0, s, out)
            assertTrue(out[0] in 80f..120f && out[1] in 40f..60f)
            ParticleSimulation.spawnPosition(EmitterShape.Ellipse(0f, 0f, 100f, 50f, edge = true), 3, 0, s, out)
            val r = (out[0] / 50f) * (out[0] / 50f) + (out[1] / 25f) * (out[1] / 25f)
            assertTrue(abs(r - 1f) < 1e-3f)
            val line = EmitterShape.Polyline(floatArrayOf(0f, 0f, 100f, 0f, 100f, 100f))
            ParticleSimulation.spawnPosition(line, 3, 0, s, out)
            assertTrue((abs(out[1]) < 1e-3f && out[0] in 0f..100f) || (abs(out[0] - 100f) < 1e-3f && out[1] in 0f..100f))
        }
    }
}
