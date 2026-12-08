package dev.sebastiano.ciacola.document

/**
 * Plans one unmatched Magic Move object's exit or enter track, honouring the node's own
 * `magicMove.exit` / `magicMove.enter` timing ([UnmatchedMotion.delayMs], [UnmatchedMotion.durationMs]
 * and [UnmatchedMotion.curve]).
 *
 * A node without its own timing keeps the transition's phase exactly, so decks that never set
 * those fields plan the same tracks as before. The node's stagger offset ([staggerMs]) always adds
 * on top of the delay, as it does for the shared phase.
 */
object MagicMoveUnmatchedTiming {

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
     * The track of the unmatched [node] on [phase]. With [cutAtMs] set (a transition without
     * `fadeUnmatched`) the object cuts at that time and its own timing is ignored.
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
