package dev.sebastiano.ciacola.sim

/**
 * A scripted change to a simulation at simulation step [tick]. Events come from beat builds, so
 * they are known before the simulation reaches them and replay identically.
 */
sealed interface SimEvent {
    val tick: Long

    /** Turns emitter [emitter] on or off. */
    data class EmitterSwitch(override val tick: Long, val emitter: Int, val on: Boolean) : SimEvent

    /** Spawns [count] particles from emitter [emitter] at once. */
    data class Burst(override val tick: Long, val emitter: Int, val count: Int) : SimEvent

    /**
     * Tweens force [force]'s strength multiplier from its value at [tick] to [to] over
     * [durationTicks] steps, eased by [ease] (a pure `0..1 -> 0..1` function, identity by default).
     */
    data class ForceStrength(
        override val tick: Long,
        val force: Int,
        val to: Float,
        val durationTicks: Long = 0L,
        val easeKey: String = "linear",
        val ease: (Float) -> Float = { it },
    ) : SimEvent {
        // The lambda is described by easeKey, so it does not take part in equality.
        override fun equals(other: Any?): Boolean =
            other is ForceStrength && other.tick == tick && other.force == force && other.to == to &&
                other.durationTicks == durationTicks && other.easeKey == easeKey

        override fun hashCode(): Int = ((tick.hashCode() * 31 + force) * 31 + to.hashCode()) * 31 + easeKey.hashCode()
    }

    /** Freezes ([frozen] = true) or resumes the whole simulation. */
    data class Freeze(override val tick: Long, val frozen: Boolean) : SimEvent

    /** Lets the held rigid [bodies] (indices into the world) go. */
    data class Release(override val tick: Long, val bodies: List<Int>) : SimEvent

    /** Breaks the rigid world's [joints] (indices into its joint list) for good. */
    data class BreakJoints(override val tick: Long, val joints: List<Int>) : SimEvent
}

/** An ordered list of [SimEvent]s. Events on the same tick apply in list order. */
class SimSchedule(events: List<SimEvent> = emptyList()) {
    val events: List<SimEvent> = events.withIndex().sortedWith(compareBy({ it.value.tick }, { it.index })).map { it.value }

    private val forceTweens: Map<Int, List<SimEvent.ForceStrength>> =
        this.events.filterIsInstance<SimEvent.ForceStrength>().groupBy { it.force }

    /** Events on exactly [tick], in order. */
    fun eventsAt(tick: Long): List<SimEvent> {
        var lo = 0
        var hi = events.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (events[mid].tick < tick) lo = mid + 1 else hi = mid
        }
        if (lo >= events.size || events[lo].tick != tick) return emptyList()
        var end = lo
        while (end < events.size && events[end].tick == tick) end++
        return events.subList(lo, end)
    }

    /**
     * Strength multiplier of force [force] at [tick], starting from [initial]. A tween that starts
     * while an earlier one is still running starts from the earlier tween's value at its start tick.
     */
    fun forceStrengthAt(force: Int, tick: Long, initial: Float): Float {
        val tweens = forceTweens[force] ?: return initial
        var active: SimEvent.ForceStrength? = null
        var activeFrom = initial
        for (tween in tweens) {
            if (tween.tick > tick) break
            val from = active?.let { valueOf(it, activeFrom, tween.tick) } ?: initial
            active = tween
            activeFrom = from
        }
        return active?.let { valueOf(it, activeFrom, tick) } ?: initial
    }

    private fun valueOf(tween: SimEvent.ForceStrength, from: Float, tick: Long): Float {
        if (tween.durationTicks <= 0L || tick >= tween.tick + tween.durationTicks) return tween.to
        val f = (tick - tween.tick).toFloat() / tween.durationTicks.toFloat()
        return from + (tween.to - from) * tween.ease(f)
    }

    /**
     * The earliest tick at which this schedule and [other] differ, or `null` when they are equal.
     * Simulation states at or before that tick are still valid for both.
     */
    fun firstDifference(other: SimSchedule): Long? {
        val a = events
        val b = other.events
        val n = minOf(a.size, b.size)
        for (i in 0 until n) {
            if (a[i] != b[i]) return minOf(a[i].tick, b[i].tick)
        }
        return when {
            a.size > n -> a[n].tick
            b.size > n -> b[n].tick
            else -> null
        }
    }

    /**
     * `true` when this schedule and [other] have the same events before [tick], so a simulation is in
     * the same state at the start of [tick] under both (events on [tick] apply during that step).
     */
    fun agreesBefore(other: SimSchedule, tick: Long): Boolean {
        val diff = firstDifference(other) ?: return true
        return diff >= tick
    }

    override fun equals(other: Any?): Boolean = other is SimSchedule && other.events == events

    override fun hashCode(): Int = events.hashCode()

    companion object {
        val EMPTY: SimSchedule = SimSchedule()
    }
}

/**
 * A simulation event declared on a beat: it fires [delayMs] after the step into [beat] began.
 * [event] builds the concrete [SimEvent] for the resolved simulation step.
 */
class BeatSimEvent(val beat: Int, val delayMs: Int = 0, val event: (tick: Long) -> SimEvent)

/** Resolves [BeatSimEvent]s against a [SimClock]'s beat timings. */
object SimScript {
    /**
     * The schedule for [events] given [clock]'s recorded timings: only beats the clock has reached
     * ([SimClock.scheduledThroughBeat]) contribute, so future beats never leak into the past.
     *
     * Simulation time starts at [originMs] (slide ms, when the node appeared; see
     * [SimAppearance]), less [preRollMs]. An event from before that start fires on the first step.
     * Events keep the order of their real times, so events that all fire on the first step still
     * apply in the order they would have happened; declaration order only breaks exact ties.
     */
    fun schedule(events: List<BeatSimEvent>, clock: SimClock, preRollMs: Double, originMs: Double = 0.0): SimSchedule {
        val through = clock.scheduledThroughBeat
        if (events.isEmpty() || through < 0) return SimSchedule.EMPTY
        val resolved = events.filter { it.beat <= through }
            .map { e -> e to clock.segmentStartMs(e.beat) + e.delayMs - originMs + preRollMs }
            // sortedBy is stable, so declaration order breaks exact ties.
            .sortedBy { (_, ms) -> ms }
            .map { (e, ms) -> e.event(SimTime.ticksAt(ms)) }
        return SimSchedule(resolved)
    }
}
