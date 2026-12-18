package dev.sebastiano.ciacola.sim

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Mutable state of one particle system at the start of step [tick]: the particles plus each
 * emitter's switch, emission accumulator and next serial number.
 */
class SimState(config: SimConfig, capacity: Int = config.maxParticles) {
    val particles: ParticleStore = ParticleStore(capacity)
    internal val emitterActive: BooleanArray = BooleanArray(config.emitters.size) { config.emitters[it].activeAtStart }
    internal val emitterAccumulator: DoubleArray = DoubleArray(config.emitters.size)
    internal val emitterSerial: IntArray = IntArray(config.emitters.size)
    var frozen: Boolean = false
        internal set
    var tick: Long = 0L
        internal set

    /** Rigid bodies of the system's world, or `null` without one. */
    var bodies: RigidState? = null
        internal set

    /** Simulation time of this state in milliseconds (including any pre-roll). */
    val timeMs: Double get() = SimTime.msAt(tick)

    fun isEmitterActive(index: Int): Boolean = emitterActive[index]

    internal fun copyFrom(other: SimState) {
        particles.copyFrom(other.particles)
        other.emitterActive.copyInto(emitterActive)
        other.emitterAccumulator.copyInto(emitterAccumulator)
        other.emitterSerial.copyInto(emitterSerial)
        frozen = other.frozen
        tick = other.tick
        val ob = other.bodies
        if (ob == null) {
            bodies = null
        } else {
            val b = bodies?.takeIf { it.count == ob.count && it.jointCount == ob.jointCount }
                ?: RigidState(ob.count, ob.jointCount).also { bodies = it }
            b.copyFrom(ob)
        }
    }

    internal fun snapshot(config: SimConfig): SimState =
        SimState(config, particles.count).also { it.copyFrom(this) }

    /** Hash of the full state, for determinism checks. */
    fun contentHash(): Long {
        var h = particles.contentHash()
        for (i in emitterActive.indices) {
            h = 31 * h + (if (emitterActive[i]) 1 else 0)
            h = 31 * h + emitterAccumulator[i].toRawBits()
            h = 31 * h + emitterSerial[i]
        }
        h = 31 * h + (if (frozen) 1 else 0)
        bodies?.let { h = 31 * h + it.contentHash() }
        return 31 * h + tick
    }
}

/**
 * A deterministic, scrubbable particle simulation.
 *
 * The state at any step is a pure function of [config] and [schedule]: a fixed [SimTime.STEP_HZ]
 * step, counter-based random numbers ([SimRandom]) and scripted events only. [stateAt] steps
 * forward from the last computed state when time moves forward, and restores the nearest earlier
 * checkpoint and re-simulates when it moves backward. Checkpoints are thinned (every other one
 * dropped, interval doubled) once [maxCheckpoints] is reached, so memory stays bounded however
 * long a slide rests.
 *
 * The state at the end of the configured pre-roll ([preRollTick]) is always kept as a checkpoint.
 * A long pre-roll can be computed ahead of time, off the UI thread, with [computePreRoll] and handed
 * over with [adoptPreRoll]; [isPreRollReady] tells whether a seek still has the pre-roll to simulate.
 */
class ParticleSimulation(
    val config: SimConfig,
    schedule: SimSchedule = SimSchedule.EMPTY,
    private val initialCheckpointInterval: Long = DEFAULT_CHECKPOINT_INTERVAL,
    private val maxCheckpoints: Int = DEFAULT_MAX_CHECKPOINTS,
) {
    /** The rigid-body world, when the system has one. */
    val world: RigidWorld? = config.rigid?.let { RigidWorld(it) }
    private val working = freshState()
    private val checkpoints = ArrayList<SimState>()
    private var checkpointInterval = initialCheckpointInterval
    private val forceContexts = config.forces.indices.map { SimForceContext(config.seed, it) }
    private val spawnScratch = FloatArray(2)
    private val radialCenters: Array<FloatArray> = Array(config.emitters.size) { centerOf(config.emitters[it].shape) }

    /** Steps simulated since creation; lets tests and benchmarks see how much work a seek cost. */
    var stepsSimulated: Long = 0L
        private set

    var schedule: SimSchedule = schedule
        set(value) {
            if (value == field) return
            val diff = field.firstDifference(value)
            field = value
            if (diff != null) invalidateAfter(diff)
        }

    /** The step at which the configured pre-roll ends: the state the node shows when it appears. */
    val preRollTick: Long = SimTime.ticksAt(config.preRollMs)

    init {
        checkpoints += working.snapshot(config)
    }

    /**
     * `true` when the state at the end of the pre-roll is known, so reaching any later step no longer
     * simulates the pre-roll. Always `true` without a pre-roll.
     */
    val isPreRollReady: Boolean
        get() = preRollTick == 0L || working.tick == preRollTick || checkpoints.any { it.tick == preRollTick }

    /**
     * The end-of-pre-roll state once it is known (see [isPreRollReady]), as a copy other
     * simulations of the same config can [adoptPreRoll]; `null` before that or without a pre-roll.
     */
    fun preRoll(): SimPreRoll? {
        if (preRollTick == 0L) return null
        val state = checkpoints.lastOrNull { it.tick == preRollTick } ?: working.takeIf { it.tick == preRollTick } ?: return null
        return SimPreRoll(schedule, state.snapshot(config))
    }

    /**
     * Takes over [preRoll], the end-of-pre-roll state computed by [computePreRoll] (usually on
     * another thread), so reaching later steps no longer simulates the pre-roll. The state is copied,
     * so one [SimPreRoll] can serve several simulations of the same config.
     *
     * Returns `false`, and changes nothing, when [preRoll] does not belong to this simulation: it
     * ends at another step, or the current [schedule] has an event before [preRollTick] that the
     * pre-roll's schedule did not have (or the other way round). The adopted state is then exactly
     * the one [stateAt] would have computed itself.
     */
    fun adoptPreRoll(preRoll: SimPreRoll): Boolean {
        if (preRollTick == 0L || preRoll.state.tick != preRollTick) return false
        if (!preRoll.schedule.agreesBefore(schedule, preRollTick)) return false
        if (isPreRollReady) return true
        // Every checkpoint is before the pre-roll's end here, so the new one goes last.
        checkpoints += preRoll.state.snapshot(config)
        if (working.tick < preRollTick) working.copyFrom(preRoll.state)
        return true
    }

    /** Number of checkpoints currently held. */
    val checkpointCount: Int get() = checkpoints.size

    /** Current spacing of new checkpoints, in steps. */
    val currentCheckpointInterval: Long get() = checkpointInterval

    /** The state at the start of step [tick]. The returned object is reused: read it, don't keep it. */
    fun stateAt(tick: Long): SimState {
        val target = tick.coerceAtLeast(0L)
        if (target < working.tick) {
            val checkpoint = checkpoints.lastOrNull { it.tick <= target } ?: checkpoints.first()
            working.copyFrom(checkpoint)
        }
        while (working.tick < target) {
            step(working)
            val atPreRollEnd = working.tick == preRollTick
            if ((atPreRollEnd || working.tick % checkpointInterval == 0L) && (checkpoints.last().tick < working.tick)) {
                addCheckpoint()
            }
        }
        return working
    }

    /**
     * The state [localMs] milliseconds after the node appeared (see [SimAppearance]); the
     * configured pre-roll is added first.
     */
    fun stateAtMs(localMs: Double): SimState = stateAt(SimTime.ticksAt(localMs + config.preRollMs))

    private fun freshState(): SimState = SimState(config).also { it.bodies = world?.initialState() }

    private fun addCheckpoint() {
        checkpoints += working.snapshot(config)
        if (checkpoints.size > maxCheckpoints) {
            // Keep the initial state, the end of the pre-roll and every other checkpoint, and space
            // new ones further apart.
            val kept = checkpoints.filterIndexed { i, c -> i % 2 == 0 || c.tick == preRollTick }
            checkpoints.clear()
            checkpoints += kept
            checkpointInterval *= 2
        }
    }

    /** Drops cached states after [tick]; they are recomputed on demand. */
    private fun invalidateAfter(tick: Long) {
        checkpoints.removeAll { it.tick > tick }
        if (checkpoints.isEmpty()) checkpoints += freshState()
        if (working.tick > tick) working.copyFrom(checkpoints.last())
    }

    private fun step(state: SimState) {
        val tick = state.tick
        for (event in schedule.eventsAt(tick)) applyEvent(state, event)
        stepsSimulated++
        if (state.frozen) {
            state.tick = tick + 1
            return
        }
        val dt = SimTime.DT
        // Emission.
        for (e in config.emitters.indices) {
            if (!state.emitterActive[e]) continue
            val rate = config.emitters[e].rate
            if (rate <= 0f) continue
            state.emitterAccumulator[e] += rate.toDouble() * dt
            val n = floor(state.emitterAccumulator[e]).toInt()
            if (n > 0) {
                state.emitterAccumulator[e] -= n
                spawn(state, e, n)
            }
        }
        state.bodies?.let { world?.step(it, dt, config.gravityX, config.gravityY) }
        val p = state.particles
        val count = p.count
        // Gravity is an acceleration; drag and fields are forces, scaled by 1 / mass.
        val invMass = if (config.mass > 0f) 1f / config.mass else 1f
        if (config.gravityX != 0f || config.gravityY != 0f) {
            val gx = config.gravityX * dt
            val gy = config.gravityY * dt
            for (i in 0 until count) {
                p.vx[i] += gx
                p.vy[i] += gy
            }
        }
        for (f in config.forces.indices) {
            val strength = schedule.forceStrengthAt(f, tick, config.initialForceStrengths[f])
            if (strength == 0f) continue
            val ctx = forceContexts[f]
            ctx.timeSec = tick * dt
            config.forces[f].apply(p, dt, strength, invMass, ctx)
        }
        if (config.drag > 0f) {
            val k = exp(-config.drag * invMass * dt)
            for (i in 0 until count) {
                p.vx[i] *= k
                p.vy[i] *= k
            }
        }
        for (i in 0 until count) {
            p.x[i] += p.vx[i] * dt
            p.y[i] += p.vy[i] * dt
            p.rotation[i] += p.spin[i] * dt
            p.age[i] += dt
        }
        for (collider in config.colliders) collider.collide(p, dt)
        val bodies = state.bodies
        if (config.particlesCollide && bodies != null) world?.collideParticles(bodies, p, config.particleBounce, config.particleFriction)
        p.compactDead()
        state.tick = tick + 1
    }

    private fun applyEvent(state: SimState, event: SimEvent) {
        when (event) {
            is SimEvent.EmitterSwitch -> if (event.emitter in state.emitterActive.indices) {
                state.emitterActive[event.emitter] = event.on
            }
            is SimEvent.Burst -> if (event.emitter in config.emitters.indices && event.count > 0) {
                spawn(state, event.emitter, event.count)
            }
            is SimEvent.Freeze -> state.frozen = event.frozen
            is SimEvent.Release -> {
                val w = world
                val b = state.bodies
                if (w != null && b != null) for (i in event.bodies) w.release(b, i)
            }
            is SimEvent.BreakJoints -> {
                val w = world
                val b = state.bodies
                if (w != null && b != null) for (j in event.joints) w.breakJoint(b, j)
            }
            is SimEvent.ForceStrength -> Unit // Evaluated from the schedule every step.
        }
    }

    private fun spawn(state: SimState, e: Int, n: Int) {
        val emitter = config.emitters[e]
        val p = state.particles
        val seed = config.seed
        for (k in 0 until n) {
            // The serial advances even when the store is full, so a dropped particle never shifts
            // the random numbers of the ones after it.
            val serial = state.emitterSerial[e]++
            val i = p.add()
            if (i < 0) continue
            spawnPosition(emitter.shape, seed, e, serial, spawnScratch)
            val px = spawnScratch[0]
            val py = spawnScratch[1]
            val baseDeg = if (emitter.radial) {
                val c = radialCenters[e]
                val dx = px - c[0]
                val dy = py - c[1]
                if (dx * dx + dy * dy < 1e-6f) {
                    SimRandom.unit(seed, e, serial, SimRandom.STREAM_POSITION_V) * 360f
                } else {
                    (atan2(dy, dx) * (180.0 / PI)).toFloat()
                }
            } else {
                emitter.directionDeg
            }
            val angle = (baseDeg + SimRandom.signed(seed, e, serial, SimRandom.STREAM_ANGLE) * emitter.spreadDeg * 0.5f) *
                (PI / 180.0).toFloat()
            val speed = emitter.speed * (1f + SimRandom.signed(seed, e, serial, SimRandom.STREAM_SPEED) * emitter.speedVariance)
            val lifeBase = emitter.lifespanSec ?: config.lifespanSec
            val life = lifeBase * (1f + SimRandom.signed(seed, e, serial, SimRandom.STREAM_LIFE) * config.lifespanVariance)
            p.x[i] = px
            p.y[i] = py
            p.vx[i] = cos(angle) * speed
            p.vy[i] = sin(angle) * speed
            p.age[i] = 0f
            p.life[i] = life.coerceAtLeast(SimTime.DT)
            p.size[i] = (emitter.size * (1f + SimRandom.signed(seed, e, serial, SimRandom.STREAM_SIZE) * emitter.sizeVariance))
                .coerceAtLeast(0f)
            p.rotation[i] = emitter.rotationDeg +
                SimRandom.signed(seed, e, serial, SimRandom.STREAM_ROTATION) * emitter.rotationVarianceDeg
            p.spin[i] = emitter.spinDegPerSec +
                SimRandom.signed(seed, e, serial, SimRandom.STREAM_SPIN) * emitter.spinVarianceDegPerSec
            p.emitter[i] = e
            p.serial[i] = serial
            val colors = emitter.colors
            p.color[i] = if (colors.isEmpty()) -1 else {
                colors[(SimRandom.unit(seed, e, serial, SimRandom.STREAM_COLOR) * colors.size).toInt().coerceIn(0, colors.lastIndex)]
            }
        }
    }

    companion object {
        /**
         * Simulates [config]'s pre-roll under [schedule] on a separate simulation and returns its end
         * state, for [adoptPreRoll]. Safe to call on any thread while other simulations of the same
         * [config] run: forces keep their per-simulation data in their [SimForceContext].
         */
        fun computePreRoll(config: SimConfig, schedule: SimSchedule): SimPreRoll {
            // Checkpoints on the way are not needed: this simulation is thrown away.
            val sim = ParticleSimulation(config, schedule, initialCheckpointInterval = Long.MAX_VALUE)
            return SimPreRoll(schedule, sim.stateAt(sim.preRollTick).snapshot(config))
        }

        /** A checkpoint every quarter second of simulation time to start with. */
        const val DEFAULT_CHECKPOINT_INTERVAL: Long = SimTime.STEP_HZ / 4L

        const val DEFAULT_MAX_CHECKPOINTS: Int = 48

        /** Writes a spawn position on [shape] for particle `(e, serial)` into [out]. */
        internal fun spawnPosition(shape: EmitterShape, seed: Int, e: Int, serial: Int, out: FloatArray) {
            val u = SimRandom.unit(seed, e, serial, SimRandom.STREAM_POSITION_U)
            val v = SimRandom.unit(seed, e, serial, SimRandom.STREAM_POSITION_V)
            when (shape) {
                is EmitterShape.Point -> {
                    out[0] = shape.x; out[1] = shape.y
                }
                is EmitterShape.Line -> {
                    out[0] = shape.x1 + (shape.x2 - shape.x1) * u
                    out[1] = shape.y1 + (shape.y2 - shape.y1) * u
                }
                is EmitterShape.Rect -> if (shape.edge) {
                    // Walk the perimeter uniformly.
                    val w = shape.w
                    val h = shape.h
                    val per = 2f * (w + h)
                    var d = u * per
                    val left = shape.cx - w / 2f
                    val top = shape.cy - h / 2f
                    when {
                        d < w -> { out[0] = left + d; out[1] = top }
                        d < w + h -> { d -= w; out[0] = left + w; out[1] = top + d }
                        d < 2f * w + h -> { d -= w + h; out[0] = left + w - d; out[1] = top + h }
                        else -> { d -= 2f * w + h; out[0] = left; out[1] = top + h - d }
                    }
                } else {
                    out[0] = shape.cx + (u - 0.5f) * shape.w
                    out[1] = shape.cy + (v - 0.5f) * shape.h
                }
                is EmitterShape.Ellipse -> {
                    val a = u * 2f * PI.toFloat()
                    // sqrt keeps the fill uniform over the area.
                    val r = if (shape.edge) 1f else sqrt(v)
                    out[0] = shape.cx + cos(a) * r * shape.w / 2f
                    out[1] = shape.cy + sin(a) * r * shape.h / 2f
                }
                is EmitterShape.Polyline -> shape.sample(u, out)
                is EmitterShape.Points -> {
                    val n = shape.points.size / 2
                    if (n == 0) {
                        out[0] = 0f; out[1] = 0f
                    } else {
                        val k = (u * n).toInt().coerceIn(0, n - 1)
                        out[0] = shape.points[2 * k]
                        out[1] = shape.points[2 * k + 1]
                    }
                }
            }
        }

        /** Centre used by radial emission. */
        internal fun centerOf(shape: EmitterShape): FloatArray = when (shape) {
            is EmitterShape.Point -> floatArrayOf(shape.x, shape.y)
            is EmitterShape.Line -> floatArrayOf((shape.x1 + shape.x2) / 2f, (shape.y1 + shape.y2) / 2f)
            is EmitterShape.Rect -> floatArrayOf(shape.cx, shape.cy)
            is EmitterShape.Ellipse -> floatArrayOf(shape.cx, shape.cy)
            is EmitterShape.Polyline -> boundsCenter(shape.points)
            is EmitterShape.Points -> boundsCenter(shape.points)
        }

        private fun boundsCenter(points: FloatArray): FloatArray {
            if (points.size < 2) return floatArrayOf(0f, 0f)
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            for (i in 0 until points.size / 2) {
                minX = minOf(minX, points[2 * i]); maxX = maxOf(maxX, points[2 * i])
                minY = minOf(minY, points[2 * i + 1]); maxY = maxOf(maxY, points[2 * i + 1])
            }
            return floatArrayOf((minX + maxX) / 2f, (minY + maxY) / 2f)
        }
    }
}

/**
 * The state at the end of a simulation's pre-roll, computed by [ParticleSimulation.computePreRoll]
 * under [schedule]. Immutable once built, so it can be handed between threads and shared.
 */
class SimPreRoll internal constructor(val schedule: SimSchedule, internal val state: SimState) {
    /** The step the pre-roll ends at. */
    val tick: Long get() = state.tick

    /** Hash of the pre-roll's end state, for determinism checks. */
    fun contentHash(): Long = state.contentHash()
}
