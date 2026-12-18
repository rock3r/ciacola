package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.sim.SimConfig
import dev.sebastiano.ciacola.sim.SimPreRoll
import dev.sebastiano.ciacola.sim.SimSchedule

/**
 * A particle system's pre-roll, computed off the UI thread by
 * [dev.sebastiano.ciacola.sim.ParticleSimulation.computePreRoll] under [schedule].
 */
internal interface ParticlePreRollTask {
    val schedule: SimSchedule

    /** `true` once the work has finished, with a result or with a failure. */
    val isDone: Boolean

    /** The end-of-pre-roll state, or `null` while the work runs or when it failed. */
    val result: SimPreRoll?

    /** Waits at most [timeoutMs] for the work to finish; returns [isDone]. */
    fun await(timeoutMs: Long): Boolean
}

/**
 * Starts computing [config]'s pre-roll under [schedule] on a background thread, or returns the work
 * already started for the same [key] and a schedule that agrees with [schedule] up to the end of the
 * pre-roll. [key] must identify everything [config] was built from, so that equal keys mean configs
 * that simulate identically; a `null` key is never shared. Shared work lets a pre-roll computed for
 * one render session (the presentation warm-up, the Studio stage) serve another (Present).
 */
internal expect fun requestParticlePreRoll(key: Any?, config: SimConfig, schedule: SimSchedule, preRollTick: Long): ParticlePreRollTask

/** The finished or running work for [key] that matches [schedule], without starting any. */
internal expect fun findParticlePreRoll(key: Any?, schedule: SimSchedule, preRollTick: Long): ParticlePreRollTask?

/**
 * Keeps [preRoll], simulated on the UI thread (a still, the warm-up, a seek), under [key] unless a
 * matching pre-roll is kept already, so that a later live arrival of the same system finds it.
 */
internal expect fun keepParticlePreRoll(key: Any, preRoll: SimPreRoll)
