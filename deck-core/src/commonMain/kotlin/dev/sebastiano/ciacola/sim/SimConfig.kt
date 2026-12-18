package dev.sebastiano.ciacola.sim

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Fixed-timestep constants shared by every simulation. */
object SimTime {
    /** Internal steps per second, independent of display refresh rate and export fps. */
    const val STEP_HZ: Int = 240

    /** Seconds per step. */
    const val DT: Float = 1f / STEP_HZ

    /**
     * Number of whole steps in [ms] milliseconds. A tiny epsilon keeps frame times such as
     * `1000 / 60` from rounding down a step because of floating point error.
     */
    fun ticksAt(ms: Double): Long {
        if (ms <= 0.0) return 0L
        return kotlin.math.floor(ms * STEP_HZ / 1000.0 + 1e-6).toLong()
    }

    /** Milliseconds at the start of step [tick]. */
    fun msAt(tick: Long): Double = tick * 1000.0 / STEP_HZ
}

/**
 * Where an emitter spawns particles, in the particle node's local pixels. Shapes with an area
 * spawn inside it unless [edge] is set; polylines (sampled paths, glyph outlines) always spawn on
 * the line.
 */
sealed interface EmitterShape {
    data class Point(val x: Float, val y: Float) : EmitterShape

    data class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float) : EmitterShape

    data class Rect(val cx: Float, val cy: Float, val w: Float, val h: Float, val edge: Boolean = false) : EmitterShape

    data class Ellipse(val cx: Float, val cy: Float, val w: Float, val h: Float, val edge: Boolean = false) : EmitterShape

    /**
     * Connected line segments through `points` (`x0, y0, x1, y1, …`); several contours are
     * separated by [contourStarts] (point indices where a new contour begins). Particles spawn
     * uniformly along the total length.
     */
    class Polyline(val points: FloatArray, val contourStarts: IntArray = intArrayOf(0)) : EmitterShape {
        private val cumulative: FloatArray
        val length: Float

        init {
            val n = points.size / 2
            cumulative = FloatArray(n)
            var total = 0f
            for (i in 1 until n) {
                if (i in contourStarts) {
                    cumulative[i] = total
                    continue
                }
                val dx = points[2 * i] - points[2 * i - 2]
                val dy = points[2 * i + 1] - points[2 * i - 1]
                total += sqrt(dx * dx + dy * dy)
                cumulative[i] = total
            }
            length = total
        }

        /** Position at fraction [u] of the total length, written into [out] as `(x, y)`. */
        fun sample(u: Float, out: FloatArray) {
            val n = points.size / 2
            if (n == 0) {
                out[0] = 0f; out[1] = 0f
                return
            }
            if (n == 1 || length <= 0f) {
                out[0] = points[0]; out[1] = points[1]
                return
            }
            val target = u.coerceIn(0f, 1f) * length
            var lo = 1
            var hi = n - 1
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (cumulative[mid] < target) lo = mid + 1 else hi = mid
            }
            val i = lo
            val segLen = cumulative[i] - cumulative[i - 1]
            val f = if (segLen <= 0f) 0f else (target - cumulative[i - 1]) / segLen
            out[0] = points[2 * i - 2] + (points[2 * i] - points[2 * i - 2]) * f
            out[1] = points[2 * i - 1] + (points[2 * i + 1] - points[2 * i - 1]) * f
        }
    }

    /** Spawns at one of the listed `points` (`x0, y0, …`), e.g. the centres of text pieces. */
    class Points(val points: FloatArray) : EmitterShape
}

/**
 * One resolved emitter.
 *
 * @property rate particles per second while the emitter is active.
 * @property speed initial speed in px/s, varied by ± [speedVariance] (a fraction of [speed]).
 * @property directionDeg emission direction in degrees, 0 = right, 90 = down (screen space).
 * @property spreadDeg full width of the emission cone in degrees.
 * @property radial emit away from the shape's centre instead of along [directionDeg] (the cone
 *   [spreadDeg] is still applied around that radial direction).
 * @property lifespanSec lifespan in seconds, or `null` to use the system's.
 * @property colors ARGB colours; each particle picks one at random.
 */
data class EmitterConfig(
    val shape: EmitterShape,
    val rate: Float = 0f,
    val activeAtStart: Boolean = true,
    val speed: Float = 100f,
    val speedVariance: Float = 0f,
    val directionDeg: Float = -90f,
    val spreadDeg: Float = 0f,
    val radial: Boolean = false,
    val lifespanSec: Float? = null,
    val size: Float = 6f,
    val sizeVariance: Float = 0f,
    val colors: IntArray = intArrayOf(-1),
    val rotationDeg: Float = 0f,
    val rotationVarianceDeg: Float = 0f,
    val spinDegPerSec: Float = 0f,
    val spinVarianceDegPerSec: Float = 0f,
)

/**
 * A velocity-changing force applied every step after gravity, in declaration order (Cavalry's
 * stacked modifiers). [strength] is the field's current strength multiplier from the schedule.
 */
fun interface SimForce {
    fun apply(store: ParticleStore, dt: Float, strength: Float, invMass: Float, context: SimForceContext)
}

/**
 * Step context handed to [SimForce]s. Each simulation owns one context per force, so a force keeps
 * its scratch and derived data in [local] rather than in itself: a [SimConfig] (and its forces) can
 * then be stepped by two simulations on different threads at once, for example a pre-roll computed
 * in the background (see [ParticleSimulation.computePreRoll]).
 */
class SimForceContext(val seed: Int, val fieldIndex: Int) {
    /** Simulation time at the start of the current step, in seconds. */
    var timeSec: Float = 0f
        internal set

    /** Per-simulation data of this force (scratch arrays, tables derived from [seed]). */
    internal var local: Any? = null
}

/**
 * Per-particle collision response applied after integration (ground, colliders). Implementations
 * move particles out of colliders and reflect their velocity.
 */
fun interface SimCollider {
    fun collide(store: ParticleStore, dt: Float)
}

/**
 * A resolved particle system.
 *
 * @property gravityX gravity in px/s² (an acceleration, independent of mass).
 * @property drag Cavalry's Drag Force: per-second exponential velocity decay, divided by [mass].
 * @property mass divides field forces and drag ("a Particle with a higher mass will accelerate more
 *   slowly").
 * @property preRollMs simulation already run when the node appears (pre-warm; Cavalry's Start Frame).
 * @property rigid rigid bodies sharing the system's gravity and steps (Forge Dynamics).
 * @property particlesCollide whether particles bounce off the rigid bodies and ground walls, with
 *   [particleBounce] restitution and [particleFriction] (`0..1`, tangential speed lost per hit).
 */
data class SimConfig(
    val seed: Int = 1,
    val maxParticles: Int = 2000,
    val lifespanSec: Float = 2f,
    val lifespanVariance: Float = 0f,
    val gravityX: Float = 0f,
    val gravityY: Float = 0f,
    val drag: Float = 0f,
    val mass: Float = 1f,
    val preRollMs: Double = 0.0,
    val emitters: List<EmitterConfig> = emptyList(),
    val forces: List<SimForce> = emptyList(),
    val initialForceStrengths: List<Float> = forces.map { 1f },
    val colliders: List<SimCollider> = emptyList(),
    val rigid: RigidWorldConfig? = null,
    val particlesCollide: Boolean = false,
    val particleBounce: Float = 0.3f,
    val particleFriction: Float = 0.1f,
) {
    init {
        require(maxParticles >= 0) { "maxParticles must be >= 0" }
        require(initialForceStrengths.size == forces.size) { "one initial strength per force" }
    }

    companion object {
        /** Gravity vector for a Cavalry-style strength (px/s²) and direction (degrees, 90 = down). */
        fun gravity(strength: Float, directionDeg: Float): Pair<Float, Float> {
            val r = directionDeg * (PI / 180.0)
            return Pair((cos(r) * strength).toFloat(), (sin(r) * strength).toFloat())
        }
    }
}
