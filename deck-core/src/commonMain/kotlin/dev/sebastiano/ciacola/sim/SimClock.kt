package dev.sebastiano.ciacola.sim

/**
 * Where one slide is on the deck's beat timeline, as seen by a simulation on that slide.
 * Mirrors the document clock's segments from the slide's point of view.
 */
sealed interface SimSegment {
    /** Resting before the slide's beat-0 entrance. */
    data object AtStart : SimSegment

    /** Resting on [beat]. */
    data class Rest(val beat: Int) : SimSegment

    /** The beat-0 entrance segment. */
    data object Entrance : SimSegment

    /** The segment between [fromBeat] and `fromBeat + 1`. */
    data class Beat(val fromBeat: Int) : SimSegment

    /** A cross-slide transition bringing this slide in (or, played backward, taking it out). */
    data object Arriving : SimSegment

    /** A cross-slide transition taking this slide out after [lastBeat] (or, backward, bringing it back). */
    data class Leaving(val lastBeat: Int) : SimSegment
}

/**
 * Where the Timeline playhead is on one slide, in slide milliseconds: [slideMs] is the playhead's
 * time since the slide's first beat began (its entrance, if any). [segmentStartsMs] holds, per beat,
 * when the step into it begins (its builds fire then), and [restEntriesMs] when its click hold
 * begins. Beat 0 starts at 0. [arrivalMs] is how long the cross-slide transition into the slide
 * plays before its first beat (0 without one): a node shown with its slide appears when that
 * transition starts, so its simulation has run that long when beat 0 begins.
 */
data class PlayheadSlideTiming(
    val slideMs: Double,
    val segmentStartsMs: List<Double>,
    val restEntriesMs: List<Double>,
    val arrivalMs: Double = 0.0,
)

/** How a [SimClock] advances. */
enum class SimClockMode {
    /** Show mode and export: rests run in real (or export) time and history is recorded. */
    Live,

    /** Live, but rests do not advance (ambient loops paused). */
    Paused,

    /**
     * Stills, PDF and reduced motion: a pure function of the segment with canonical beat timings,
     * no history. Rests show the state `stillMs` into the beat.
     */
    Canonical,

    /**
     * Timeline scrubbing and playback: the simulation runs on the Timeline's own time and beat
     * timings ([PlayheadSlideTiming]), so every playhead position has its own deterministic frame,
     * seeking (backward too) always lands on the same state, and beat boundaries do not jump.
     */
    Playhead,
}

/**
 * Maps the beat timeline onto simulation time (milliseconds since the slide appeared, before
 * pre-roll) so stepping through beats is scrubbable and repeatable.
 *
 * - Builds on beat `b` fire at `segmentStartMs(b) + delayMs`: the moment the step into `b` began.
 * - Resting on a beat runs the simulation in real time; a forward step continues from there.
 * - Stepping backward rewinds the simulation during the beat segment and lands exactly on the state
 *   the audience saw when they first entered the earlier beat (the beat-entry state).
 * - Live jumps continue canonically: [beatMs] per beat after the last beat whose timing was
 *   recorded live.
 * - [SimClockMode.Canonical] (stills) ignores recorded timings altogether: beat `b` starts at
 *   `b * beatMs` and stills show the state [stillMs] into a beat, so a canonical frame is the same
 *   however long the presenter rested on earlier beats.
 * - [SimClockMode.Playhead] (Timeline scrubbing) runs on the Timeline's own time and beat timings
 *   ([PlayheadSlideTiming]), so every playhead position has one deterministic frame.
 *
 * Instances are mutable and meant to be retained per slide and node for one render session.
 */
class SimClock(
    private val beatMs: Double = DEFAULT_BEAT_MS,
    private val stillMs: Double = DEFAULT_STILL_MS,
) {
    /** Recorded live start times (slide ms) of the segment entering each beat; -1 is the slide start. */
    private val segmentStarts = HashMap<Int, Double>()

    /** Recorded live arrival times (slide ms) at each beat's rest. */
    private val restEntries = HashMap<Int, Double>()

    /** Whether the last update was canonical; timing lookups then ignore recorded history. */
    private var canonicalTimings: Boolean = false

    private var lastSegment: SimSegment? = null
    private var lastT: Float = 0f
    private var lastNowMs: Double? = null
    private var forward: Boolean = true

    /** Anchor of the current animated segment: forward = sim at t 0; backward = sim when rewinding began. */
    private var anchorMs: Double = 0.0
    private var rewindFromT: Float = 1f
    private var rewindTargetMs: Double = 0.0

    /**
     * Current simulation time in slide milliseconds. While the slide arrives through a cross-slide
     * transition it is negative: the transition plays the [arrivalLeadMs] before beat 0 starts.
     */
    var simMs: Double = 0.0
        private set

    /**
     * How long (ms) the cross-slide transition into this slide plays before beat 0, as the clock
     * last saw it: a node shown with its slide appears when that transition starts, so its
     * simulation runs through it at 1x (see [SimAppearance.originMs]). 0 without a transition and
     * with canonical timings.
     */
    var arrivalLeadMs: Double = 0.0
        private set

    /**
     * Whether the last update used canonical timings ([SimClockMode.Canonical], or a playhead
     * update without Timeline timings): stills, PDF and reduced motion.
     */
    val usesCanonicalTimings: Boolean
        get() = canonicalTimings

    /** Highest beat whose builds belong in the schedule now (-1 = none). */
    var scheduledThroughBeat: Int = -1
        private set

    /**
     * Advances the clock to [segment] at canonical segment time [t] (of [effMs]) and frame time
     * [nowMs], and returns the simulation time to show. A `null` [nowMs] means no fresh frame time
     * (for example the first draw after frame ticking resumes): no time elapses and the next fresh
     * frame time becomes the new anchor.
     *
     * [playheadTiming] is, in [SimClockMode.Playhead], where the Timeline playhead is on this
     * slide and when each of its beats starts there. The simulation then runs on Timeline time, so
     * adjacent playhead positions show adjacent simulation times across every beat boundary.
     * Without it, the clock falls back to canonical timings, with rests at [stillMs].
     *
     * In [SimClockMode.Live], a [playheadTiming] means the Timeline drives the stage while its
     * playhead rests. A segment the clock did not just show is then a seek (a ruler click, a step
     * key, or a simulation that only appears once the seek has landed), so the clock first lands
     * at the playhead's time and runs live from there, instead of starting the beat over.
     */
    fun update(
        segment: SimSegment,
        t: Float,
        effMs: Float,
        nowMs: Double?,
        mode: SimClockMode,
        playheadTiming: PlayheadSlideTiming? = null,
    ): Double {
        // A step the presenter just played (the next or previous segment) carries on live; only a
        // jump the clock did not watch happen (a ruler click, a step key past a beat, a node that
        // first appears) lands on the playhead's time. Landing there on every step would rewind a
        // simulation that has been running live for longer than the Timeline's own beat timings.
        if (mode == SimClockMode.Live && playheadTiming != null && lastSegment != segment && !adjacent(lastSegment, segment) &&
            !startsWithAStep(lastSegment, segment, t)
        ) {
            update(segment, t, effMs, null, SimClockMode.Playhead, playheadTiming)
        }
        canonicalTimings = mode == SimClockMode.Canonical || (mode == SimClockMode.Playhead && playheadTiming == null)
        if (mode == SimClockMode.Playhead) {
            // Timings recorded live before the scrub no longer match the playhead's time. The
            // Timeline's own timings (or, without them, the canonical ones) replace them, and Live
            // time continues from the playhead's frame once the playhead rests.
            segmentStarts.clear()
            restEntries.clear()
            if (playheadTiming != null) {
                playheadTiming.segmentStartsMs.forEachIndexed { beat, ms -> segmentStarts[beat] = ms }
                playheadTiming.restEntriesMs.forEachIndexed { beat, ms -> restEntries[beat] = ms }
                // The arrival runs on its own transition time, so every playhead position in it maps
                // to the same simulation time at 1x, and its end meets the start of beat 0.
                arrivalLeadMs = if (segment == SimSegment.Arriving) effMs.toDouble().coerceAtLeast(0.0) else playheadTiming.arrivalMs
                simMs = when (segment) {
                    SimSegment.AtStart -> 0.0
                    SimSegment.Arriving -> arrivalTime(t, effMs)
                    else -> playheadTiming.slideMs.coerceAtLeast(0.0)
                }
            } else {
                arrivalLeadMs = 0.0
                simMs = canonicalTime(segment, t)
            }
            scheduledThroughBeat = canonicalScheduledThrough(segment)
            lastSegment = segment
            lastT = t
            lastNowMs = null
            forward = true
            anchorMs = simMs - t
            return simMs
        }
        if (canonicalTimings) {
            arrivalLeadMs = 0.0
            simMs = canonicalTime(segment, t)
            scheduledThroughBeat = canonicalScheduledThrough(segment)
            lastSegment = null
            lastNowMs = null
            return simMs
        }
        val previous = lastSegment
        val anchor = lastNowMs
        val elapsed = if (nowMs != null && anchor != null) (nowMs - anchor).coerceIn(0.0, MAX_FRAME_GAP_MS) else 0.0
        lastNowMs = nowMs
        when (segment) {
            is SimSegment.Rest -> rest(segment.beat, previous, elapsed, mode)
            SimSegment.AtStart -> {
                simMs = 0.0
                arrivalLeadMs = 0.0
                scheduledThroughBeat = -1
            }
            SimSegment.Entrance -> animated(
                segment, previous, t, effMs,
                fromEnd = { it == SimSegment.AtStart || it == SimSegment.Arriving },
                toEnd = { it == SimSegment.Rest(0) },
                enteringBeat = 0,
                rewindTarget = { 0.0 },
            )
            is SimSegment.Beat -> animated(
                segment, previous, t, effMs,
                fromEnd = { it == SimSegment.Rest(segment.fromBeat) },
                toEnd = { it == SimSegment.Rest(segment.fromBeat + 1) },
                enteringBeat = segment.fromBeat + 1,
                rewindTarget = { restEntryMs(segment.fromBeat) },
            )
            SimSegment.Arriving -> arriving(previous, t, effMs)
            is SimSegment.Leaving -> leaving(segment, previous, elapsed, mode)
        }
        lastSegment = segment
        lastT = t
        return simMs
    }

    /**
     * Start time (slide ms) of the segment entering [beat]: recorded live, else canonical. After a
     * canonical update, always canonical.
     */
    fun segmentStartMs(beat: Int): Double {
        if (beat < 0) return 0.0
        if (canonicalTimings) return beat * beatMs
        segmentStarts[beat]?.let { return it }
        if (beat == 0) return 0.0
        // Continue canonically from the latest earlier beat with a recorded timing.
        for (k in beat - 1 downTo 0) {
            val known = restEntries[k] ?: segmentStarts[k] ?: continue
            return known + (beat - k) * beatMs
        }
        return beat * beatMs
    }

    /** Arrival time (slide ms) at [beat]'s rest: recorded live, else the canonical segment start. */
    fun restEntryMs(beat: Int): Double =
        if (canonicalTimings) segmentStartMs(beat) else restEntries[beat] ?: segmentStartMs(beat)

    /**
     * A reprise slide's own playhead [timing], as the simulation of its hub settled on
     * [settledBeat] sees it. The hub's beats keep their canonical timings, and the reprise's
     * Timeline time runs on from the moment the hub settled on [settledBeat] (where a reprise shown
     * live starts too). While the reprise arrives, before its own first beat, the time holds at
     * that moment, so scrubbing onto, across and off the reprise never jumps back.
     */
    fun settledPlayheadTiming(timing: PlayheadSlideTiming, settledBeat: Int): PlayheadSlideTiming {
        val beatStarts = List(settledBeat.coerceAtLeast(0) + 1) { it * beatMs }
        return PlayheadSlideTiming(
            slideMs = beatStarts.last() + timing.slideMs.coerceAtLeast(0.0),
            segmentStartsMs = beatStarts,
            restEntriesMs = beatStarts,
        )
    }

    /**
     * The slide left the stage. The next update is a fresh arrival, not the continuation of the
     * segment shown last, so coming back (a jump, or a step back from the next slide) lands on the
     * beat's entry state. The recorded beat timings stay.
     */
    fun leaveStage() {
        lastSegment = null
        lastNowMs = null
        forward = true
    }

    /** Forgets every recorded timing (a slide re-entered from elsewhere starts fresh). */
    fun reset() {
        segmentStarts.clear()
        restEntries.clear()
        lastSegment = null
        lastNowMs = null
        canonicalTimings = false
        simMs = 0.0
        arrivalLeadMs = 0.0
        scheduledThroughBeat = -1
    }

    private fun rest(beat: Int, previous: SimSegment?, elapsed: Double, mode: SimClockMode) {
        scheduledThroughBeat = beat
        val continuing = previous == SimSegment.Rest(beat)
        val arrivedForward = (previous == SimSegment.Beat(beat - 1) && forward) ||
            (beat == 0 && previous == SimSegment.Entrance && forward)
        val arrivedBackward = previous == SimSegment.Beat(beat) && !forward
        // A beat whose transition takes no time (only sim builds) goes straight from rest to rest.
        val steppedForward = previous == SimSegment.Rest(beat - 1)
        val steppedBack = previous == SimSegment.Rest(beat + 1)
        // A step that snaps back to its rest mid-flight without playing backward was cancelled (a
        // video export, for one, starts a step, discards its first frames and starts it again).
        // The audience last saw the moment the step began, not the beat's first arrival.
        val cancelledStep = previous == SimSegment.Beat(beat) && forward
        // Likewise a cancelled step to the next slide: the simulation just carries on.
        val cancelledLeave = previous == SimSegment.Leaving(beat) && forward
        // The transition into the slide has landed on beat 0: the simulation carries on from the
        // arrival, which ended where beat 0 starts.
        val arrivedFromTransition = beat == 0 && previous == SimSegment.Arriving && forward
        when {
            continuing -> Unit
            arrivedFromTransition -> {
                restEntries[0] = 0.0
                forgetAfter(0, keepSegmentStartOf = 0)
                simMs = (simMs + if (mode == SimClockMode.Live) elapsed else 0.0).coerceAtLeast(0.0)
            }
            arrivedForward -> {
                restEntries[beat] = simMs
                forgetAfter(beat, keepSegmentStartOf = beat)
            }
            steppedForward -> {
                forward = true
                segmentStarts[beat] = simMs
                restEntries[beat] = simMs
                forgetAfter(beat, keepSegmentStartOf = beat)
            }
            cancelledStep -> simMs = segmentStarts[beat + 1] ?: restEntryMs(beat)
            cancelledLeave -> Unit
            arrivedBackward || steppedBack -> {
                forward = true
                simMs = restEntryMs(beat)
            }
            previous is SimSegment.Leaving && !forward -> simMs = restEntryMs(beat)
            else -> simMs = restEntryMs(beat)
        }
        if (mode == SimClockMode.Live && (continuing || arrivedForward || arrivedBackward || steppedForward || steppedBack)) simMs += elapsed
    }

    private fun animated(
        segment: SimSegment,
        previous: SimSegment?,
        t: Float,
        effMs: Float,
        fromEnd: (SimSegment) -> Boolean,
        toEnd: (SimSegment) -> Boolean,
        enteringBeat: Int,
        rewindTarget: () -> Double,
    ) {
        if (previous == segment) {
            when {
                t > lastT && !forward -> {
                    // Reversed back to forward mid-flight: continue forward from here.
                    forward = true
                    anchorMs = simMs - t
                }
                t < lastT && forward -> {
                    forward = false
                    startRewind(lastT.coerceAtLeast(t), rewindTarget())
                }
            }
        } else if (previous != null && toEnd(previous)) {
            forward = false
            startRewind(if (effMs > 0f) effMs else t, rewindTarget())
        } else if (previous != null && fromEnd(previous)) {
            forward = true
            // An arrival ends just before beat 0 starts (slide time 0).
            anchorMs = if (previous == SimSegment.Arriving) 0.0 else simMs
            segmentStarts[enteringBeat] = anchorMs
            forgetAfter(enteringBeat - 1, keepSegmentStartOf = enteringBeat)
        } else {
            // Jumped or scrubbed into the middle of a segment: canonical placement, nothing recorded.
            forward = true
            anchorMs = segmentStartMs(enteringBeat)
        }
        scheduledThroughBeat = enteringBeat
        simMs = if (forward) {
            anchorMs + t
        } else {
            val f = if (rewindFromT > 0f) (t / rewindFromT).coerceIn(0f, 1f) else 0f
            rewindTargetMs + (anchorMs - rewindTargetMs) * f
        }
    }

    private fun startRewind(fromT: Float, target: Double) {
        anchorMs = simMs
        rewindFromT = fromT
        rewindTargetMs = target
    }

    private fun arriving(previous: SimSegment?, t: Float, effMs: Float) {
        // This slide is the destination of a cross-slide transition. Played forward, the transition
        // runs before beat 0 (slide time -effMs to 0), so a simulation shown with its slide runs
        // through it at 1x from the moment it appears. Played backward out of one of its own beats,
        // the simulation rewinds to the state at the start of the transition. A rewind left over
        // from an earlier backward step, or a beat of an earlier visit, must not make a forward
        // arrival run faster than real time.
        // The transition can reverse mid-flight either way; the simulation then carries on from where
        // it is, never snapping. A transition that starts over from 0 is a fresh arrival.
        val playing = previous == SimSegment.Arriving && t > 0f
        val stillRewinding = playing && !forward && t <= lastT
        val reversedForward = playing && !forward && t > lastT
        val stillArriving = playing && forward && t >= lastT
        val reversedBackward = playing && forward && t < lastT
        val startsRewinding = isOwnBeat(previous) && (effMs <= 0f || t >= effMs / 2f)
        when {
            stillRewinding -> {
                simMs = rewindTargetMs + (anchorMs - rewindTargetMs) * rewindFraction(t)
            }
            reversedForward -> {
                forward = true
                anchorMs = simMs - lastT
                simMs = anchorMs + t
            }
            stillArriving -> simMs = anchorMs + t
            reversedBackward -> {
                forward = false
                startRewind(lastT, -arrivalLeadMs)
                simMs = rewindTargetMs + (anchorMs - rewindTargetMs) * rewindFraction(t)
            }
            startsRewinding -> {
                forward = false
                // Keep the lead the slide's beats ran with. A slide that was never entered through
                // this transition (a backward export starts on its last beat) has no lead, and
                // changing it here would move a slide-start node's local time forward by effMs.
                startRewind(if (effMs > 0f) effMs else t, -arrivalLeadMs)
                simMs = rewindTargetMs + (anchorMs - rewindTargetMs) * rewindFraction(t)
            }
            else -> {
                forward = true
                arrivalLeadMs = effMs.toDouble().coerceAtLeast(0.0)
                anchorMs = -arrivalLeadMs
                simMs = arrivalTime(t, effMs)
                scheduledThroughBeat = -1
            }
        }
    }

    /** How far a rewind from [rewindFromT] has still to go at transition time [t]: 1 at its start, 0 at its end. */
    private fun rewindFraction(t: Float): Double =
        if (rewindFromT > 0f) (t.toDouble() / rewindFromT).coerceIn(0.0, 1.0) else 0.0

    /** Slide time at transition time [t] of an arrival that lasts [effMs]: it ends at slide time 0. */
    private fun arrivalTime(t: Float, effMs: Float): Double {
        val lead = effMs.toDouble().coerceAtLeast(0.0)
        return (t.toDouble() - lead).coerceIn(-lead, 0.0)
    }

    /** Whether [segment] is one of this slide's own beats, which a backward arrival plays out of. */
    private fun isOwnBeat(segment: SimSegment?): Boolean =
        segment is SimSegment.Rest || segment == SimSegment.Entrance || segment is SimSegment.Beat

    private fun leaving(segment: SimSegment.Leaving, previous: SimSegment?, elapsed: Double, mode: SimClockMode) {
        val lastBeat = segment.lastBeat
        if (previous == segment) {
            if (forward && mode == SimClockMode.Live) simMs += elapsed
        } else if (previous == SimSegment.Rest(lastBeat)) {
            forward = true
            scheduledThroughBeat = lastBeat
            if (mode == SimClockMode.Live) simMs += elapsed
        } else {
            // Coming back to this slide from the next one: wait on the last beat's entry state.
            forward = false
            scheduledThroughBeat = lastBeat
            simMs = restEntryMs(lastBeat)
        }
    }

    /**
     * Whether a clock that has not shown anything yet first sees the start of an animated step: its
     * node appears with that step, which is played, not jumped to.
     */
    private fun startsWithAStep(previous: SimSegment?, next: SimSegment, t: Float): Boolean =
        previous == null && (next == SimSegment.Entrance || next is SimSegment.Beat) && t <= STEP_START_SLACK_MS

    /** Whether [next] directly follows or precedes [previous] on the slide's beat timeline. */
    private fun adjacent(previous: SimSegment?, next: SimSegment): Boolean {
        if (previous == null) return false
        fun forward(a: SimSegment, b: SimSegment): Boolean = when (b) {
            SimSegment.Entrance -> a == SimSegment.AtStart || a == SimSegment.Arriving
            is SimSegment.Rest -> a == SimSegment.Beat(b.beat - 1) || a == SimSegment.Rest(b.beat - 1) ||
                (b.beat == 0 && (a == SimSegment.Entrance || a == SimSegment.Arriving))
            is SimSegment.Beat -> a == SimSegment.Rest(b.fromBeat)
            is SimSegment.Leaving -> a == SimSegment.Rest(b.lastBeat)
            else -> false
        }
        return forward(previous, next) || forward(next, previous)
    }

    private fun forgetAfter(beat: Int, keepSegmentStartOf: Int) {
        segmentStarts.keys.removeAll { it > beat && it != keepSegmentStartOf }
        restEntries.keys.removeAll { it > beat }
    }

    private fun canonicalTime(segment: SimSegment, t: Float): Double = when (segment) {
        SimSegment.AtStart, SimSegment.Arriving -> 0.0
        is SimSegment.Rest -> restEntryMs(segment.beat) + stillMs
        SimSegment.Entrance -> t.toDouble()
        is SimSegment.Beat -> segmentStartMs(segment.fromBeat + 1) + t
        is SimSegment.Leaving -> restEntryMs(segment.lastBeat) + stillMs
    }

    private fun canonicalScheduledThrough(segment: SimSegment): Int = when (segment) {
        SimSegment.AtStart, SimSegment.Arriving -> -1
        is SimSegment.Rest -> segment.beat
        SimSegment.Entrance -> 0
        is SimSegment.Beat -> segment.fromBeat + 1
        is SimSegment.Leaving -> segment.lastBeat
    }

    companion object {
        /** Canonical length of a beat for jumps and stills. */
        const val DEFAULT_BEAT_MS: Double = 2000.0

        /** How far into a beat stills sample the simulation. */
        const val DEFAULT_STILL_MS: Double = 1000.0

        /** How far (ms) into a step a node that appears with it may first be drawn and still count as playing it. */
        private const val STEP_START_SLACK_MS: Float = 100f

        /** Longest frame gap counted as elapsed time (a stalled window does not fast-forward). */
        const val MAX_FRAME_GAP_MS: Double = 250.0
    }
}
