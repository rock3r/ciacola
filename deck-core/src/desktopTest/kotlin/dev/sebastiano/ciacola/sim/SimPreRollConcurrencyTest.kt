package dev.sebastiano.ciacola.sim

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A pre-roll computed on another thread while the UI thread steps a simulation of the same config
 * gives the same result as computing it alone: the shared forces keep no per-simulation data.
 */
class SimPreRollConcurrencyTest {

    private fun config(): SimConfig {
        val path = EmitterShape.Polyline(floatArrayOf(100f, 500f, 400f, 200f, 800f, 450f, 1100f, 150f, 1500f, 500f))
        val targets = FloatArray(400) { i -> if (i % 2 == 0) 500f + (i % 60) * 10f else 250f + (i / 60) * 20f }
        return SimConfig(
            seed = 5,
            maxParticles = 3000,
            lifespanSec = 3f,
            preRollMs = 3000.0,
            emitters = listOf(EmitterConfig(EmitterShape.Rect(800f, 400f, 1400f, 700f), rate = 900f, speed = 80f, spreadDeg = 360f)),
            forces = listOf(
                PathField(path, capture = 300f, flow = 500f, flowVariance = 0.3f, damping = 2f),
                TurbulenceField(scale = 150f, force = 300f),
                GoalField(targets, force = 3f, damping = 2f),
            ),
        )
    }

    @Test
    fun backgroundPreRollsMatchWhileTheSameConfigRunsElsewhere() {
        val c = config()
        val alone = ParticleSimulation.computePreRoll(c, SimSchedule.EMPTY).contentHash()
        val expectedLater = ParticleSimulation(c).stateAtMs(2000.0).contentHash()
        val pool = Executors.newFixedThreadPool(3)
        try {
            val background = (0 until 3).map { pool.submit<Long> { ParticleSimulation.computePreRoll(c, SimSchedule.EMPTY).contentHash() } }
            // Meanwhile this thread steps its own simulation of the same config.
            val foreground = ParticleSimulation(c).stateAtMs(2000.0).contentHash()
            for (f in background) assertEquals(alone, f.get(60, TimeUnit.SECONDS))
            assertEquals(expectedLater, foreground)
        } finally {
            pool.shutdownNow()
        }
    }
}
