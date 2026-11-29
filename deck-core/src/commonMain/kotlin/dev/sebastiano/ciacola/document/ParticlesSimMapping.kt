package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.sim.BeatSimEvent
import dev.sebastiano.ciacola.sim.EmitterConfig
import dev.sebastiano.ciacola.sim.EmitterShape
import dev.sebastiano.ciacola.sim.SimClock
import dev.sebastiano.ciacola.sim.SimConfig
import dev.sebastiano.ciacola.sim.SimEvent
import dev.sebastiano.ciacola.sim.SvgPolyline

/** Resolves a [ParticlesPayload] and its `sim` builds into the simulation core's types. */
object ParticlesSimMapping {

    /**
     * The [SimConfig] for [payload] on a node of [frameW] × [frameH] slide units. [colorOf]
     * resolves a colour token or literal to ARGB (`null` when unknown); [defaultColor] is used for
     * emitters without colours.
     */
    fun config(
        payload: ParticlesPayload,
        frameW: Float,
        frameH: Float,
        colorOf: (String) -> Int?,
        defaultColor: Int,
    ): SimConfig {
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
            preRollMs = payload.preRollMs.coerceAtLeast(0).toDouble(),
            emitters = payload.emitters.map { emitter(it, frameW, frameH, colorOf, defaultColor) },
        )
    }

    /** A clock using [payload]'s canonical beat and still timings. */
    fun clock(payload: ParticlesPayload): SimClock = SimClock(
        beatMs = (payload.beatMs ?: SimClock.DEFAULT_BEAT_MS.toInt()).coerceAtLeast(1).toDouble(),
        stillMs = (payload.stillMs ?: SimClock.DEFAULT_STILL_MS.toInt()).coerceAtLeast(0).toDouble(),
    )

    /** The beat-scheduled events of [builds] for [payload]; builds with unknown targets are skipped. */
    fun beatEvents(payload: ParticlesPayload, builds: List<Build>): List<BeatSimEvent> {
        val indexById = payload.emitters.withIndex().associate { (i, e) -> e.id to i }
        return builds.filterIsInstance<Build.Sim>().sortedBy { it.beat }.mapNotNull { build ->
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

    /** Absolute ceiling on particles per system, whatever the payload asks for. */
    const val HARD_CAP: Int = 50_000
}
