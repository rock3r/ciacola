package dev.sebastiano.ciacola.sim

/**
 * When a simulation's node appears on its slide: [delayMs] after the step into [beat] begins.
 * A node shown from the start of the slide appears on beat 0 with no delay.
 *
 * The simulation clock starts at this moment. Before it the simulation rests at its start state
 * (empty, or the pre-roll state), and from it the simulation runs for the time elapsed since the
 * node appeared. Because [originMs] reads the beat timings from the [SimClock], the time since
 * the node appeared is the same in show mode, stills, export and Timeline scrubbing, and it does
 * not depend on how the playhead got there.
 */
data class SimAppearance(val beat: Int = 0, val delayMs: Int = 0) {
    /** Slide time (ms) at which the node appears, using [clock]'s current beat timings. */
    fun originMs(clock: SimClock): Double {
        val delay = delayMs.coerceAtLeast(0).toDouble()
        return if (beat <= 0) delay else clock.segmentStartMs(beat) + delay
    }

    /** Time (ms) since the node appeared at slide time [slideMs]; 0 before it appears. */
    fun localMs(clock: SimClock, slideMs: Double): Double = (slideMs - originMs(clock)).coerceAtLeast(0.0)

    companion object {
        /** A node shown from the start of the slide. */
        val SLIDE_START: SimAppearance = SimAppearance()
    }
}
