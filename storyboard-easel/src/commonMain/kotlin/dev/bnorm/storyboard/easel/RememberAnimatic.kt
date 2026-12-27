package dev.bnorm.storyboard.easel

import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.rememberTransition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import dev.bnorm.storyboard.Storyboard

private class RetainedAnimaticHolder(var current: Animatic? = null)

/**
 * Remembers an [Animatic] for [storyboard]. When [storyboard] gives another storyboard, the new
 * animatic starts where the previous one was: on the same index, clamped to the new storyboard.
 *
 * @param restoreIndex Finds a beat of the previous storyboard in the new one, for a caller that knows
 *   which scenes moved. It runs while composing, only when the storyboard changes, so the first frame
 *   of the new storyboard already shows the right scene. Without it, scenes are matched by number.
 */
@Composable
fun rememberAnimatic(
    initialIndex: Storyboard.Index = Storyboard.Index(0, 0),
    backwardNavigation: BackwardNavigation = BackwardNavigation.Instant,
    restoreIndex: ((Storyboard.Index) -> Storyboard.Index)? = null,
    storyboard: () -> Storyboard,
): Animatic {
    val holder = remember { RetainedAnimaticHolder() }
    val builtStoryboard = remember(storyboard) { storyboard() }
    val states = remember(builtStoryboard) { Animatic.buildStates(builtStoryboard) }

    // The previous animatic's position is read without observing it: a navigation must not
    // recompose the caller through these one-time reads.
    val position = remember(builtStoryboard) {
        Snapshot.withoutReadObservation {
            retainedPosition(holder.current, builtStoryboard, initialIndex, restoreIndex ?: { it })
        }
    }
    val transitionState = remember(builtStoryboard) {
        SeekableTransitionState(states.find { it.index == position.index } ?: states.first())
    }

    // The transition reads its current and target state while composing. It is remembered in its own
    // scope, so a navigation recomposes that scope only, not the caller of rememberAnimatic.
    val transitionHost = remember { AnimaticTransitionHost() }
    AnimaticTransition(transitionState, transitionHost)
    val transition = transitionHost.transition!!
    val animatic = remember(builtStoryboard, states, transitionState, transition) {
        Snapshot.withoutReadObservation {
            val prev = holder.current
            Animatic(builtStoryboard, states, transitionState, transition).also { next ->
                if (prev != null && position.isPausedInside) {
                    next.retainScrubPositionFrom(prev, position.index)
                }
                holder.current = next
            }
        }
    }
    // A plain property, not a key: changing the policy must not rebuild the animatic.
    animatic.backwardNavigation = backwardNavigation
    LaunchedEffect(animatic) {
        animatic.restoreRetainedScrubIfNeeded()
    }
    return animatic
}

/** Where a new animatic starts: on [index], or paused between it and the next beat when [isPausedInside]. */
private class RetainedPosition(val index: Storyboard.Index, val isPausedInside: Boolean)

private fun retainedPosition(
    prev: Animatic?,
    builtStoryboard: Storyboard,
    initialIndex: Storyboard.Index,
    restoreIndex: (Storyboard.Index) -> Storyboard.Index,
): RetainedPosition {
    val indices = builtStoryboard.indices
    if (prev == null) return RetainedPosition(clampStoryboardIndex(indices, initialIndex), isPausedInside = false)
    // If an advance() was in flight when the storyboard rebuilt (e.g. a theme switch mid-slide),
    // land on its destination beat rather than snapping back to the starting beat.
    // A seek that rests before a transition starts still shows the beat it leaves, so that beat stays.
    val restsBeforeLeaving = prev.restedAtBoundaryBySeek &&
        prev.stateDescriptors.getOrNull(prev.presentedPosition.fromStateIndex)?.isBoundaryEnd == true
    val target = restoreIndex(if (restsBeforeLeaving) prev.currentIndex else prev.targetIndex)
    if (prev.isRestingMidSegment) {
        // A scrub is paused between two beats. It can stay there only while one still follows the
        // other: with another scene between them, the same place would show that scene instead.
        val from = indices.indexOf(restoreIndex(prev.currentIndex))
        if (from >= 0 && indices.getOrNull(from + 1) == target) {
            return RetainedPosition(indices[from], isPausedInside = true)
        }
    }
    return RetainedPosition(clampStoryboardIndex(indices, target), isPausedInside = false)
}

/** The transition that [AnimaticTransition] remembered, read by its caller in the same pass. */
private class AnimaticTransitionHost {
    var transition: Transition<Animatic.LinkedState<*>>? = null
}

/**
 * Remembers the animatic's [Transition] and keeps its target state observed, in a recompose scope of
 * its own. `rememberTransition` reads the current and target state while composing, and the read of
 * `targetState` keeps the seekable state's composition continuation moving on CMP 1.13+ even before
 * a caller mounts `Easel(animatic)`. Only this scope recomposes on a navigation.
 */
@Composable
private fun AnimaticTransition(
    transitionState: SeekableTransitionState<Animatic.LinkedState<*>>,
    host: AnimaticTransitionHost,
) {
    val transition = rememberTransition(transitionState, label = "Animatic")
    // A plain field on a remembered holder, not snapshot state: the caller reads it right after
    // this call in the same pass, and the instance only changes with transitionState.
    host.transition = transition
    transition.targetState
}
