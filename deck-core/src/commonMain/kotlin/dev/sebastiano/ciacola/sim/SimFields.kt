package dev.sebastiano.ciacola.sim

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Where a field acts: full strength at its centre, fading to nothing at [radius] along [curve]
 * (applied to the normalised distance `0..1`; the default is a linear fade).
 */
class SimFalloff(
    val centerX: Float,
    val centerY: Float,
    val radius: Float,
    val curve: (Float) -> Float = { it },
) {
    /** Weight in `0..1` at ([x], [y]). */
    fun weight(x: Float, y: Float): Float {
        if (radius <= 0f) return 0f
        val dx = x - centerX
        val dy = y - centerY
        val d2 = dx * dx + dy * dy
        if (d2 >= radius * radius) return 0f
        return (1f - curve(sqrt(d2) / radius)).coerceIn(0f, 1f)
    }
}

/**
 * A stackable field (Cavalry's particle modifiers and Forge fields). Each applies to the particles
 * of the emitters in [affects] (all when `null`), weighted by [falloff] (everywhere when `null`).
 * Accelerations are forces: they are divided by the system mass, like drag.
 */
abstract class SimField(
    val falloff: SimFalloff? = null,
    val affects: BooleanArray? = null,
) : SimForce {
    final override fun apply(store: ParticleStore, dt: Float, strength: Float, invMass: Float, context: SimForceContext) {
        prepare(context)
        val k0 = strength * invMass
        for (i in 0 until store.count) {
            val mask = affects
            if (mask != null) {
                val e = store.emitter[i]
                if (e !in mask.indices || !mask[e]) continue
            }
            val w = falloff?.weight(store.x[i], store.y[i]) ?: 1f
            if (w <= 0f) continue
            applyTo(store, i, dt, k0 * w, context)
        }
    }

    /** Called once per step before the particles. */
    protected open fun prepare(context: SimForceContext) = Unit

    /** Applies this field to particle [i] with weighted strength [k] (already divided by mass). */
    protected abstract fun applyTo(store: ParticleStore, i: Int, dt: Float, k: Float, context: SimForceContext)
}

/**
 * Constant push in [directionDeg] (0 = right, 90 = down) of [force] units/s² (Cavalry's Force
 * modifier and Direction field), plus [rotationalForce] degrees/s² of spin.
 */
class DirectionField(
    directionDeg: Float,
    val force: Float,
    val rotationalForce: Float = 0f,
    falloff: SimFalloff? = null,
    affects: BooleanArray? = null,
) : SimField(falloff, affects) {
    private val ax = cos(directionDeg * DEG) * force
    private val ay = sin(directionDeg * DEG) * force

    override fun applyTo(store: ParticleStore, i: Int, dt: Float, k: Float, context: SimForceContext) {
        store.vx[i] += ax * k * dt
        store.vy[i] += ay * k * dt
        if (rotationalForce != 0f) store.spin[i] += rotationalForce * k * dt
    }
}

/** Extra drag: velocity decays by `exp(-drag · dt)` per step (Cavalry's Drag field). */
class DragField(
    val drag: Float,
    falloff: SimFalloff? = null,
    affects: BooleanArray? = null,
) : SimField(falloff, affects) {
    override fun applyTo(store: ParticleStore, i: Int, dt: Float, k: Float, context: SimForceContext) {
        val f = exp(-drag * k * dt)
        store.vx[i] *= f
        store.vy[i] *= f
    }
}

/**
 * Keeps speed within [minSpeed]..[maxSpeed] units/s (Cavalry's Speed modifier and Forge's Maximum
 * Velocity). Strength blends between the free and the clamped speed. A particle at rest has no
 * direction and is left alone by [minSpeed].
 */
class SpeedField(
    val minSpeed: Float = 0f,
    val maxSpeed: Float = Float.POSITIVE_INFINITY,
    falloff: SimFalloff? = null,
    affects: BooleanArray? = null,
) : SimField(falloff, affects) {
    override fun applyTo(store: ParticleStore, i: Int, dt: Float, k: Float, context: SimForceContext) {
        val vx = store.vx[i]
        val vy = store.vy[i]
        val speed = sqrt(vx * vx + vy * vy)
        if (speed <= 1e-6f) return
        val target = speed.coerceIn(minSpeed, maxSpeed)
        if (target == speed) return
        val blend = k.coerceIn(0f, 1f)
        val f = (speed + (target - speed) * blend) / speed
        store.vx[i] = vx * f
        store.vy[i] = vy * f
    }
}

/**
 * Seeded, smoothly evolving swirl (Cavalry's Turbulence modifier): the curl of gradient noise, so
 * particles eddy without bunching up. [scale] is the eddy size in units, [force] the push in
 * units/s² and [evolution] how fast the pattern changes (noise cells per second).
 */
class TurbulenceField(
    val scale: Float,
    val force: Float,
    val evolution: Float = 0.5f,
    falloff: SimFalloff? = null,
    affects: BooleanArray? = null,
) : SimField(falloff, affects) {
    private val inv = if (scale > 0f) 1f / scale else 1f

    /** Noise table and scratch of one simulation (kept in its [SimForceContext]). */
    private class Local(val noise: GradientNoise) {
        var z = 0f
        val sample = FloatArray(3)
    }

    override fun prepare(context: SimForceContext) {
        val local = context.local as? Local
        val l = if (local == null || local.noise.seed != fieldSeed(context)) Local(GradientNoise(fieldSeed(context))) else local
        l.z = context.timeSec * evolution
        context.local = l
    }

    override fun applyTo(store: ParticleStore, i: Int, dt: Float, k: Float, context: SimForceContext) {
        val l = context.local as Local
        val sample = l.sample
        l.noise.sample(store.x[i] * inv, store.y[i] * inv, l.z, sample)
        // Curl of the noise potential: (dn/dy, -dn/dx).
        store.vx[i] += sample[2] * force * k * dt
        store.vy[i] += -sample[1] * force * k * dt
    }

    private fun fieldSeed(context: SimForceContext): Int = context.seed * 31 + context.fieldIndex + 0x7461
}

/**
 * Pulls particles toward ([x], [y]) with an acceleration of [force] per unit of distance, so the
 * pull grows with distance like Cavalry's Attractor field; a negative [force] repels.
 */
class AttractorField(
    val x: Float,
    val y: Float,
    val force: Float,
    falloff: SimFalloff? = null,
    affects: BooleanArray? = null,
) : SimField(falloff, affects) {
    override fun applyTo(store: ParticleStore, i: Int, dt: Float, k: Float, context: SimForceContext) {
        store.vx[i] += (x - store.x[i]) * force * k * dt
        store.vy[i] += (y - store.y[i]) * force * k * dt
    }
}

/**
 * Swirl around ([x], [y]) within [radius] (Cavalry's Vortex field): [spiral] units/s² along the
 * orbit, [centripetal] units/s² toward the centre (negative pushes out) and [angular] degrees/s²
 * of spin on each particle's own axis. Strength fades linearly to the radius unless a falloff is
 * given.
 */
class VortexField(
    val x: Float,
    val y: Float,
    val radius: Float,
    val spiral: Float,
    val centripetal: Float = 0f,
    val angular: Float = 0f,
    val clockwise: Boolean = true,
    falloff: SimFalloff? = null,
    affects: BooleanArray? = null,
) : SimField(falloff ?: SimFalloff(x, y, radius), affects) {
    override fun applyTo(store: ParticleStore, i: Int, dt: Float, k: Float, context: SimForceContext) {
        val dx = store.x[i] - x
        val dy = store.y[i] - y
        val d = sqrt(dx * dx + dy * dy)
        if (d > 1e-4f) {
            val nx = dx / d
            val ny = dy / d
            // Screen space has y down, so (-ny, nx) turns clockwise on screen.
            val tx = if (clockwise) -ny else ny
            val ty = if (clockwise) nx else -nx
            store.vx[i] += (tx * spiral - nx * centripetal) * k * dt
            store.vy[i] += (ty * spiral - ny * centripetal) * k * dt
        }
        if (angular != 0f) store.spin[i] += angular * k * dt
    }
}

/**
 * Makes particles follow a [path] (Cavalry's Path field). Farther than [captureMargin] from the
 * path, [capture] units/s² pull them onto it; within [flowMargin], [flow] units/s² push them along
 * it (each particle varied by ± [flowVariance], a fraction) and [damping] per second bleeds off
 * their sideways velocity so they stay in the stream.
 */
class PathField(
    val path: EmitterShape.Polyline,
    val capture: Float,
    val flow: Float,
    val captureMargin: Float = 0f,
    val flowMargin: Float = 40f,
    val flowVariance: Float = 0f,
    val damping: Float = 0f,
    falloff: SimFalloff? = null,
    affects: BooleanArray? = null,
) : SimField(falloff, affects) {
    private val index = PathIndex(path)

    override fun prepare(context: SimForceContext) {
        if (context.local !is FloatArray) context.local = FloatArray(4)
    }

    override fun applyTo(store: ParticleStore, i: Int, dt: Float, k: Float, context: SimForceContext) {
        val nearest = context.local as FloatArray
        val px = store.x[i]
        val py = store.y[i]
        if (!index.nearest(px, py, nearest)) return
        val dx = nearest[0] - px
        val dy = nearest[1] - py
        val d = sqrt(dx * dx + dy * dy)
        if (d > captureMargin && d > 1e-4f) {
            store.vx[i] += dx / d * capture * k * dt
            store.vy[i] += dy / d * capture * k * dt
        }
        if (d <= flowMargin) {
            val tx = nearest[2]
            val ty = nearest[3]
            val variance = if (flowVariance > 0f) {
                1f + flowVariance * SimRandom.signed(context.seed, store.emitter[i], store.serial[i], SimRandom.STREAM_FIELD + context.fieldIndex * 16)
            } else {
                1f
            }
            store.vx[i] += tx * flow * variance * k * dt
            store.vy[i] += ty * flow * variance * k * dt
            if (damping > 0f) {
                val along = store.vx[i] * tx + store.vy[i] * ty
                val sx = store.vx[i] - along * tx
                val sy = store.vy[i] - along * ty
                val f = 1f - exp(-damping * k * dt)
                store.vx[i] -= sx * f
                store.vy[i] -= sy * f
            }
        }
    }
}

/**
 * Steers each particle to its own target point (Cavalry's Goal modifier): a spring of [force] per
 * unit of distance with [damping] per second, so with enough damping particles settle on their
 * targets instead of orbiting them. Particles are dealt targets in a seeded shuffled order by
 * spawn serial, so neighbouring particles spread over the whole target set (for example the glyphs
 * of a word) and the assignment never changes between runs.
 *
 * @param targets interleaved `x, y` target points in node units.
 */
class GoalField(
    val targets: FloatArray,
    val force: Float,
    val damping: Float,
    falloff: SimFalloff? = null,
    affects: BooleanArray? = null,
) : SimField(falloff, affects) {
    private val count = targets.size / 2

    override fun prepare(context: SimForceContext) {
        // The context's seed and field index never change, so the order is dealt once per simulation.
        if (context.local !is IntArray) context.local = shuffled(count, context.seed * 31 + context.fieldIndex)
    }

    override fun applyTo(store: ParticleStore, i: Int, dt: Float, k: Float, context: SimForceContext) {
        if (count == 0) return
        val order = context.local as IntArray
        val slot = targetSlot(store.emitter[i], store.serial[i])
        val t = order[slot] * 2
        val ax = (targets[t] - store.x[i]) * force - store.vx[i] * damping
        val ay = (targets[t + 1] - store.y[i]) * force - store.vy[i] * damping
        store.vx[i] += ax * k * dt
        store.vy[i] += ay * k * dt
    }

    /** Index into the shuffled order for a particle: serials cycle over all targets. */
    private fun targetSlot(emitter: Int, serial: Int): Int {
        val n = (serial.toLong() + emitter.toLong() * 7919L) % count
        return n.toInt()
    }

    private companion object {
        fun shuffled(n: Int, seed: Int): IntArray {
            val a = IntArray(n) { it }
            for (i in n - 1 downTo 1) {
                val j = (SimRandom.unit(seed, 0x60a1, i) * (i + 1)).toInt().coerceAtMost(i)
                val tmp = a[i]
                a[i] = a[j]
                a[j] = tmp
            }
            return a
        }
    }
}

/**
 * Nearest-point queries on a polyline. A grid around the path stores, per cell, only the segments
 * that can be nearest to some point in that cell, so most queries test one or two segments;
 * points outside the grid fall back to testing every segment.
 */
internal class PathIndex(path: EmitterShape.Polyline) {
    /** Segments as `ax, ay, bx, by`. */
    private val seg: FloatArray
    private val segCount: Int
    private val originX: Float
    private val originY: Float
    private val cell: Float
    private val cols: Int
    private val rows: Int
    private val cellStart: IntArray
    private val cellItems: IntArray

    init {
        val pts = path.points
        val starts = path.contourStarts.toHashSet()
        val list = ArrayList<Float>()
        for (i in 1 until pts.size / 2) {
            if (i in starts) continue
            val ax = pts[(i - 1) * 2]
            val ay = pts[(i - 1) * 2 + 1]
            val bx = pts[i * 2]
            val by = pts[i * 2 + 1]
            if ((bx - ax) * (bx - ax) + (by - ay) * (by - ay) <= 1e-12f) continue
            list += ax; list += ay; list += bx; list += by
        }
        seg = list.toFloatArray()
        segCount = seg.size / 4
        var minX = 0f
        var minY = 0f
        var maxX = 0f
        var maxY = 0f
        if (segCount > 0) {
            minX = Float.POSITIVE_INFINITY; minY = Float.POSITIVE_INFINITY
            maxX = Float.NEGATIVE_INFINITY; maxY = Float.NEGATIVE_INFINITY
            for (k in seg.indices step 2) {
                minX = minOf(minX, seg[k]); maxX = maxOf(maxX, seg[k])
                minY = minOf(minY, seg[k + 1]); maxY = maxOf(maxY, seg[k + 1])
            }
        }
        val margin = maxOf(maxX - minX, maxY - minY) * 0.5f + GRID_MARGIN
        originX = minX - margin
        originY = minY - margin
        val w = maxX - minX + 2 * margin
        val h = maxY - minY + 2 * margin
        cell = maxOf(MIN_CELL, sqrt(w * h / MAX_CELLS))
        cols = if (segCount > 0) (w / cell).toInt() + 1 else 0
        rows = if (segCount > 0) (h / cell).toInt() + 1 else 0
        cellStart = IntArray(cols * rows + 1)
        val items = ArrayList<Int>()
        val dist = FloatArray(segCount)
        val halfDiagonal = cell * 0.70710677f
        for (r in 0 until rows) for (c in 0 until cols) {
            val cx = originX + (c + 0.5f) * cell
            val cy = originY + (r + 0.5f) * cell
            var nearestD = Float.POSITIVE_INFINITY
            for (s in 0 until segCount) {
                dist[s] = sqrt(distance2(s, cx, cy))
                if (dist[s] < nearestD) nearestD = dist[s]
            }
            // A segment can only be nearest to a point in the cell if it is within two half
            // diagonals of the centre's nearest distance.
            val limit = nearestD + 2f * halfDiagonal
            for (s in 0 until segCount) if (dist[s] <= limit) items += s
            cellStart[r * cols + c + 1] = items.size
        }
        cellItems = items.toIntArray()
    }

    private fun distance2(s: Int, px: Float, py: Float): Float {
        val ax = seg[s * 4]
        val ay = seg[s * 4 + 1]
        val sx = seg[s * 4 + 2] - ax
        val sy = seg[s * 4 + 3] - ay
        val t = (((px - ax) * sx + (py - ay) * sy) / (sx * sx + sy * sy)).coerceIn(0f, 1f)
        val qx = ax + sx * t - px
        val qy = ay + sy * t - py
        return qx * qx + qy * qy
    }

    /**
     * Nearest point to ([px], [py]): writes `x, y, tangentX, tangentY` (unit tangent along the
     * path's direction) into [out]; returns `false` for a path without segments.
     */
    fun nearest(px: Float, py: Float, out: FloatArray): Boolean {
        if (segCount == 0) return false
        val c = floor((px - originX) / cell).toInt()
        val r = floor((py - originY) / cell).toInt()
        var best = Float.POSITIVE_INFINITY
        if (c in 0 until cols && r in 0 until rows) {
            val i = r * cols + c
            for (k in cellStart[i] until cellStart[i + 1]) best = closer(cellItems[k], px, py, best, out)
        } else {
            for (s in 0 until segCount) best = closer(s, px, py, best, out)
        }
        return true
    }

    private fun closer(s: Int, px: Float, py: Float, best: Float, out: FloatArray): Float {
        val ax = seg[s * 4]
        val ay = seg[s * 4 + 1]
        val sx = seg[s * 4 + 2] - ax
        val sy = seg[s * 4 + 3] - ay
        val len2 = sx * sx + sy * sy
        val t = (((px - ax) * sx + (py - ay) * sy) / len2).coerceIn(0f, 1f)
        val qx = ax + sx * t
        val qy = ay + sy * t
        val d2 = (px - qx) * (px - qx) + (py - qy) * (py - qy)
        if (d2 >= best) return best
        val len = sqrt(len2)
        out[0] = qx
        out[1] = qy
        out[2] = sx / len
        out[3] = sy / len
        return d2
    }

    private companion object {
        const val GRID_MARGIN = 256f
        const val MIN_CELL = 8f
        const val MAX_CELLS = 4096f
    }
}

/**
 * Seeded 3D gradient noise with analytic x/y derivatives. [sample] writes `value, d/dx, d/dy`.
 */
internal class GradientNoise(val seed: Int) {
    private val perm = IntArray(512)

    init {
        val p = IntArray(256) { it }
        for (i in 255 downTo 1) {
            val j = (SimRandom.unit(seed, 0x4e01, i) * (i + 1)).toInt().coerceAtMost(i)
            val tmp = p[i]
            p[i] = p[j]
            p[j] = tmp
        }
        for (i in 0 until 512) perm[i] = p[i and 255]
    }

    fun sample(x: Float, y: Float, z: Float, out: FloatArray) {
        val fx = floor(x)
        val fy = floor(y)
        val fz = floor(z)
        val ix = fx.toInt() and 255
        val iy = fy.toInt() and 255
        val iz = fz.toInt() and 255
        val rx = x - fx
        val ry = y - fy
        val rz = z - fz
        val u = fade(rx)
        val v = fade(ry)
        val w = fade(rz)
        val du = dfade(rx)
        val dv = dfade(ry)
        val a = perm[ix] + iy
        val b = perm[ix + 1] + iy
        val aa = perm[a] + iz
        val ab = perm[a + 1] + iz
        val ba = perm[b] + iz
        val bb = perm[b + 1] + iz
        var n = 0f
        var nx = 0f
        var ny = 0f
        for (c in 0 until 8) {
            val cx = c and 1
            val cy = (c shr 1) and 1
            val cz = (c shr 2) and 1
            val base = if (cx == 0) (if (cy == 0) aa else ab) else (if (cy == 0) ba else bb)
            val g = (perm[base + cz] and 15) * 3
            val gx = GRAD[g]
            val gy = GRAD[g + 1]
            val gz = GRAD[g + 2]
            val dot = gx * (rx - cx) + gy * (ry - cy) + gz * (rz - cz)
            val wx = if (cx == 1) u else 1f - u
            val wy = if (cy == 1) v else 1f - v
            val wz = if (cz == 1) w else 1f - w
            val dwx = if (cx == 1) du else -du
            val dwy = if (cy == 1) dv else -dv
            n += wx * wy * wz * dot
            nx += (dwx * wy * dot + wx * wy * gx) * wz
            ny += (wx * dwy * dot + wx * wy * gy) * wz
        }
        out[0] = n
        out[1] = nx
        out[2] = ny
    }

    private fun fade(t: Float): Float = t * t * t * (t * (t * 6f - 15f) + 10f)

    private fun dfade(t: Float): Float = 30f * t * t * (t * (t - 2f) + 1f)

    private companion object {
        val GRAD = floatArrayOf(
            1f, 1f, 0f, -1f, 1f, 0f, 1f, -1f, 0f, -1f, -1f, 0f,
            1f, 0f, 1f, -1f, 0f, 1f, 1f, 0f, -1f, -1f, 0f, -1f,
            0f, 1f, 1f, 0f, -1f, 1f, 0f, 1f, -1f, 0f, -1f, -1f,
            // Improved noise pads the 12 edge gradients to 16 so a mask can pick one.
            1f, 1f, 0f, -1f, 1f, 0f, 0f, -1f, 1f, 0f, -1f, -1f,
        )
    }
}

private const val DEG = (kotlin.math.PI / 180.0).toFloat()
