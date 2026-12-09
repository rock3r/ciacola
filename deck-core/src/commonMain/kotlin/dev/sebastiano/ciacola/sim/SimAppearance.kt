package dev.sebastiano.ciacola.sim

/**
 * When a simulation's node appears on its slide: [delayMs] after the step into [beat] begins.
 * A node shown with its slide ([withSlide], no `enter` build on it or a container) appears when
 * the slide does: at the start of the cross-slide transition that brings the slide in, if any.
 *
 * The simulation clock starts at this moment. Before it the simulation rests at its start state
 * (empty, or the pre-roll state), and from it the simulation runs for the time elapsed since the
 * node appeared. Because [originMs] reads the beat timings from the [SimClock], the time since
 * the node appeared is the same in show mode, stills, export and Timeline scrubbing, and it does
 * not depend on how the playhead got there.
 */
data class SimAppearance(val beat: Int = 0, val delayMs: Int = 0, val withSlide: Boolean = false) {
    /**
     * Slide time (ms) at which the node appears, using [clock]'s current beat timings.
     *
     * With canonical timings (stills, PDF and reduced motion) the clock starts when the appearing
     * beat starts, without [delayMs]. A canonical rest shows the state `stillMs` into its beat, and
     * the node has finished its entrance there; measured from the delayed entrance, a long delay
     * or an `after` chain would put the still before the node appeared and show an empty system.
     *
     * A node shown with its slide appears [SimClock.arrivalLeadMs] before beat 0, when the
     * transition into the slide starts, so its simulation runs at 1x through that transition.
     */
    fun originMs(clock: SimClock): Double {
        if (withSlide) return -clock.arrivalLeadMs
        val delay = if (clock.usesCanonicalTimings) 0.0 else delayMs.coerceAtLeast(0).toDouble()
        return if (beat <= 0) delay else clock.segmentStartMs(beat) + delay
    }

    /** Time (ms) since the node appeared at slide time [slideMs]; 0 before it appears. */
    fun localMs(clock: SimClock, slideMs: Double): Double = (slideMs - originMs(clock)).coerceAtLeast(0.0)

    companion object {
        /** A node shown from the start of the slide. */
        val SLIDE_START: SimAppearance = SimAppearance(withSlide = true)
    }
}
