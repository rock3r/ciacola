package dev.sebastiano.ciacola.sim

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SimFieldsTest {

    /** One emitter at ([x], [y]) bursting [count] particles at tick 0 with [speed] along [directionDeg]. */
    private fun burst(
        vararg fields: SimForce,
        x: Float = 0f,
        y: Float = 0f,
        speed: Float = 0f,
        directionDeg: Float = 0f,
        count: Int = 1,
        mass: Float = 1f,
        seed: Int = 1,
        emitters: List<EmitterConfig>? = null,
    ): ParticleSimulation {
        val list = emitters ?: listOf(
            EmitterConfig(EmitterShape.Point(x, y), activeAtStart = false, speed = speed, directionDeg = directionDeg),
        )
        val config = SimConfig(seed = seed, lifespanSec = 100f, mass = mass, emitters = list, forces = fields.toList())
        val events = list.indices.map { SimEvent.Burst(0, it, count) }
        return ParticleSimulation(config, SimSchedule(events))
    }

    private fun at(sim: ParticleSimulation, seconds: Double): ParticleStore = sim.stateAt(SimTime.ticksAt(seconds * 1000)).particles

    @Test
    fun directionFieldIsAConstantForceDividedByMass() {
        val sim = burst(DirectionField(0f, force = 600f), mass = 2f)
        for (t in listOf(0.25f, 0.5f, 1f)) {
            val p = at(sim, t.toDouble())
            val expected = 0.5f * 300f * t * t
            assertTrue(abs(p.x[0] - expected) <= 300f * SimTime.DT * t + 0.01f, "x at $t: ${p.x[0]} vs $expected")
            assertEquals(0f, p.y[0], 1e-3f)
        }
    }

    @Test
    fun dragFieldDecaysVelocityExponentially() {
        val sim = burst(DragField(1.5f), speed = 300f)
        val p = at(sim, 1.0)
        assertEquals(300f * exp(-1.5f), p.vx[0], 0.5f)
    }

    @Test
    fun speedFieldClampsToTheLimit() {
        val sim = burst(SpeedField(maxSpeed = 100f), speed = 300f, directionDeg = 45f)
        val p = at(sim, 0.1)
        assertEquals(100f, sqrt(p.vx[0] * p.vx[0] + p.vy[0] * p.vy[0]), 1e-3f)
    }

    @Test
    fun attractorIsAHarmonicSpring() {
        // a = -force * x, so x(t) = x0 cos(sqrt(force) t).
        val sim = burst(AttractorField(0f, 0f, force = 4f), x = 100f)
        for (t in listOf(0.5, 1.0, 2.0)) {
            val expected = (100.0 * cos(2.0 * t)).toFloat()
            assertEquals(expected, at(sim, t).x[0], 1.5f, "x at $t")
        }
        val repel = burst(AttractorField(0f, 0f, force = -4f), x = 100f)
        assertTrue(at(repel, 0.5).x[0] > 100f)
    }

    @Test
    fun vortexPullsInAndTurnsTheRightWay() {
        val flat = SimFalloff(0f, 0f, 1000f) { 0f }
        val pull = burst(VortexField(0f, 0f, 1000f, spiral = 0f, centripetal = 200f, falloff = flat), x = 100f)
        assertEquals(75f, at(pull, 0.5).x[0], 0.5f)
        val cw = burst(VortexField(0f, 0f, 1000f, spiral = 300f, clockwise = true), x = 100f)
        val ccw = burst(VortexField(0f, 0f, 1000f, spiral = 300f, clockwise = false), x = 100f)
        // y points down on screen: clockwise around the centre moves a particle on its right downward.
        assertTrue(at(cw, 0.1).vy[0] > 0f)
        assertTrue(at(ccw, 0.1).vy[0] < 0f)
        val outside = burst(VortexField(0f, 0f, 50f, spiral = 300f), x = 100f)
        assertEquals(0f, at(outside, 0.5).vy[0])
    }

    @Test
    fun angularStrengthSpinsParticles() {
        val sim = burst(VortexField(0f, 0f, 1000f, spiral = 0f, angular = 90f, falloff = SimFalloff(0f, 0f, 1000f) { 0f }), x = 10f)
        assertEquals(90f, at(sim, 1.0).spin[0], 0.5f)
    }

    @Test
    fun pathFieldCapturesParticlesAndCarriesThemAlong() {
        val path = EmitterShape.Polyline(floatArrayOf(0f, 0f, 2000f, 0f))
        val sim = burst(PathField(path, capture = 400f, flow = 300f, flowMargin = 10f, damping = 8f), x = 20f, y = 60f)
        val p = at(sim, 2.0)
        assertTrue(abs(p.y[0]) < 15f, "y ${p.y[0]}")
        assertTrue(p.x[0] > 60f, "x ${p.x[0]}")
        assertTrue(p.vx[0] > 0f)
    }

    @Test
    fun pathIndexFindsTheSameNearestPointAsABruteForceSearch() {
        val path = SvgPolyline.flatten("M0 500 C400 100 800 900 1200 500 S1800 100 1900 500 M300 300 L320 900")!!
        val index = PathIndex(path)
        val out = FloatArray(4)
        val pts = path.points
        for (s in 0 until 2000) {
            val px = SimRandom.unit(5, s) * 4000f - 1000f
            val py = SimRandom.unit(6, s) * 3000f - 1000f
            var best = Float.POSITIVE_INFINITY
            for (i in 1 until pts.size / 2) {
                if (i in path.contourStarts) continue
                val ax = pts[i * 2 - 2]
                val ay = pts[i * 2 - 1]
                val sx = pts[i * 2] - ax
                val sy = pts[i * 2 + 1] - ay
                val len2 = sx * sx + sy * sy
                if (len2 <= 1e-12f) continue
                val t = (((px - ax) * sx + (py - ay) * sy) / len2).coerceIn(0f, 1f)
                val dx = ax + sx * t - px
                val dy = ay + sy * t - py
                best = minOf(best, dx * dx + dy * dy)
            }
            assertTrue(index.nearest(px, py, out))
            val got = (out[0] - px) * (out[0] - px) + (out[1] - py) * (out[1] - py)
            assertEquals(sqrt(best), sqrt(got), 1e-2f, "at $px,$py")
        }
    }

    @Test
    fun goalSettlesEveryParticleOnATargetAndCoversAllTargets() {
        val targets = floatArrayOf(-200f, 0f, 200f, 0f, 0f, 150f)
        val goal = GoalField(targets, force = 50f, damping = 2f * sqrt(50f))
        val sim = burst(goal, speed = 400f, count = 30, emitters = listOf(
            EmitterConfig(EmitterShape.Point(0f, 0f), activeAtStart = false, speed = 400f, spreadDeg = 360f),
        ))
        val p = at(sim, 4.0)
        val hit = BooleanArray(3)
        for (i in 0 until p.count) {
            val k = (0 until 3).minBy { (p.x[i] - targets[it * 2]).pow(2) + (p.y[i] - targets[it * 2 + 1]).pow(2) }
            val d = sqrt((p.x[i] - targets[k * 2]).pow(2) + (p.y[i] - targets[k * 2 + 1]).pow(2))
            assertTrue(d < 1f, "particle $i is $d from its target")
            hit[k] = true
        }
        assertTrue(hit.all { it })
    }

    @Test
    fun affectsLimitsAFieldToItsEmitters() {
        val emitters = listOf(
            EmitterConfig(EmitterShape.Point(0f, 0f), activeAtStart = false, speed = 0f),
            EmitterConfig(EmitterShape.Point(0f, 0f), activeAtStart = false, speed = 0f),
        )
        val sim = burst(DirectionField(0f, 100f, affects = booleanArrayOf(false, true)), emitters = emitters)
        val p = at(sim, 1.0)
        for (i in 0 until p.count) {
            if (p.emitter[i] == 0) assertEquals(0f, p.x[i]) else assertTrue(p.x[i] > 40f)
        }
    }

    @Test
    fun falloffFadesAlongItsCurve() {
        val linear = SimFalloff(0f, 0f, 100f)
        assertEquals(1f, linear.weight(0f, 0f))
        assertEquals(0.5f, linear.weight(50f, 0f), 1e-6f)
        assertEquals(0f, linear.weight(100f, 0f))
        val eased = SimFalloff(0f, 0f, 100f) { it * it }
        assertEquals(0.75f, eased.weight(0f, 50f), 1e-6f)
    }

    @Test
    fun turbulenceIsSeededAndDeterministic() {
        fun run(seed: Int) = burst(TurbulenceField(scale = 80f, force = 400f), count = 200, seed = seed, emitters = listOf(
            EmitterConfig(EmitterShape.Rect(0f, 0f, 400f, 400f), activeAtStart = false, speed = 0f),
        )).stateAt(SimTime.ticksAt(1500.0)).contentHash()
        assertEquals(run(3), run(3))
        assertNotEquals(run(3), run(4))
    }

    @Test
    fun noiseDerivativesMatchFiniteDifferences() {
        val noise = GradientNoise(11)
        val a = FloatArray(3)
        val b = FloatArray(3)
        val h = 1e-3f
        for (s in 0 until 50) {
            val x = SimRandom.unit(1, s) * 20f - 10f
            val y = SimRandom.unit(2, s) * 20f - 10f
            val z = SimRandom.unit(3, s) * 5f
            noise.sample(x, y, z, a)
            noise.sample(x + h, y, z, b)
            val dx = (b[0] - a[0]) / h
            noise.sample(x, y + h, z, b)
            val dy = (b[0] - a[0]) / h
            assertEquals(dx, a[1], 0.05f, "d/dx at $x,$y,$z")
            assertEquals(dy, a[2], 0.05f, "d/dy at $x,$y,$z")
        }
    }

    @Test
    fun fieldStrengthFollowsTheSchedule() {
        val config = SimConfig(
            lifespanSec = 100f,
            emitters = listOf(EmitterConfig(EmitterShape.Point(0f, 0f), activeAtStart = false, speed = 0f)),
            forces = listOf(DirectionField(0f, 100f)),
            initialForceStrengths = listOf(0f),
        )
        val on = SimTime.ticksAt(1000.0)
        val sim = ParticleSimulation(config, SimSchedule(listOf(SimEvent.Burst(0, 0, 1), SimEvent.ForceStrength(on, 0, to = 1f))))
        assertEquals(0f, at(sim, 1.0).x[0])
        assertTrue(at(sim, 2.0).x[0] > 40f)
    }
}
