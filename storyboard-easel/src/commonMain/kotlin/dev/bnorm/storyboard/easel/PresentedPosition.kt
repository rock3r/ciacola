package dev.bnorm.storyboard.easel

import androidx.compose.runtime.Immutable
import dev.bnorm.storyboard.Storyboard

/**
 * Where the stage of an [Animatic] is: the segment that starts at state [fromStateIndex],
 * [fraction] of the way through it, showing storyboard [index]. See [Animatic.presentedPosition].
 */
@Immutable
data class PresentedPosition(
    val fromStateIndex: Int,
    val fraction: Float,
    val index: Storyboard.Index,
)
