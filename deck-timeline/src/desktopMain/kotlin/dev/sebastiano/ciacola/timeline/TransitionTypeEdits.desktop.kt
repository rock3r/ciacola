package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType

/**
 * This transition as a [newType], without the options that only the old type plays. The inspector has
 * no control for them on the new type, so the author could not remove them. A direction stays when the
 * new type plays it too.
 */
internal fun TransitionSpec.withType(newType: TransitionType): TransitionSpec {
    if (newType == type) return this
    val isWipe = newType == TransitionType.Wipe
    val isMagicMove = newType == TransitionType.MagicMove
    return copy(
        type = newType,
        direction = direction?.let { resolveTransitionDirection(type, it)?.first }?.takeIf(newType::playsDirection),
        shape = shape.takeIf { isWipe },
        count = count.takeIf { isWipe },
        fadeUnmatched = fadeUnmatched || !isMagicMove,
        unmatchedExit = unmatchedExit.takeIf { isMagicMove },
        unmatchedEnter = unmatchedEnter.takeIf { isMagicMove },
        elements = if (isMagicMove) elements else emptyMap(),
    )
}

/** Whether this type plays [direction], an option value of [resolveTransitionDirection]. */
private fun TransitionType.playsDirection(direction: String): Boolean = when (this) {
    // These two turn around one axis, so they have no diagonals.
    TransitionType.Flip, TransitionType.Cube -> direction in setOf("left", "right", "up", "down")
    else -> resolveTransitionDirection(this, direction)?.first == direction
}
