package dev.sebastiano.ciacola.document

/**
 * Resolves one matched element's Magic Move timing from `transition.elements[nodeId]`.
 *
 * An element without a duration or curve override keeps the transition's shared move phase
 * exactly, so decks that never set `elements` plan the same tracks as before. A per element delay
 * is `transition.stagger.manual[nodeId]`, which the planner already applies.
 */
object MagicMoveElementTiming {

    /** The resolved move curve and duration for one matched element. */
    data class Resolved(val curve: Curve, val durationMs: Int)

    /**
     * Returns the element's move curve and duration: the override's values where set, otherwise the
     * shared [moveCurve] and [moveDurationMs]. A spring curve settles in its own time, as for the
     * shared phase.
     */
    fun resolve(element: MagicMoveElementSpec?, moveCurve: Curve, moveDurationMs: Int): Resolved {
        if (!overridesTiming(element)) return Resolved(moveCurve, moveDurationMs)
        val curve = element!!.curve ?: moveCurve
        val duration = when (curve) {
            is Curve.Spring -> CurveEvaluator.springSettleDurationMs(curve.damping, curve.stiffness)
            else -> (element.durationMs ?: moveDurationMs).coerceAtLeast(0)
        }
        return Resolved(curve, duration)
    }

    /**
     * The parent phases a text element's morph schedule sees. The override's duration is the base
     * the morph phases share, and its curve is the move curve, so the transition's shared move phase
     * duration or curve must not replace them for this element.
     */
    fun textParentPhases(element: MagicMoveElementSpec?, phases: Phases?): Phases? {
        if (!overridesTiming(element) || phases?.move == null) return phases
        val move = phases.move
        return phases.copy(
            move = move.copy(
                durationMs = if (element!!.durationMs != null) null else move.durationMs,
                curve = if (element.curve != null) null else move.curve,
            ),
        )
    }

    private fun overridesTiming(element: MagicMoveElementSpec?): Boolean =
        element != null && (element.curve != null || element.durationMs != null)
}
