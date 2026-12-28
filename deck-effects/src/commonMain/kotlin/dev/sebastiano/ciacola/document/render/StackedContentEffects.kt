package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.Modifier

/**
 * Draws the content effect of a node. With [stacksEffects], a container that brings its children in or
 * out one by one can play its own content effect on the node at the same time. That one goes around the
 * effect of the node, so a child with a `shimmer` still waits for the `sparkle` of its container.
 *
 * Both effects sweep over the same [ink]. Only the effect of the node measures it, because the ink that
 * the outer effect sees changes while the inner one plays.
 */
internal fun Modifier.documentContentEffects(
    evalProvider: () -> EvaluatedNodeFrame,
    stacksEffects: Boolean,
    reducedMotion: Boolean,
    ink: ContentEffectInk,
    overflow: NodeVisualOverflow,
): Modifier {
    val around = if (stacksEffects) {
        applyDocumentContentEffect(
            effectProvider = { evalProvider().containerContentEffect },
            reducedMotion = reducedMotion,
            ink = ink,
            overflow = overflow,
            measuresInk = false,
        )
    } else {
        this
    }
    return around.applyDocumentContentEffect(
        effectProvider = { evalProvider().contentEffect },
        reducedMotion = reducedMotion,
        ink = ink,
        overflow = overflow,
    )
}
