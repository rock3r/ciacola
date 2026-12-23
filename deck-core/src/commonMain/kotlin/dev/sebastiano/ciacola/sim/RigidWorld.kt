package dev.sebastiano.ciacola.sim

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One rigid body. Positions are in slide units (y down), angles in degrees, velocities per second.
 *
 * @property density mass per unit of area (only ratios matter).
 * @property friction Coulomb friction, mixed between two bodies as `sqrt(a * b)`.
 * @property restitution bounciness `0..1`; the larger of two bodies' values wins.
 * @property linearDamping / angularDamping per-second velocity decay (Forge's position and
 *   rotation damping).
 * @property category / mask collision groups: two bodies collide when each one's category is in
 *   the other's mask.
 * @property held a held body stays where it is and takes no part in the simulation until a
 *   [SimEvent.Release] lets it go (with its starting velocity and spin).
 */
data class BodyDef(
    val shape: BodyShape,
    val dynamic: Boolean = true,
    val x: Float = 0f,
    val y: Float = 0f,
    val angleDeg: Float = 0f,
    val vx: Float = 0f,
    val vy: Float = 0f,
    val spinDegPerSec: Float = 0f,
    val density: Float = 1f,
    val friction: Float = 0.4f,
    val restitution: Float = 0.1f,
    val linearDamping: Float = 0f,
    val angularDamping: Float = 0f,
    val maxSpeed: Float = Float.POSITIVE_INFINITY,
    val category: Int = 1,
    val mask: Int = -1,
    val held: Boolean = false,
    /** What happens when this body starts touching another body or the ground, or `null` for nothing. */
    val onHit: HitEvent? = null,
)

/**
 * A body's collision event (Cavalry's Impulse Collision Event): when the body starts touching another
 * body or the ground, its velocity gains ([impulseX], [impulseY]) units/s plus [bounceFactor] times
 * its velocity after the bounce, and its spin gains [spinDegPerSec]. [collisions] picks which of the
 * body's collisions (0 = the first) trigger the event; `null` means every one. Every collision is
 * counted in [RigidState.hits]; triggering ones also set [RigidState.eventStep] and
 * [RigidState.eventIndex], which renderers use for colour and opacity changes.
 */
data class HitEvent(
    val collisions: Set<Int>? = null,
    val impulseX: Float = 0f,
    val impulseY: Float = 0f,
    val bounceFactor: Float = 0f,
    val spinDegPerSec: Float = 0f,
)

/** A constraint between bodies (Forge's Pin and Distance constraints). */
sealed interface JointDef {
    /** Pins body [body]'s local point ([localX], [localY]) to where it starts in the world. */
    data class Pin(val body: Int, val localX: Float = 0f, val localY: Float = 0f) : JointDef

    /**
     * Keeps body [a]'s local anchor and body [b]'s local anchor (or, with `b = -1`, the world point
     * ([bx], [by])) at their starting distance.
     */
    data class Distance(
        val a: Int,
        val b: Int,
        val ax: Float = 0f,
        val ay: Float = 0f,
        val bx: Float = 0f,
        val by: Float = 0f,
    ) : JointDef
}

/** Forge's Ground Mode. */
enum class GroundMode { Off, Bottom, Edges }

/**
 * A rigid-body world: [bodies] in declaration order (which is also the deterministic solve order),
 * plus ground walls for [ground] around a [width] × [height] frame.
 */
data class RigidWorldConfig(
    val bodies: List<BodyDef> = emptyList(),
    val joints: List<JointDef> = emptyList(),
    val ground: GroundMode = GroundMode.Off,
    val width: Float = 1920f,
    val height: Float = 1080f,
    val groundFriction: Float = 0.6f,
    val groundRestitution: Float = 0.1f,
    val velocityIterations: Int = 8,
)

/** Mutable state of a [RigidWorld]: body poses and velocities, plus the warm-start contact cache. */
class RigidState internal constructor(val count: Int, val jointCount: Int = 0) {
    val x = FloatArray(count)
    val y = FloatArray(count)

    /** Angle in radians. */
    val angle = FloatArray(count)
    val vx = FloatArray(count)
    val vy = FloatArray(count)

    /** Angular velocity in radians per second. */
    val w = FloatArray(count)
    val held = BooleanArray(count)

    /** Joints a [SimEvent.BreakJoints] has broken; they no longer constrain anything. */
    val jointBroken = BooleanArray(jointCount)

    /** How many collisions each body has started. */
    val hits = IntArray(count)

    /** The [steps] count at each body's last triggering collision event, or -1. */
    val eventStep = IntArray(count) { -1 }

    /** The collision number (0 = first) of each body's last triggering collision event. */
    val eventIndex = IntArray(count)

    /** Steps taken since the initial state. */
    var steps: Int = 0
        internal set
    internal val arbiters = ArrayList<Arbiter>()

    internal fun copyFrom(o: RigidState) {
        o.x.copyInto(x); o.y.copyInto(y); o.angle.copyInto(angle)
        o.vx.copyInto(vx); o.vy.copyInto(vy); o.w.copyInto(w); o.held.copyInto(held)
        o.hits.copyInto(hits); o.eventStep.copyInto(eventStep); o.eventIndex.copyInto(eventIndex)
        o.jointBroken.copyInto(jointBroken)
        steps = o.steps
        arbiters.clear()
        for (a in o.arbiters) arbiters += a.copy()
    }

    /** Order-sensitive hash of every pose, velocity and cached impulse, for determinism tests. */
    fun contentHash(): Long {
        var h = count.toLong()
        fun mix(v: Float) {
            h = h * 1_000_003L + v.toRawBits()
        }
        for (i in 0 until count) {
            mix(x[i]); mix(y[i]); mix(angle[i]); mix(vx[i]); mix(vy[i]); mix(w[i])
            h = h * 31 + if (held[i]) 1 else 0
            h = (h * 31 + hits[i]) * 31 + eventStep[i]
        }
        for (broken in jointBroken) h = h * 31 + if (broken) 1 else 0
        h = h * 31 + steps
        for (a in arbiters) {
            h = h * 31 + a.key
            for (k in 0 until a.count) {
                mix(a.pn[k]); mix(a.pt[k])
            }
        }
        return h
    }
}

/** Contact cache entry between two bodies, keeping accumulated impulses for warm starting. */
internal class Arbiter(val key: Long, val a: Int, val b: Int) {
    var count = 0
    var nx = 0f
    var ny = 0f
    var friction = 0f
    var restitution = 0f

    /** Whether this contact has already counted as a collision (it stays counted while it touches). */
    var hit = false

    /** Whether this contact counted, stopped touching, and so needs a real impact to count again. */
    var rearmed = false

    /** The fastest normal approach speed among touching points this step (negative when closing). */
    var approach = 0f
    val px = FloatArray(2)
    val py = FloatArray(2)
    val sep = FloatArray(2)
    val feature = IntArray(2)
    val pn = FloatArray(2)
    val pt = FloatArray(2)

    // Per-step solver data.
    val massN = FloatArray(2)
    val massT = FloatArray(2)
    val bias = FloatArray(2)
    val r1x = FloatArray(2)
    val r1y = FloatArray(2)
    val r2x = FloatArray(2)
    val r2y = FloatArray(2)

    fun copy(): Arbiter = Arbiter(key, a, b).also { c ->
        c.count = count; c.nx = nx; c.ny = ny; c.friction = friction; c.restitution = restitution; c.hit = hit
        c.rearmed = rearmed; c.approach = approach
        px.copyInto(c.px); py.copyInto(c.py); sep.copyInto(c.sep); feature.copyInto(c.feature)
        pn.copyInto(c.pn); pt.copyInto(c.pt)
    }
}

/**
 * Deterministic 2D rigid-body solver: sequential impulses with warm starting and Baumgarte
 * position correction (after Box2D Lite), stepped at the simulation's fixed rate. Bodies are solved
 * in declaration order and contacts in body-pair order, so the same inputs always give
 * bit-identical results.
 */
class RigidWorld(val config: RigidWorldConfig) {
    /** Declared bodies followed by the ground walls. */
    val bodies: List<BodyDef> = config.bodies + groundWalls(config)
    val count: Int = bodies.size
    private val invMass = FloatArray(count)
    private val invInertia = FloatArray(count)
    private val collide = Collide()
    private val manifold = Manifold()
    private val xfA = Xf()
    private val xfB = Xf()
    private val minX = FloatArray(count)
    private val maxX = FloatArray(count)
    private val minY = FloatArray(count)
    private val maxY = FloatArray(count)
    private var order = IntArray(count) { it }
    private val joints: List<JointRuntime>
    private val carryN = FloatArray(2)
    private val carryT = FloatArray(2)
    private val nextArbiters = ArrayList<Arbiter>()

    init {
        for ((i, b) in bodies.withIndex()) {
            if (b.dynamic && b.shape.area > 0f) {
                val m = b.shape.area * b.density.coerceAtLeast(1e-6f)
                invMass[i] = 1f / m
                invInertia[i] = 1f / (b.shape.areaInertia * b.density.coerceAtLeast(1e-6f)).coerceAtLeast(1e-6f)
            }
        }
        joints = config.joints.map { JointRuntime(it) }
    }

    /** The starting state: every body at its declared pose. */
    fun initialState(): RigidState {
        val s = RigidState(count, joints.size)
        for ((i, b) in bodies.withIndex()) {
            s.x[i] = b.x
            s.y[i] = b.y
            s.angle[i] = b.angleDeg * DEG
            s.held[i] = b.held
            if (!b.held) {
                s.vx[i] = b.vx
                s.vy[i] = b.vy
                s.w[i] = b.spinDegPerSec * DEG
            }
        }
        for (j in joints) j.capture(s)
        return s
    }

    fun snapshot(state: RigidState): RigidState = RigidState(count, joints.size).also { it.copyFrom(state) }

    /** Breaks joint [index] for good: from the next step it no longer constrains its bodies. */
    fun breakJoint(state: RigidState, index: Int) {
        if (index in state.jointBroken.indices) state.jointBroken[index] = true
    }

    /** Lets held body [index] go with its declared starting velocity and spin. */
    fun release(state: RigidState, index: Int) {
        if (index !in 0 until count || !state.held[index]) return
        val b = bodies[index]
        state.held[index] = false
        state.vx[index] = b.vx
        state.vy[index] = b.vy
        state.w[index] = b.spinDegPerSec * DEG
    }

    private fun simulated(state: RigidState, i: Int): Boolean = !state.held[i]

    private fun moving(state: RigidState, i: Int): Boolean = invMass[i] > 0f && !state.held[i]

    /** Advances [state] by [dt] seconds under gravity ([gx], [gy]). */
    fun step(state: RigidState, dt: Float, gx: Float, gy: Float) {
        if (count == 0) return
        val invDt = 1f / dt
        findContacts(state)
        // Integrate forces.
        for (i in 0 until count) {
            if (!moving(state, i)) continue
            val b = bodies[i]
            state.vx[i] += gx * dt
            state.vy[i] += gy * dt
            if (b.linearDamping > 0f) {
                val f = 1f / (1f + dt * b.linearDamping)
                state.vx[i] *= f
                state.vy[i] *= f
            }
            if (b.angularDamping > 0f) state.w[i] *= 1f / (1f + dt * b.angularDamping)
        }
        for (arb in state.arbiters) preStep(state, arb, invDt)
        for (arb in state.arbiters) warmStart(state, arb)
        for ((k, j) in joints.withIndex()) if (!state.jointBroken[k]) j.preStep(state, invDt)
        repeat(config.velocityIterations.coerceAtLeast(1)) {
            for ((k, j) in joints.withIndex()) if (!state.jointBroken[k]) j.apply(state)
            for (arb in state.arbiters) applyImpulse(state, arb)
        }
        state.steps++
        // A touching contact that pushes for the first time is a new collision, in body-pair order.
        // Speculative contacts push before the bodies meet, so they wait until a point is within
        // SLOP, the same contact test restitution uses. A contact that stops touching re-arms, even
        // while a small hop keeps it inside the speculative margin, but then only a real impact
        // (faster than BOUNCE_THRESHOLD, as for restitution) counts again: pushing a fast landing
        // back out can lift a body just past SLOP, and settling back is not a new collision.
        for (arb in state.arbiters) {
            var pn = 0f
            var touching = false
            for (k in 0 until arb.count) {
                pn += arb.pn[k]
                if (arb.sep[k] <= SLOP) touching = true
            }
            if (!touching) {
                if (arb.hit) arb.rearmed = true
                arb.hit = false
                continue
            }
            if (arb.hit || pn <= 0f) continue
            if (arb.rearmed && arb.approach >= -BOUNCE_THRESHOLD) continue
            arb.rearmed = false
            arb.hit = true
            onHit(state, arb.a)
            onHit(state, arb.b)
        }
        for (i in 0 until count) {
            if (!moving(state, i)) continue
            val limit = bodies[i].maxSpeed
            if (limit.isFinite()) {
                val sp = sqrt(state.vx[i] * state.vx[i] + state.vy[i] * state.vy[i])
                if (sp > limit) {
                    state.vx[i] *= limit / sp
                    state.vy[i] *= limit / sp
                }
            }
            state.x[i] += state.vx[i] * dt
            state.y[i] += state.vy[i] * dt
            state.angle[i] += state.w[i] * dt
        }
    }

    private fun onHit(state: RigidState, i: Int) {
        // Ground walls do not count their own collisions.
        if (i >= config.bodies.size) return
        val index = state.hits[i]++
        val event = bodies[i].onHit ?: return
        if (event.collisions != null && index !in event.collisions) return
        state.eventStep[i] = state.steps
        state.eventIndex[i] = index
        if (!moving(state, i)) return
        state.vx[i] += event.impulseX + state.vx[i] * event.bounceFactor
        state.vy[i] += event.impulseY + state.vy[i] * event.bounceFactor
        state.w[i] += event.spinDegPerSec * DEG
    }

    private fun findContacts(state: RigidState) {
        var n = 0
        for (i in 0 until count) {
            if (!simulated(state, i)) continue
            val r = bodies[i].shape.boundingRadius + Collide.SPECULATIVE
            minX[i] = state.x[i] - r
            maxX[i] = state.x[i] + r
            minY[i] = state.y[i] - r
            maxY[i] = state.y[i] + r
            order[n++] = i
        }
        // Sweep and prune along x. Insertion sort keeps nearly sorted orders cheap and is stable.
        for (k in 1 until n) {
            val v = order[k]
            var j = k - 1
            while (j >= 0 && (minX[order[j]] > minX[v] || (minX[order[j]] == minX[v] && order[j] > v))) {
                order[j + 1] = order[j]
                j--
            }
            order[j + 1] = v
        }
        val previous = state.arbiters
        val next = nextArbiters
        next.clear()
        for (p in 0 until n) {
            val i = order[p]
            for (q in p + 1 until n) {
                val j = order[q]
                if (minX[j] > maxX[i]) break
                if (minY[j] > maxY[i] || maxY[j] < minY[i]) continue
                if (invMass[i] == 0f && invMass[j] == 0f) continue
                val a = min(i, j)
                val b = max(i, j)
                val ba = bodies[a]
                val bb = bodies[b]
                if (ba.category and bb.mask == 0 || bb.category and ba.mask == 0) continue
                xfA.set(state.x[a], state.y[a], state.angle[a])
                xfB.set(state.x[b], state.y[b], state.angle[b])
                if (!collide.shapes(ba.shape, xfA, bb.shape, xfB, manifold)) continue
                val key = a.toLong() * count + b
                val old = findArbiter(previous, key)
                // Carry accumulated impulses over to matching contact points (warm starting).
                for (k in 0 until manifold.count) {
                    var pn = 0f
                    var pt = 0f
                    if (old != null) {
                        for (o in 0 until old.count) {
                            if (old.feature[o] == manifold.feature[k]) {
                                pn = old.pn[o]
                                pt = old.pt[o]
                            }
                        }
                    }
                    carryN[k] = pn
                    carryT[k] = pt
                }
                // Reuse the old entry to avoid garbage every step.
                val arb = old ?: Arbiter(key, a, b)
                arb.count = manifold.count
                arb.nx = manifold.normalX
                arb.ny = manifold.normalY
                arb.friction = sqrt(ba.friction * bb.friction)
                arb.restitution = max(ba.restitution, bb.restitution)
                for (k in 0 until manifold.count) {
                    arb.px[k] = manifold.px[k]
                    arb.py[k] = manifold.py[k]
                    arb.sep[k] = manifold.separation[k]
                    arb.feature[k] = manifold.feature[k]
                    arb.pn[k] = carryN[k]
                    arb.pt[k] = carryT[k]
                }
                next += arb
            }
        }
        next.sortBy { it.key }
        previous.clear()
        previous.addAll(next)
        next.clear()
    }

    private var gridStart = IntArray(0)
    private var gridItems = IntArray(0)
    private val bigBodies = IntArray(count)
    private val xfP = Xf()
    private val push = FloatArray(3)

    /**
     * Pushes particles out of the simulated bodies and ground walls and bounces them: the normal
     * speed relative to the body is reflected with [bounce] and the sliding speed loses
     * [friction]. Particles do not push bodies back. A particle's radius is half its size.
     */
    fun collideParticles(state: RigidState, store: ParticleStore, bounce: Float, friction: Float) {
        if (count == 0 || store.count == 0) return
        // The particles' extent, grown by the largest particle radius: bodies outside it are skipped,
        // so the grid never covers more than the region particles can touch.
        var maxPr = 0f
        var px0 = Float.POSITIVE_INFINITY
        var py0 = Float.POSITIVE_INFINITY
        var px1 = Float.NEGATIVE_INFINITY
        var py1 = Float.NEGATIVE_INFINITY
        for (p in 0 until store.count) {
            maxPr = max(maxPr, store.size[p] * 0.5f)
            px0 = min(px0, store.x[p]); px1 = max(px1, store.x[p])
            py0 = min(py0, store.y[p]); py1 = max(py1, store.y[p])
        }
        // Bucket ordinary bodies, grown by maxPr so a particle's own cell holds every body it can
        // touch; huge ones (walls) are checked against every particle.
        var big = 0
        var gx0 = Float.POSITIVE_INFINITY
        var gy0 = Float.POSITIVE_INFINITY
        var gx1 = Float.NEGATIVE_INFINITY
        var gy1 = Float.NEGATIVE_INFINITY
        for (i in 0 until count) {
            // Held bodies wait without colliding; a body in no group (category 0, like an attached
            // placeholder) collides with nothing, particles included.
            if (state.held[i] || bodies[i].category == 0) continue
            val r = bodies[i].shape.boundingRadius
            if (r > BIG_BODY) {
                bigBodies[big++] = i
                continue
            }
            val reach = r + maxPr
            if (state.x[i] + reach < px0 || state.x[i] - reach > px1 || state.y[i] + reach < py0 || state.y[i] - reach > py1) continue
            gx0 = min(gx0, state.x[i] - reach); gx1 = max(gx1, state.x[i] + reach)
            gy0 = min(gy0, state.y[i] - reach); gy1 = max(gy1, state.y[i] + reach)
        }
        val hasGrid = gx0 <= gx1
        if (hasGrid) {
            gx0 = max(gx0, px0); gx1 = min(gx1, px1)
            gy0 = max(gy0, py0); gy1 = min(gy1, py1)
        }
        // Cells grow when particles spread far, so the grid stays at most MAX_PARTICLE_CELLS.
        val cell = if (hasGrid) {
            max(PARTICLE_CELL, sqrt((gx1 - gx0 + PARTICLE_CELL) * (gy1 - gy0 + PARTICLE_CELL) / MAX_PARTICLE_CELLS))
        } else {
            PARTICLE_CELL
        }
        val cols = if (hasGrid) ((gx1 - gx0) / cell).toInt() + 1 else 0
        val rows = if (hasGrid) ((gy1 - gy0) / cell).toInt() + 1 else 0
        if (hasGrid) {
            if (gridStart.size < cols * rows + 1) gridStart = IntArray(cols * rows + 1)
            gridStart.fill(0, 0, cols * rows + 1)
            // Count, then fill, keeping body order inside each cell.
            for (pass in 0..1) {
                var total = 0
                if (pass == 1) {
                    for (c in 0 until cols * rows) {
                        val n = gridStart[c]
                        gridStart[c] = total
                        total += n
                    }
                    gridStart[cols * rows] = total
                    if (gridItems.size < total) gridItems = IntArray(total)
                }
                val fill = if (pass == 1) gridStart.copyOf(cols * rows) else null
                for (i in 0 until count) {
                    if (state.held[i] || bodies[i].category == 0) continue
                    val r = bodies[i].shape.boundingRadius
                    if (r > BIG_BODY) continue
                    val reach = r + maxPr
                    if (state.x[i] + reach < gx0 || state.x[i] - reach > gx1 || state.y[i] + reach < gy0 || state.y[i] - reach > gy1) continue
                    val c0 = floor((state.x[i] - reach - gx0) / cell).toInt().coerceIn(0, cols - 1)
                    val c1 = floor((state.x[i] + reach - gx0) / cell).toInt().coerceIn(0, cols - 1)
                    val r0 = floor((state.y[i] - reach - gy0) / cell).toInt().coerceIn(0, rows - 1)
                    val r1 = floor((state.y[i] + reach - gy0) / cell).toInt().coerceIn(0, rows - 1)
                    for (rr in r0..r1) for (cc in c0..c1) {
                        val k = rr * cols + cc
                        if (fill == null) gridStart[k]++ else gridItems[fill[k]++] = i
                    }
                }
            }
        }
        for (p in 0 until store.count) {
            val pr = store.size[p] * 0.5f
            if (hasGrid) {
                val c = floor((store.x[p] - gx0) / cell).toInt()
                val r = floor((store.y[p] - gy0) / cell).toInt()
                if (c in 0 until cols && r in 0 until rows) {
                    val k = r * cols + c
                    for (j in gridStart[k] until gridStart[k + 1]) {
                        bounceParticle(state, gridItems[j], store, p, pr, bounce, friction)
                    }
                }
            }
            // Walls last, so a particle squeezed under a body still ends up above the ground.
            for (k in 0 until big) bounceParticle(state, bigBodies[k], store, p, pr, bounce, friction)
        }
    }

    private fun bounceParticle(s: RigidState, b: Int, store: ParticleStore, p: Int, pr: Float, bounce: Float, friction: Float) {
        val px = store.x[p]
        val py = store.y[p]
        val shape = bodies[b].shape
        val reach = shape.boundingRadius + pr
        val dx = px - s.x[b]
        val dy = py - s.y[b]
        if (dx * dx + dy * dy > reach * reach) return
        if (!penetration(shape, s, b, px, py, pr)) return
        val nx = push[0]
        val ny = push[1]
        store.x[p] = px + nx * push[2]
        store.y[p] = py + ny * push[2]
        // Velocity of the body's surface at the particle.
        val bvx = s.vx[b] - s.w[b] * dy
        val bvy = s.vy[b] + s.w[b] * dx
        val rvx = store.vx[p] - bvx
        val rvy = store.vy[p] - bvy
        val vn = rvx * nx + rvy * ny
        if (vn >= 0f) return
        val tx = rvx - vn * nx
        val ty = rvy - vn * ny
        val keep = 1f - friction.coerceIn(0f, 1f)
        store.vx[p] = bvx + tx * keep - vn * bounce * nx
        store.vy[p] = bvy + ty * keep - vn * bounce * ny
    }

    /** Writes the outward normal and push depth into [push] when the particle overlaps body [b]. */
    private fun penetration(shape: BodyShape, s: RigidState, b: Int, px: Float, py: Float, pr: Float): Boolean {
        when (shape) {
            is BodyShape.Circle -> {
                val dx = px - s.x[b]
                val dy = py - s.y[b]
                val d = sqrt(dx * dx + dy * dy)
                val depth = shape.radius + pr - d
                if (depth <= 0f) return false
                if (d > 1e-6f) {
                    push[0] = dx / d; push[1] = dy / d
                } else {
                    push[0] = 0f; push[1] = -1f
                }
                push[2] = depth
                return true
            }
            is BodyShape.Polygon -> {
                xfP.set(s.x[b], s.y[b], s.angle[b])
                val dx = px - s.x[b]
                val dy = py - s.y[b]
                val lx = xfP.c * dx + xfP.s * dy
                val ly = -xfP.s * dx + xfP.c * dy
                if (shape.count == 2) return segmentPenetration(shape, lx, ly, pr)
                var best = -Float.MAX_VALUE
                var edge = 0
                for (i in 0 until shape.count) {
                    val sep = shape.nx[i] * (lx - shape.x[i]) + shape.ny[i] * (ly - shape.y[i])
                    if (sep > best) {
                        best = sep
                        edge = i
                    }
                }
                if (best >= pr) return false
                var nx = shape.nx[edge]
                var ny = shape.ny[edge]
                var depth = pr - best
                if (best > 0f) {
                    // Outside: the closest point is on the most separating edge, or one of its corners.
                    val ax = shape.x[edge]
                    val ay = shape.y[edge]
                    val ex = shape.x[(edge + 1) % shape.count] - ax
                    val ey = shape.y[(edge + 1) % shape.count] - ay
                    val len2 = ex * ex + ey * ey
                    val t = if (len2 > 0f) (((lx - ax) * ex + (ly - ay) * ey) / len2).coerceIn(0f, 1f) else 0f
                    val ox = lx - (ax + ex * t)
                    val oy = ly - (ay + ey * t)
                    val d = sqrt(ox * ox + oy * oy)
                    if (d >= pr) return false
                    if (d > 1e-6f) {
                        nx = ox / d
                        ny = oy / d
                    }
                    depth = pr - d
                }
                push[0] = xfP.rx(nx, ny)
                push[1] = xfP.ry(nx, ny)
                push[2] = depth
                return true
            }
        }
    }

    /**
     * Penetration of a particle at local ([lx], [ly]) into a two-sided segment: pushed away from the
     * closest point on it, or along the segment's normal when the centre lies on the segment itself.
     * Expects [xfP] to hold the segment body's transform.
     */
    private fun segmentPenetration(shape: BodyShape.Polygon, lx: Float, ly: Float, pr: Float): Boolean {
        val ax = shape.x[0]
        val ay = shape.y[0]
        val ex = shape.x[1] - ax
        val ey = shape.y[1] - ay
        val len2 = ex * ex + ey * ey
        val t = if (len2 > 0f) (((lx - ax) * ex + (ly - ay) * ey) / len2).coerceIn(0f, 1f) else 0f
        val ox = lx - (ax + ex * t)
        val oy = ly - (ay + ey * t)
        val d = sqrt(ox * ox + oy * oy)
        if (d >= pr) return false
        var nx: Float
        var ny: Float
        if (d > 1e-6f) {
            nx = ox / d
            ny = oy / d
        } else {
            nx = shape.nx[0]
            ny = shape.ny[0]
        }
        push[0] = xfP.rx(nx, ny)
        push[1] = xfP.ry(nx, ny)
        push[2] = pr - d
        return true
    }

    private fun findArbiter(list: List<Arbiter>, key: Long): Arbiter? {
        var lo = 0
        var hi = list.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val k = list[mid].key
            when {
                k < key -> lo = mid + 1
                k > key -> hi = mid - 1
                else -> return list[mid]
            }
        }
        return null
    }

    private fun preStep(s: RigidState, arb: Arbiter, invDt: Float) {
        val a = arb.a
        val b = arb.b
        val ima = if (moving(s, a)) invMass[a] else 0f
        val imb = if (moving(s, b)) invMass[b] else 0f
        val iia = if (moving(s, a)) invInertia[a] else 0f
        val iib = if (moving(s, b)) invInertia[b] else 0f
        val nx = arb.nx
        val ny = arb.ny
        val tx = -ny
        val ty = nx
        arb.approach = 0f
        for (k in 0 until arb.count) {
            val r1x = arb.px[k] - s.x[a]
            val r1y = arb.py[k] - s.y[a]
            val r2x = arb.px[k] - s.x[b]
            val r2y = arb.py[k] - s.y[b]
            arb.r1x[k] = r1x; arb.r1y[k] = r1y; arb.r2x[k] = r2x; arb.r2y[k] = r2y
            val rn1 = r1x * ny - r1y * nx
            val rn2 = r2x * ny - r2y * nx
            arb.massN[k] = 1f / (ima + imb + iia * rn1 * rn1 + iib * rn2 * rn2).coerceAtLeast(1e-12f)
            val rt1 = r1x * ty - r1y * tx
            val rt2 = r2x * ty - r2y * tx
            arb.massT[k] = 1f / (ima + imb + iia * rt1 * rt1 + iib * rt2 * rt2).coerceAtLeast(1e-12f)
            val sep = arb.sep[k]
            var bias = if (sep > 0f) -sep * invDt else -BIAS_FACTOR * invDt * min(0f, sep + SLOP)
            // Bounce: aim for the reflected approach speed.
            val dvx = s.vx[b] - s.w[b] * r2y - s.vx[a] + s.w[a] * r1y
            val dvy = s.vy[b] + s.w[b] * r2x - s.vy[a] - s.w[a] * r1x
            val vn = dvx * nx + dvy * ny
            if (sep <= SLOP) arb.approach = min(arb.approach, vn)
            if (sep <= SLOP && vn < -BOUNCE_THRESHOLD) bias = max(bias, -arb.restitution * vn)
            arb.bias[k] = bias
        }
    }

    /**
     * Re-applies last step's impulses. Runs after every contact's [preStep], so the bounce targets
     * above see the velocities before any warm starting.
     */
    private fun warmStart(s: RigidState, arb: Arbiter) {
        val a = arb.a
        val b = arb.b
        val ima = if (moving(s, a)) invMass[a] else 0f
        val imb = if (moving(s, b)) invMass[b] else 0f
        val iia = if (moving(s, a)) invInertia[a] else 0f
        val iib = if (moving(s, b)) invInertia[b] else 0f
        val tx = -arb.ny
        val ty = arb.nx
        for (k in 0 until arb.count) {
            val px = arb.pn[k] * arb.nx + arb.pt[k] * tx
            val py = arb.pn[k] * arb.ny + arb.pt[k] * ty
            s.vx[a] -= ima * px; s.vy[a] -= ima * py; s.w[a] -= iia * (arb.r1x[k] * py - arb.r1y[k] * px)
            s.vx[b] += imb * px; s.vy[b] += imb * py; s.w[b] += iib * (arb.r2x[k] * py - arb.r2y[k] * px)
        }
    }

    private fun applyImpulse(s: RigidState, arb: Arbiter) {
        val a = arb.a
        val b = arb.b
        val ima = if (moving(s, a)) invMass[a] else 0f
        val imb = if (moving(s, b)) invMass[b] else 0f
        val iia = if (moving(s, a)) invInertia[a] else 0f
        val iib = if (moving(s, b)) invInertia[b] else 0f
        val nx = arb.nx
        val ny = arb.ny
        val tx = -ny
        val ty = nx
        for (k in 0 until arb.count) {
            val r1x = arb.r1x[k]
            val r1y = arb.r1y[k]
            val r2x = arb.r2x[k]
            val r2y = arb.r2y[k]
            var dvx = s.vx[b] - s.w[b] * r2y - s.vx[a] + s.w[a] * r1y
            var dvy = s.vy[b] + s.w[b] * r2x - s.vy[a] - s.w[a] * r1x
            val vn = dvx * nx + dvy * ny
            var dPn = arb.massN[k] * (-vn + arb.bias[k])
            val pn0 = arb.pn[k]
            arb.pn[k] = max(pn0 + dPn, 0f)
            dPn = arb.pn[k] - pn0
            var px = dPn * nx
            var py = dPn * ny
            s.vx[a] -= ima * px; s.vy[a] -= ima * py; s.w[a] -= iia * (r1x * py - r1y * px)
            s.vx[b] += imb * px; s.vy[b] += imb * py; s.w[b] += iib * (r2x * py - r2y * px)

            dvx = s.vx[b] - s.w[b] * r2y - s.vx[a] + s.w[a] * r1y
            dvy = s.vy[b] + s.w[b] * r2x - s.vy[a] - s.w[a] * r1x
            val vt = dvx * tx + dvy * ty
            var dPt = arb.massT[k] * -vt
            val maxPt = arb.friction * arb.pn[k]
            val pt0 = arb.pt[k]
            arb.pt[k] = (pt0 + dPt).coerceIn(-maxPt, maxPt)
            dPt = arb.pt[k] - pt0
            px = dPt * tx
            py = dPt * ty
            s.vx[a] -= ima * px; s.vy[a] -= ima * py; s.w[a] -= iia * (r1x * py - r1y * px)
            s.vx[b] += imb * px; s.vy[b] += imb * py; s.w[b] += iib * (r2x * py - r2y * px)
        }
    }

    /** Solver state of one joint. World anchors are captured from the starting state. */
    private inner class JointRuntime(val def: JointDef) {
        private var anchorX = 0f
        private var anchorY = 0f
        private var length = 0f
        private var r1x = 0f
        private var r1y = 0f
        private var r2x = 0f
        private var r2y = 0f
        private var ux = 0f
        private var uy = 0f
        private var mass = 0f
        private var k11 = 0f
        private var k12 = 0f
        private var k22 = 0f
        private var biasX = 0f
        private var biasY = 0f
        private var bias = 0f

        fun capture(s: RigidState) {
            when (def) {
                is JointDef.Pin -> {
                    val xf = Xf().apply { set(s.x[def.body], s.y[def.body], s.angle[def.body]) }
                    anchorX = xf.px(def.localX, def.localY)
                    anchorY = xf.py(def.localX, def.localY)
                }
                is JointDef.Distance -> {
                    val (pax, pay) = worldAnchor(s, def.a, def.ax, def.ay)
                    val (pbx, pby) = worldAnchor(s, def.b, def.bx, def.by)
                    length = sqrt((pbx - pax) * (pbx - pax) + (pby - pay) * (pby - pay))
                }
            }
        }

        private fun worldAnchor(s: RigidState, body: Int, lx: Float, ly: Float): Pair<Float, Float> {
            if (body < 0) return lx to ly
            val xf = Xf().apply { set(s.x[body], s.y[body], s.angle[body]) }
            return xf.px(lx, ly) to xf.py(lx, ly)
        }

        fun preStep(s: RigidState, invDt: Float) {
            when (def) {
                is JointDef.Pin -> {
                    val i = def.body
                    if (!moving(s, i)) return
                    val xf = Xf().apply { set(s.x[i], s.y[i], s.angle[i]) }
                    r1x = xf.rx(def.localX, def.localY)
                    r1y = xf.ry(def.localX, def.localY)
                    val im = invMass[i]
                    val ii = invInertia[i]
                    k11 = im + ii * r1y * r1y
                    k12 = -ii * r1x * r1y
                    k22 = im + ii * r1x * r1x
                    biasX = -BIAS_FACTOR * invDt * (s.x[i] + r1x - anchorX)
                    biasY = -BIAS_FACTOR * invDt * (s.y[i] + r1y - anchorY)
                }
                is JointDef.Distance -> {
                    val a = def.a
                    val b = def.b
                    val xa = Xf().apply { set(s.x[a], s.y[a], s.angle[a]) }
                    r1x = xa.rx(def.ax, def.ay)
                    r1y = xa.ry(def.ax, def.ay)
                    val pax = s.x[a] + r1x
                    val pay = s.y[a] + r1y
                    val pbx: Float
                    val pby: Float
                    if (b >= 0) {
                        val xb = Xf().apply { set(s.x[b], s.y[b], s.angle[b]) }
                        r2x = xb.rx(def.bx, def.by)
                        r2y = xb.ry(def.bx, def.by)
                        pbx = s.x[b] + r2x
                        pby = s.y[b] + r2y
                    } else {
                        r2x = 0f; r2y = 0f
                        pbx = def.bx
                        pby = def.by
                    }
                    val dx = pbx - pax
                    val dy = pby - pay
                    val d = sqrt(dx * dx + dy * dy)
                    if (d > 1e-6f) {
                        ux = dx / d; uy = dy / d
                    } else {
                        ux = 1f; uy = 0f
                    }
                    val ima = if (moving(s, a)) invMass[a] else 0f
                    val iia = if (moving(s, a)) invInertia[a] else 0f
                    val imb = if (b >= 0 && moving(s, b)) invMass[b] else 0f
                    val iib = if (b >= 0 && moving(s, b)) invInertia[b] else 0f
                    val cra = r1x * uy - r1y * ux
                    val crb = r2x * uy - r2y * ux
                    val k = ima + imb + iia * cra * cra + iib * crb * crb
                    mass = if (k > 0f) 1f / k else 0f
                    bias = -BIAS_FACTOR * invDt * (d - length)
                }
            }
        }

        fun apply(s: RigidState) {
            when (def) {
                is JointDef.Pin -> {
                    val i = def.body
                    if (!moving(s, i)) return
                    val cvx = s.vx[i] - s.w[i] * r1y
                    val cvy = s.vy[i] + s.w[i] * r1x
                    val rx = biasX - cvx
                    val ry = biasY - cvy
                    val det = k11 * k22 - k12 * k12
                    // Shrinks with the square of the mass, so a fixed cutoff would drop heavy bodies.
                    if (det <= 0f) return
                    val ix = (k22 * rx - k12 * ry) / det
                    val iy = (-k12 * rx + k11 * ry) / det
                    s.vx[i] += invMass[i] * ix
                    s.vy[i] += invMass[i] * iy
                    s.w[i] += invInertia[i] * (r1x * iy - r1y * ix)
                }
                is JointDef.Distance -> {
                    if (mass == 0f) return
                    val a = def.a
                    val b = def.b
                    val va = Pair(s.vx[a] - s.w[a] * r1y, s.vy[a] + s.w[a] * r1x)
                    val vbx = if (b >= 0) s.vx[b] - s.w[b] * r2y else 0f
                    val vby = if (b >= 0) s.vy[b] + s.w[b] * r2x else 0f
                    val cdot = (vbx - va.first) * ux + (vby - va.second) * uy
                    val impulse = mass * (bias - cdot)
                    val px = impulse * ux
                    val py = impulse * uy
                    if (moving(s, a)) {
                        s.vx[a] -= invMass[a] * px; s.vy[a] -= invMass[a] * py
                        s.w[a] -= invInertia[a] * (r1x * py - r1y * px)
                    }
                    if (b >= 0 && moving(s, b)) {
                        s.vx[b] += invMass[b] * px; s.vy[b] += invMass[b] * py
                        s.w[b] += invInertia[b] * (r2x * py - r2y * px)
                    }
                }
            }
        }
    }

    companion object {
        private const val DEG = (kotlin.math.PI / 180.0).toFloat()

        /** Penetration allowed before position correction kicks in (slide units). */
        const val SLOP: Float = 0.5f

        /** Fraction of the remaining penetration corrected per step. */
        const val BIAS_FACTOR: Float = 0.2f

        /** Approach speed (units/s) below which contacts do not bounce, so resting bodies settle. */
        const val BOUNCE_THRESHOLD: Float = 60f

        /** Bodies wider than this (walls) skip the particle grid. */
        private const val BIG_BODY: Float = 1000f

        /** Cell size of the grid that pairs particles with nearby bodies. */
        private const val PARTICLE_CELL: Float = 64f

        /** Upper bound on the particle collision grid's cells. */
        private const val MAX_PARTICLE_CELLS: Float = 65536f

        /** Thickness of ground walls, so fast bodies cannot pass through in one step. */
        const val WALL: Float = 400f

        fun groundWalls(c: RigidWorldConfig): List<BodyDef> {
            fun wall(cx: Float, cy: Float, w: Float, h: Float) = BodyDef(
                shape = BodyShape.Polygon.box(w, h),
                dynamic = false,
                x = cx,
                y = cy,
                friction = c.groundFriction,
                restitution = c.groundRestitution,
                // Walls belong to every group, so any body that collides with anything hits them.
                category = -1,
            )
            val w = c.width
            val h = c.height
            val span = w + 2 * WALL
            return when (c.ground) {
                GroundMode.Off -> emptyList()
                GroundMode.Bottom -> listOf(wall(w / 2f, h + WALL / 2f, span * 4f, WALL))
                GroundMode.Edges -> listOf(
                    wall(w / 2f, h + WALL / 2f, span, WALL),
                    wall(-WALL / 2f, h / 2f, WALL, h + 2 * WALL),
                    wall(w + WALL / 2f, h / 2f, WALL, h + 2 * WALL),
                    wall(w / 2f, -WALL / 2f, span, WALL),
                )
            }
        }
    }
}
