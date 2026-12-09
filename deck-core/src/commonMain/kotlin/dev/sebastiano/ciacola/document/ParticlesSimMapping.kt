package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.sim.AttractorField
import dev.sebastiano.ciacola.sim.BeatSimEvent
import dev.sebastiano.ciacola.sim.DirectionField
import dev.sebastiano.ciacola.sim.DragField
import dev.sebastiano.ciacola.sim.EmitterConfig
import dev.sebastiano.ciacola.sim.EmitterShape
import dev.sebastiano.ciacola.sim.GoalField
import dev.sebastiano.ciacola.sim.PathField
import dev.sebastiano.ciacola.sim.SimAppearance
import dev.sebastiano.ciacola.sim.SimClock
import dev.sebastiano.ciacola.sim.SimConfig
import dev.sebastiano.ciacola.sim.SimEvent
import dev.sebastiano.ciacola.sim.SimFalloff
import dev.sebastiano.ciacola.sim.SimForce
import dev.sebastiano.ciacola.sim.SimTime
import dev.sebastiano.ciacola.sim.SpeedField
import dev.sebastiano.ciacola.sim.SvgPolyline
import dev.sebastiano.ciacola.sim.TurbulenceField
import dev.sebastiano.ciacola.sim.VortexField
import kotlin.math.roundToLong

/** Resolves a [ParticlesPayload] and its `sim` builds into the simulation core's types. */
object ParticlesSimMapping {

    /**
     * The [SimConfig] for [payload] on a node of [frameW] × [frameH] slide units. [colorOf]
     * resolves a colour token or literal to ARGB (`null` when unknown); [defaultColor] is used for
     * emitters without colours. [textTargets] returns a `goal` field's target points inside the
     * letters of its `target` text node (node units), or `null` when it cannot be resolved.
     */
    fun config(
        payload: ParticlesPayload,
        frameW: Float,
        frameH: Float,
        colorOf: (String) -> Int?,
        defaultColor: Int,
        textTargets: (ParticleFieldSpec) -> FloatArray? = { null },
        physics: PhysicsMapping? = null,
    ): SimConfig {
        val emitterIndex = payload.emitters.withIndex().associate { (i, e) -> e.id to i }
        val fields = payload.fields.map { field(it, frameW, frameH, emitterIndex, payload.emitters.size, textTargets) }
        val gravity = payload.gravity?.let { SimConfig.gravity(it.strength.toFloat(), it.direction.toFloat()) } ?: Pair(0f, 0f)
        return SimConfig(
            seed = payload.seed,
            maxParticles = payload.maxParticles.coerceIn(1, HARD_CAP),
            lifespanSec = payload.lifespanMs.coerceAtLeast(1) / 1000f,
            lifespanVariance = payload.lifespanVariance.toFloat().coerceIn(0f, 1f),
            gravityX = gravity.first,
            gravityY = gravity.second,
            drag = payload.drag.toFloat().coerceAtLeast(0f),
            mass = payload.mass.toFloat().takeIf { it > 0f } ?: 1f,
            preRollMs = preRollMs(payload).toDouble(),
            emitters = payload.emitters.map { emitter(it, frameW, frameH, colorOf, defaultColor) },
            forces = fields,
            initialForceStrengths = payload.fields.map { it.strength.toFloat() },
            rigid = physics?.world,
            particlesCollide = payload.physics?.particlesCollide == true && physics != null,
            particleBounce = (payload.physics?.particleBounce ?: 0.3).toFloat().coerceIn(0f, 1f),
            particleFriction = (payload.physics?.particleFriction ?: 0.1).toFloat().coerceIn(0f, 1f),
        )
    }

    /** [payload]'s pre-warm in milliseconds, clamped to `0..`[ParticlesDefaults.MAX_PRE_ROLL_MS]. */
    fun preRollMs(payload: ParticlesPayload): Int = payload.preRollMs.coerceIn(0, ParticlesDefaults.MAX_PRE_ROLL_MS)

    /**
     * When the node [nodeId] in [slideNodes] appears on its slide. Like the renderer, a node (or a
     * container of it) with an `enter` build is hidden until its first `enter` starts (on one beat,
     * builds run in declaration order); the node appears once it and all its containers are shown.
     * A node without `enter` builds appears with the slide.
     *
     * [planForBeat] gives the planned segment of a beat. An `enter` starts at its planned track's
     * `startMs`, which includes `after` sequencing, beat-phase delays and beat staggering; a
     * container's `by: child` entrance adds the stagger slot of the child on the path to the node.
     * This is the same start the motion evaluator draws. Without a plan (or a matching track) the
     * build's own `delayMs` is used.
     */
    fun appearance(
        slideNodes: List<NodeSpec>,
        nodeId: String,
        planForBeat: ((Int) -> SegmentPlan)? = null,
    ): SimAppearance {
        val chain = pathTo(slideNodes, nodeId) ?: return SimAppearance.SLIDE_START
        var latest = SimAppearance.SLIDE_START
        for ((depth, node) in chain.withIndex()) {
            // Like the renderer, a node with an `enter` is hidden until its first one, whatever
            // exits come before it; on one beat, builds run in declaration order.
            val first = node.builds.withIndex().filter { it.value is Build.Enter }
                .minWithOrNull(compareBy<IndexedValue<Build>>({ it.value.beat }, { it.index }))
            val enter = first?.value as? Build.Enter ?: continue
            val beat = enter.beat.coerceAtLeast(0)
            val nextId = chain.getOrNull(depth + 1)?.id
            val offsetMs = planForBeat?.let { plannedEnterStartMs(it(beat), node.id, enter, first.index, nextId) }
                ?: (enter.delayMs ?: 0)
            val shown = SimAppearance(beat, offsetMs.coerceAtLeast(0))
            if (latest.withSlide || shown.beat > latest.beat || (shown.beat == latest.beat && shown.delayMs > latest.delayMs)) latest = shown
        }
        return latest
    }

    /**
     * The planned start of [enter] (build [buildIndex] of node [nodeId]) in [plan], matching the
     * motion evaluator's track lookup (by build id, then by build index). For a `by: child`
     * container, [childId] (the child on the path to the particle system) adds its stagger slot.
     */
    private fun plannedEnterStartMs(plan: SegmentPlan, nodeId: String, enter: Build.Enter, buildIndex: Int, childId: String?): Int? {
        val tracks = plan.tracks.filter { it.nodeId == nodeId && it.kind == TrackKind.Enter }
        val track = enter.id?.let { id -> tracks.firstOrNull { it.buildId == id } }
            ?: tracks.firstOrNull { it.buildIndex == buildIndex }
            ?: return null
        val slotMs = if (enter.by == DeliveryBy.Child && childId != null) track.pieces?.slot(childId)?.startMs ?: 0 else 0
        return track.startMs + slotMs
    }

    private fun pathTo(nodes: List<NodeSpec>, id: String): List<NodeSpec>? {
        for (node in nodes) {
            if (node.id == id) return listOf(node)
            pathTo(node.children, id)?.let { return listOf(node) + it }
        }
        return null
    }

    /** A clock using [payload]'s canonical beat and still timings. */
    fun clock(payload: ParticlesPayload): SimClock = SimClock(
        beatMs = (payload.beatMs ?: SimClock.DEFAULT_BEAT_MS.toInt()).coerceAtLeast(1).toDouble(),
        stillMs = (payload.stillMs ?: SimClock.DEFAULT_STILL_MS.toInt()).coerceAtLeast(0).toDouble(),
    )

    /**
     * The beat-scheduled events of [builds] for [payload]; builds with unknown targets are skipped.
     * [physics] is the system's resolved `physics` block, which `release` builds need.
     */
    fun beatEvents(
        payload: ParticlesPayload,
        builds: List<Build>,
        physics: PhysicsMapping? = null,
    ): List<BeatSimEvent> {
        val indexById = payload.emitters.withIndex().associate { (i, e) -> e.id to i }
        val fieldById = payload.fields.withIndex().associate { (i, f) -> f.id to i }
        val sims = builds.filterIsInstance<Build.Sim>().sortedBy { it.beat }
        val releases = sims.filter { it.action == SimAction.Release }.flatMap { releaseEvents(it, physics) }
        return releases + sims.mapNotNull { build ->
            val delay = (build.delayMs ?: 0).coerceAtLeast(0)
            when (build.action) {
                SimAction.Start, SimAction.Stop -> {
                    val index = build.target?.let { indexById[it] } ?: return@mapNotNull null
                    val on = build.action == SimAction.Start
                    BeatSimEvent(build.beat, delay) { tick -> SimEvent.EmitterSwitch(tick, index, on) }
                }
                SimAction.Burst -> {
                    val index = build.target?.let { indexById[it] } ?: return@mapNotNull null
                    val count = build.count?.takeIf { it > 0 } ?: return@mapNotNull null
                    BeatSimEvent(build.beat, delay) { tick -> SimEvent.Burst(tick, index, count) }
                }
                SimAction.Freeze -> BeatSimEvent(build.beat, delay) { tick -> SimEvent.Freeze(tick, true) }
                SimAction.Resume -> BeatSimEvent(build.beat, delay) { tick -> SimEvent.Freeze(tick, false) }
                SimAction.Release -> null
                SimAction.Strength -> {
                    val index = build.target?.let { fieldById[it] } ?: return@mapNotNull null
                    val to = build.value?.toFloat() ?: return@mapNotNull null
                    val ticks = ((build.tweenMs ?: 0).coerceAtLeast(0) * SimTime.STEP_HZ / 1000.0).roundToLong()
                    val curve = build.ease ?: Curve.Linear
                    BeatSimEvent(build.beat, delay) { tick ->
                        SimEvent.ForceStrength(tick, index, to, ticks, curve.toString()) { f -> CurveEvaluator.evaluateFraction(curve, f) }
                    }
                }
            }
        }
    }

    private fun emitter(
        spec: ParticleEmitterSpec,
        frameW: Float,
        frameH: Float,
        colorOf: (String) -> Int?,
        defaultColor: Int,
    ): EmitterConfig {
        val cx = spec.at?.x?.toFloat() ?: (frameW / 2f)
        val cy = spec.at?.y?.toFloat() ?: (frameH / 2f)
        val w = (spec.w ?: 0.0).toFloat().coerceAtLeast(0f)
        val h = (spec.h ?: 0.0).toFloat().coerceAtLeast(0f)
        val shape: EmitterShape = when (spec.shape) {
            ParticleEmitterShapes.LINE -> {
                val to = spec.to
                if (to == null) EmitterShape.Point(cx, cy) else EmitterShape.Line(cx, cy, to.x.toFloat(), to.y.toFloat())
            }
            ParticleEmitterShapes.RECT -> EmitterShape.Rect(cx, cy, w, h, spec.edge)
            ParticleEmitterShapes.ELLIPSE -> EmitterShape.Ellipse(cx, cy, w, h, spec.edge)
            ParticleEmitterShapes.PATH -> spec.path?.let { SvgPolyline.flatten(it) } ?: EmitterShape.Point(cx, cy)
            else -> EmitterShape.Point(cx, cy)
        }
        val colors = spec.colors.mapNotNull(colorOf).ifEmpty { listOf(defaultColor) }
        return EmitterConfig(
            shape = shape,
            rate = spec.rate.toFloat().coerceAtLeast(0f),
            activeAtStart = spec.active,
            speed = spec.speed.toFloat().coerceAtLeast(0f),
            speedVariance = spec.speedVariance.toFloat().coerceIn(0f, 1f),
            directionDeg = spec.direction.toFloat(),
            spreadDeg = spec.spread.toFloat().coerceIn(0f, 360f),
            radial = spec.radial,
            lifespanSec = spec.lifespanMs?.let { it.coerceAtLeast(1) / 1000f },
            size = spec.size.toFloat().coerceAtLeast(0f),
            sizeVariance = spec.sizeVariance.toFloat().coerceIn(0f, 1f),
            colors = colors.toIntArray(),
            rotationDeg = spec.rotation.toFloat(),
            rotationVarianceDeg = spec.rotationVariance.toFloat(),
            spinDegPerSec = spec.spin.toFloat(),
            spinVarianceDegPerSec = spec.spinVariance.toFloat(),
        )
    }

    /**
     * One event per released piece: the target's held bodies (every held body without a target) go
     * [Build.Sim.staggerMs] apart, in declaration and reading order. Static and unheld bodies take
     * no stagger slot, so adding a collider never delays a release.
     */
    private fun releaseEvents(build: Build.Sim, physics: PhysicsMapping?): List<BeatSimEvent> {
        val mapping = physics ?: return emptyList()
        val delay = (build.delayMs ?: 0).coerceAtLeast(0)
        val target = build.target
        // A constraint's id breaks that constraint instead: a nail giving way.
        mapping.jointIds[target]?.let { joint ->
            return listOf(BeatSimEvent(build.beat, delay) { tick -> SimEvent.BreakJoints(tick, listOf(joint)) })
        }
        val selected = if (target == null) mapping.ranges.values.flatten().sorted() else mapping.ranges[target]?.toList() ?: return emptyList()
        val bodies = selected.filter { mapping.world.bodies[it].let { body -> body.held && body.dynamic } }
        if (bodies.isEmpty()) return emptyList()
        val stagger = (build.staggerMs ?: 0).coerceAtLeast(0)
        if (stagger == 0) return listOf(BeatSimEvent(build.beat, delay) { tick -> SimEvent.Release(tick, bodies) })
        return bodies.mapIndexed { k, body ->
            BeatSimEvent(build.beat, delay + k * stagger) { tick -> SimEvent.Release(tick, listOf(body)) }
        }
    }

    private fun field(
        spec: ParticleFieldSpec,
        frameW: Float,
        frameH: Float,
        emitterIndex: Map<String, Int>,
        emitterCount: Int,
        textTargets: (ParticleFieldSpec) -> FloatArray?,
    ): SimForce {
        val cx = spec.at?.x?.toFloat() ?: (frameW / 2f)
        val cy = spec.at?.y?.toFloat() ?: (frameH / 2f)
        val affects = spec.affects?.let { ids ->
            BooleanArray(emitterCount).also { mask -> ids.forEach { id -> emitterIndex[id]?.let { mask[it] = true } } }
        }
        val falloff = spec.falloff?.let { f ->
            val curve = f.curve
            SimFalloff(
                centerX = f.at?.x?.toFloat() ?: cx,
                centerY = f.at?.y?.toFloat() ?: cy,
                radius = f.radius.toFloat().coerceAtLeast(0f),
                curve = if (curve == null) { t -> t } else { t -> CurveEvaluator.evaluateFraction(curve, t) },
            )
        }
        fun d(value: Double?, default: Double): Float = (value ?: default).toFloat()
        return when (spec.kind) {
            ParticleFieldKinds.DIRECTION -> DirectionField(
                d(spec.direction, 90.0), d(spec.force, 100.0), d(spec.rotationalForce, 0.0), falloff, affects,
            )
            ParticleFieldKinds.DRAG -> DragField(d(spec.drag, 1.0).coerceAtLeast(0f), falloff, affects)
            ParticleFieldKinds.SPEED -> SpeedField(
                d(spec.minSpeed, 0.0).coerceAtLeast(0f),
                spec.maxSpeed?.toFloat() ?: Float.POSITIVE_INFINITY,
                falloff,
                affects,
            )
            ParticleFieldKinds.TURBULENCE -> TurbulenceField(
                d(spec.scale, 120.0).coerceAtLeast(1f), d(spec.force, 200.0), d(spec.evolution, 0.5), falloff, affects,
            )
            ParticleFieldKinds.ATTRACTOR -> AttractorField(cx, cy, d(spec.force, 2.0), falloff, affects)
            ParticleFieldKinds.VORTEX -> VortexField(
                cx, cy,
                radius = d(spec.radius, 400.0).coerceAtLeast(0f),
                spiral = d(spec.spiral, 200.0),
                centripetal = d(spec.centripetal, 0.0),
                angular = d(spec.angular, 0.0),
                clockwise = spec.clockwise ?: true,
                falloff = falloff,
                affects = affects,
            )
            ParticleFieldKinds.PATH -> {
                val path = spec.path?.let { SvgPolyline.flatten(it) } ?: return SimForce { _, _, _, _, _ -> }
                PathField(
                    path,
                    capture = d(spec.capture, 200.0),
                    flow = d(spec.flow, 200.0),
                    captureMargin = d(spec.captureMargin, 0.0).coerceAtLeast(0f),
                    flowMargin = d(spec.flowMargin, 40.0).coerceAtLeast(0f),
                    flowVariance = d(spec.flowVariance, 0.0).coerceIn(0f, 1f),
                    damping = d(spec.damping, 0.0).coerceAtLeast(0f),
                    falloff = falloff,
                    affects = affects,
                )
            }
            ParticleFieldKinds.GOAL -> {
                val points = spec.points?.takeIf { it.isNotEmpty() }?.let { pts ->
                    FloatArray(pts.size * 2) { i -> if (i % 2 == 0) pts[i / 2].x.toFloat() else pts[i / 2].y.toFloat() }
                } ?: textTargets(spec) ?: FloatArray(0)
                GoalField(points, d(spec.force, 40.0), d(spec.damping, 12.0).coerceAtLeast(0f), falloff, affects)
            }
            else -> SimForce { _, _, _, _, _ -> }
        }
    }

    /** Absolute ceiling on particles per system, whatever the payload asks for. */
    const val HARD_CAP: Int = 50_000
}
