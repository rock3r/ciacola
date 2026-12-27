package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable

/**
 * The padding of a code card while an animation changes it: [share] of the way from [from] (0) to
 * [to] (1). A side that is `null` draws the padding of the default card, which only the renderer knows.
 */
@Immutable
data class CodePaddingBlend(val from: PaddingSpec?, val to: PaddingSpec?, val share: Double)
