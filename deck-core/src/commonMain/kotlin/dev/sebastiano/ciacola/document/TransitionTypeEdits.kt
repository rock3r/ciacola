package dev.sebastiano.ciacola.document

/**
 * This transition as a [newType], without the options that only the old type plays. The inspector has
 * no control for them on the new type, so the author could not remove them. A direction stays when the
 * new type plays it too.
 */
fun TransitionSpec.withType(newType: TransitionType): TransitionSpec {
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

/**
 * Resolves persisted transition direction aliases and transition-specific defaults consistently
 * with `DocumentThemeAndColorResolver.toSlideTransitionV2`, returning `(canonicalOptionValue, label)`.
 */
fun resolveTransitionDirection(type: TransitionType, rawDirection: String?): Pair<String, String>? {
    val normalized = rawDirection?.let(::normalizedDirection)
    return when (type) {
        TransitionType.Iris -> when (normalized) {
            "out", "close", "shrink", "tocenter" -> "out" to "Out"
            else -> "in" to "In"
        }

        TransitionType.Scale, TransitionType.Zoom -> if (normalized == "out") "out" to "Out" else "in" to "In"

        TransitionType.Split -> SPLIT_DIRECTION_OPTIONS.firstOrNull { it.first.lowercase() == normalized } ?: SPLIT_DIRECTION_OPTIONS.first()

        TransitionType.Push,
        TransitionType.Slide,
        TransitionType.Reveal,
        TransitionType.Wipe,
        TransitionType.Flip,
        TransitionType.Cube,
        -> namedSide(normalized) ?: if (type == TransitionType.Wipe) "right" to "Right" else "left" to "Left"

        else -> null
    }
}

/**
 * Whether [direction] names a direction for a `push`, `slide`, `reveal`, `wipe` or `iris`. Any other
 * name plays the default. Always `true` for the other types, which have their own names or none.
 */
internal fun isKnownTransitionDirection(type: TransitionType, direction: String): Boolean = when (type) {
    TransitionType.Push, TransitionType.Slide, TransitionType.Reveal, TransitionType.Wipe ->
        namedSide(normalizedDirection(direction)) != null
    TransitionType.Iris -> normalizedDirection(direction) in IRIS_DIRECTIONS
    else -> true
}

private val IRIS_DIRECTIONS = setOf("in", "open", "expand", "fromcenter", "out", "close", "shrink", "tocenter")

private fun normalizedDirection(raw: String): String = raw.trim().lowercase().replace("-", "").replace("_", "").replace(" ", "")

/** The direction that a normalized name stands for, or `null` for an unknown name. */
private fun namedSide(normalized: String?): Pair<String, String>? = when (normalized) {
    "lefttoright", "right", "fromleft", "starttoend", "11" -> "right" to "Right"
    "righttoleft", "left", "fromright", "endtostart", "12" -> "left" to "Left"
    "bottomtotop", "up", "frombottom", "13" -> "up" to "Up"
    "toptobottom", "down", "fromtop", "14" -> "down" to "Down"
    "bottomlefttotopright", "frombottomleft", "upright", "21" -> "bottomLeftToTopRight" to "Up-Right"
    "toplefttobottomright", "fromtopleft", "downright", "22" -> "topLeftToBottomRight" to "Down-Right"
    "bottomrighttotopleft", "frombottomright", "upleft", "23" -> "bottomRightToTopLeft" to "Up-Left"
    "toprighttobottomleft", "fromtopright", "downleft", "24" -> "topRightToBottomLeft" to "Down-Left"
    else -> null
}

/** The directions of a `split`, each with its name. */
val SPLIT_DIRECTION_OPTIONS: List<Pair<String, String>> = listOf(
    "verticalOut" to "Vertical out",
    "verticalIn" to "Vertical in",
    "horizontalOut" to "Horizontal out",
    "horizontalIn" to "Horizontal in",
)
