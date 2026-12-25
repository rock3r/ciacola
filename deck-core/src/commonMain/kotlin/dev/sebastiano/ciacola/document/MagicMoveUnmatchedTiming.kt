package dev.sebastiano.ciacola.document

/**
 * Plans one unmatched Magic Move object's exit or enter track, honouring the node's own
 * `magicMove.exit` / `magicMove.enter` timing ([UnmatchedMotion.delayMs], [UnmatchedMotion.durationMs]
 * and [UnmatchedMotion.curve]).
 *
 * A node without its own timing keeps the transition's phase exactly, so decks that never set
 * those fields plan the same tracks as before. The node's stagger offset ([staggerMs]) always adds
 * on top of the delay, as it does for the shared phase.
 *
 * Only a slide's top-level nodes play their own motion: playback carries an unmatched container's
 * descendants in and out with the container, so a nested node's own `magicMove` would never show,
 * and its track copies the container's ([sideTracks]). The planner, the Studio and the lint all use
 * [playsOwnMotion] so no bar promises timing that playback ignores.
 */
object MagicMoveUnmatchedTiming {

    /** Whether [nodeId] on [slide] plays its own `magicMove` exit / enter: only a top-level node does. */
    fun playsOwnMotion(slide: SlideSpec, nodeId: String): Boolean = slide.nodes.any { it.id == nodeId }

    /** The phase a side of the transition plays its unmatched objects on, before any node's own timing. */
    data class Phase(
        /** `transition.delayMs`, which a node's own delay adds to. */
        val transitionDelayMs: Int,
        /** The phase's own timing (`phases.exit` or `phases.enter`). */
        val timing: Timing?,
        /** `transition.delayMs + phase.delayMs`. */
        val baseDelayMs: Int,
        val curve: Curve,
        val durationMs: Int,
        /** The transition's duration when the phase sets none. */
        val defaultDurationMs: Int,
    )

    /** The exit or enter [Phase] of [transition], with the defaults of the theme's [themeMotion]. */
    fun phaseOf(transition: TransitionSpec, themeMotion: ThemeMotionDefaults?, exiting: Boolean): Phase {
        val timing = if (exiting) transition.phases?.exit else transition.phases?.enter
        val delay = transition.delayMs ?: 0
        val defaultDuration = transition.durationMs ?: themeMotion?.durationMs ?: SegmentPlanner.DEFAULT_DURATION_MS
        val curve = timing?.curve ?: transition.curve ?: themeMotion?.curve ?: Curve.EaseInOut
        val duration = when (curve) {
            is Curve.Spring -> CurveEvaluator.springSettleDurationMs(curve.damping, curve.stiffness)
            else -> (timing?.durationMs ?: defaultDuration).coerceAtLeast(0)
        }
        return Phase(delay, timing, delay + (timing?.delayMs ?: 0), curve, duration, defaultDuration)
    }

    /**
     * When the last child of a matched container in [pairs] that exists on one slide only has left or
     * arrived, or 0 when there is none. Such a child has no track of its own: the container draws it
     * on [exit] or [enter]. A side without its own phase timing follows the container's move instead.
     */
    internal fun oneSidedChildrenEndMs(pairs: List<MatchedPair>, fromLastBeat: Int, exit: Phase, enter: Phase): Int {
        var end = 0
        fun visit(from: NodeSpec, to: NodeSpec, childFromIds: Map<String, String>) {
            val before = TravellingChildPairing.leaving(from.children, fromLastBeat)
            val after = TravellingChildPairing.arriving(to.children)
            val moving = after.mapNotNull { b -> before.firstOrNull { it.id == childFromIds[b.id] }?.let { a -> a to b } }
            if (exit.timing != null && moving.size < before.size) end = maxOf(end, exit.baseDelayMs + exit.durationMs)
            if (enter.timing != null && moving.size < after.size) end = maxOf(end, enter.baseDelayMs + enter.durationMs)
            for ((a, b) in moving) visit(a, b, childFromIds)
        }
        for (pair in pairs) visit(pair.fromNode, pair.toNode, pair.childFromIds)
        return end
    }

    /** The resolved delay (before stagger), curve and duration of one node on [phase]. */
    data class Resolved(val baseDelayMs: Int, val curve: Curve, val durationMs: Int)

    fun resolve(motion: UnmatchedMotion?, phase: Phase): Resolved {
        if (motion == null || (motion.delayMs == null && motion.durationMs == null && motion.curve == null)) {
            return Resolved(phase.baseDelayMs, phase.curve, phase.durationMs)
        }
        val curve = motion.curve ?: phase.curve
        val duration = when (curve) {
            is Curve.Spring -> CurveEvaluator.springSettleDurationMs(curve.damping, curve.stiffness)
            else -> (motion.durationMs ?: phase.timing?.durationMs ?: phase.defaultDurationMs).coerceAtLeast(0)
        }
        val base = motion.delayMs?.let { phase.transitionDelayMs + it.coerceAtLeast(0) } ?: phase.baseDelayMs
        return Resolved(base, curve, duration)
    }

    /**
     * The [entries] that take a place in the stagger order: all but those that a container in [entries]
     * carries ([sideTracks]). Those move with it, so they must not hold up what comes after it.
     */
    internal fun withOwnStagger(entries: List<SegmentStaggerOrdering.FlatNodeEntry>): List<SegmentStaggerOrdering.FlatNodeEntry> {
        val roots = entries.filter { it.ancestors.isEmpty() }.mapTo(HashSet()) { it.node.id }
        return entries.filter { entry -> entry.ancestors.firstOrNull()?.id !in roots }
    }

    /**
     * The exit or enter tracks of one side's unmatched [entries], in order. A top-level object gets
     * [track] with its stagger offset ([staggerMsFor]). A descendant of an unmatched top-level
     * container is carried by it in playback, so its track is a copy of the container's (its delay,
     * duration and curve): its bar shows the motion it really has, and it never lengthens the segment.
     */
    internal fun sideTracks(
        entries: List<SegmentStaggerOrdering.FlatNodeEntry>,
        exiting: Boolean,
        phase: Phase,
        cutAtMs: Int?,
        staggerMsFor: (nodeId: String) -> Int,
    ): List<TrackPlan> {
        val byRoot = HashMap<String, TrackPlan>()
        return entries.map { entry ->
            val carrier = entry.ancestors.firstOrNull()?.let { byRoot[it.id] }
            carrier?.copy(nodeId = entry.node.id)
                ?: track(entry.node, exiting, staggerMsFor(entry.node.id), phase, cutAtMs).also {
                    if (entry.ancestors.isEmpty()) byRoot[entry.node.id] = it
                }
        }
    }

    /**
     * The track of the unmatched top-level [node] on [phase]. With [cutAtMs] set (a transition
     * without `fadeUnmatched`) the object cuts at that time and its own timing is ignored.
     */
    fun track(
        node: NodeSpec,
        exiting: Boolean,
        staggerMs: Int,
        phase: Phase,
        cutAtMs: Int?,
    ): TrackPlan {
        val own = resolve(node.magicMove?.let { if (exiting) it.exit else it.enter }, phase)
        val start = cutAtMs ?: (own.baseDelayMs + staggerMs)
        return TrackPlan(
            nodeId = node.id,
            buildId = null,
            startMs = start,
            endMs = if (cutAtMs != null) start else start + own.durationMs,
            curve = if (cutAtMs != null) phase.curve else own.curve,
            pieces = null,
            kind = if (exiting) TrackKind.TransitionExit else TrackKind.TransitionEnter,
        )
    }
}
