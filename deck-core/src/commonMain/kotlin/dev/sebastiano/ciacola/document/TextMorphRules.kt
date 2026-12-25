package dev.sebastiano.ciacola.document

/**
 * Whether going from [from] to [to] needs a text morph between the two endpoint layouts. Payloads
 * that differ only in variable font axes keep the same glyphs, so they re-lay out at rest with
 * interpolated coordinates instead. The surface behind the text blends by itself: it moves the glyphs
 * only when its padding changes.
 *
 * The planner and the renderer both decide with this rule, so a morph always has its planned pieces.
 */
fun needsTextMorph(from: TextPayload, to: TextPayload): Boolean {
    if (from == to) return false
    val surface = if (from.surface?.padding == to.surface?.padding) to.surface else from.surface
    return from.copy(axes = to.axes, morph = to.morph, surface = surface) != to
}

/**
 * These phases as a text morph reads them. The morph starts when the move phase starts, so its track
 * already waits for the delay of that phase: here every delay counts from that moment.
 */
fun Phases.relativeToMove(): Phases {
    val moveDelay = move?.delayMs ?: 0
    if (moveDelay == 0) return this
    // A phase without a delay stays without one: the morph then gives it its place in the usual order.
    fun Timing.relative() = copy(delayMs = delayMs?.let { (it - moveDelay).coerceAtLeast(0) })
    return Phases(exit = exit?.relative(), move = move?.copy(delayMs = 0), enter = enter?.relative())
}

/**
 * The phases of a Build Step as a text morph on that step reads them. A morph that waits for another
 * animation ([isSequenced]) starts right after it, without the delay of the move phase.
 */
fun Phases.forTextChange(isSequenced: Boolean): Phases = if (isSequenced) this else relativeToMove()
