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

@Composable
fun rememberAnimatic(
    initialIndex: Storyboard.Index = Storyboard.Index(0, 0),
    backwardNavigation: BackwardNavigation = BackwardNavigation.Instant,
    storyboard: () -> Storyboard,
): Animatic {
    val holder = remember { RetainedAnimaticHolder() }
    val builtStoryboard = remember(storyboard) { storyboard() }
    val states = remember(builtStoryboard) { Animatic.buildStates(builtStoryboard) }

    // The previous animatic's position is read without observing it: a navigation must not
    // recompose the caller through these one-time reads.
    val transitionState = remember(builtStoryboard) {
        Snapshot.withoutReadObservation { retainedTransitionState(holder.current, builtStoryboard, states, initialIndex) }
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
                if (prev != null && prev.isRestingMidSegment) {
                    next.retainScrubPositionFrom(prev)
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

private fun retainedTransitionState(
    prev: Animatic?,
    builtStoryboard: Storyboard,
    states: List<Animatic.LinkedState<*>>,
    initialIndex: Storyboard.Index,
): SeekableTransitionState<Animatic.LinkedState<*>> {
    // If an advance() was in flight when the storyboard rebuilt (e.g. a theme switch mid-slide),
    // land on its destination beat rather than snapping back to the starting beat.
    val desiredIndex = if (prev != null && !prev.isRestingMidSegment) {
        prev.targetIndex
    } else {
        prev?.currentIndex ?: initialIndex
    }
    val clampedIndex = clampStoryboardIndex(builtStoryboard.indices, desiredIndex)
    val initialState = states.find { it.index == clampedIndex } ?: states.first()
    return SeekableTransitionState(initialState)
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
