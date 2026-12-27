package dev.sebastiano.ciacola.document

import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic

/**
 * The slide and Build Step that the stage shows now. A playhead parked at the very start of a slide's
 * transition still shows the slide it leaves, while [Animatic.targetIndex] already names the next one.
 * When resting at `0f` on a slide's `Frame.Start` boundary, this is that slide's first step rather than
 * the previous slide.
 */
fun Animatic.presentedStageIndex(): Storyboard.Index {
    // One read of the presented position, so a frozen settle reports the frame on screen.
    val position = presentedPosition
    val activeDesc = stateDescriptors.getOrNull(position.fromStateIndex)
    if (activeDesc?.isBoundaryStart == true && position.fraction <= 0f) {
        return Storyboard.Index(activeDesc.sceneIndex.coerceAtLeast(0), 0)
    }
    val idx = position.index
    return Storyboard.Index(idx.sceneIndex.coerceAtLeast(0), idx.frameIndex.coerceAtLeast(0))
}

/**
 * `true` when the stage shows [index] and is not on its way to another step, so a jump to [index] is not
 * needed. Both halves count: a playhead parked at the start of a transition names the next slide as its
 * target while it shows the one before, and a jump that still lands shows the step that it leaves.
 */
fun Animatic.staysOn(index: Storyboard.Index): Boolean = targetIndex == index && presentedStageIndex() == index
