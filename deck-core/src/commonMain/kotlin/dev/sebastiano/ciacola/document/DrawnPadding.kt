package dev.sebastiano.ciacola.document

/**
 * This padding as the stage draws it: a negative side counts as 0. Code that measures an element or finds
 * its place has to use it too, or its result does not match the picture.
 */
fun PaddingSpec.drawn(): PaddingSpec = PaddingSpec(
    left = left.coerceAtLeast(0.0),
    top = top.coerceAtLeast(0.0),
    right = right.coerceAtLeast(0.0),
    bottom = bottom.coerceAtLeast(0.0),
)

/** The padding that the stage draws in a container: the sum of its [own] padding and the one of its [surface]. */
fun drawnContainerPadding(own: PaddingSpec?, surface: PaddingSpec?): PaddingSpec = PaddingSpec(
    left = (own?.left ?: 0.0) + (surface?.left ?: 0.0),
    top = (own?.top ?: 0.0) + (surface?.top ?: 0.0),
    right = (own?.right ?: 0.0) + (surface?.right ?: 0.0),
    bottom = (own?.bottom ?: 0.0) + (surface?.bottom ?: 0.0),
).drawn()
