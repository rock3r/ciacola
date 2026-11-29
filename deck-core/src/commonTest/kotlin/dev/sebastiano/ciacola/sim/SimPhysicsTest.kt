package dev.sebastiano.ciacola.sim

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Rigid bodies inside a [ParticleSimulation]: release events, scrubbing and particle bounces. */
class SimPhysicsTest {
    private fun letters(n: Int) = (0 until n).map { i ->
        BodyDef(
            BodyShape.Polygon.box(40f, 60f),
            x = 300f + i * 50f,
            y = 200f,
            held = true,
            spinDegPerSec = SimRandom.signed(4, i) * 120f,
            vx = SimRandom.signed(4, i, 1) * 80f,
        )
    }

    private fun config(particles: Boolean = false) = SimConfig(
        seed = 4,
        maxParticles = 500,
        lifespanSec = 20f,
        gravityY = 1500f,
        emitters = if (particles) {
            listOf(EmitterConfig(EmitterShape.Rect(500f, 100f, 400f, 20f), rate = 200f, speed = 0f, size = 8f))
        } else {
            emptyList()
        },
        rigid = RigidWorldConfig(bodies = letters(8), ground = GroundMode.Bottom, width = 1000f, height = 600f),
        particlesCollide = particles,
    )

    private val release = SimTime.ticksAt(1000.0)
    private fun schedule() = SimSchedule(listOf(SimEvent.Release(release, (0 until 8).toList())))

    @Test
    fun heldBodiesFallOnlyAfterTheirReleaseAndSettleOnTheGround() {
        val sim = ParticleSimulation(config(), schedule())
        val before = assertNotNull(sim.stateAt(release - 1).bodies)
        for (i in 0 until 8) assertEquals(200f, before.y[i])
        val after = assertNotNull(sim.stateAt(release + SimTime.ticksAt(4000.0)).bodies)
        for (i in 0 until 8) {
            assertTrue(after.y[i] in 520f..600f, "letter $i at ${after.y[i]}")
            assertTrue(after.vx[i] * after.vx[i] + after.vy[i] * after.vy[i] < 400f, "letter $i still moving")
        }
    }

    @Test
    fun scrubbingBackRestoresTheHeldTitleAndReplaysExactly() {
        val sim = ParticleSimulation(config(), schedule())
        val end = release + SimTime.ticksAt(3000.0)
        val straight = sim.stateAt(end).contentHash()
        val back = assertNotNull(sim.stateAt(release - 10).bodies)
        for (i in 0 until 8) {
            assertEquals(300f + i * 50f, back.x[i])
            assertEquals(200f, back.y[i])
            assertTrue(back.held[i])
        }
        assertEquals(straight, sim.stateAt(end).contentHash())
        assertEquals(straight, ParticleSimulation(config(), schedule()).stateAt(end).contentHash())
    }

    @Test
    fun particlesBounceOffTheGroundAndBodies() {
        val sim = ParticleSimulation(config(particles = true), schedule())
        val s = sim.stateAt(release + SimTime.ticksAt(3000.0))
        val p = s.particles
        assertTrue(p.count > 100)
        for (i in 0 until p.count) assertTrue(p.y[i] <= 600f, "particle $i fell through the ground: ${p.y[i]}")
        val a = ParticleSimulation(config(particles = true), schedule()).stateAt(release + 500).contentHash()
        val b = ParticleSimulation(config(particles = true), schedule()).stateAt(release + 500).contentHash()
        assertEquals(a, b)
    }

    @Test
    fun particlesLandOnAStaticPathSegment() {
        val ledge = BodyDef(BodyShape.Polygon.segment(-200f, 0f, 200f, 0f), dynamic = false, x = 500f, y = 300f)
        val config = SimConfig(
            seed = 9,
            maxParticles = 300,
            lifespanSec = 20f,
            gravityY = 1500f,
            emitters = listOf(EmitterConfig(EmitterShape.Rect(450f, 100f, 100f, 20f), rate = 100f, speed = 0f, size = 8f)),
            rigid = RigidWorldConfig(bodies = listOf(ledge), width = 1000f, height = 600f),
            particlesCollide = true,
        )
        val p = ParticleSimulation(config, SimSchedule(emptyList())).stateAt(SimTime.ticksAt(1500.0)).particles
        assertTrue(p.count > 50)
        for (i in 0 until p.count) assertTrue(p.y[i] <= 300f, "particle $i fell through the ledge: ${p.y[i]}")
    }
}
