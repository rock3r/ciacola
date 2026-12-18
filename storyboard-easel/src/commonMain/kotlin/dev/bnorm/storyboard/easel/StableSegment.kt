package dev.bnorm.storyboard.easel

import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.Transition
import kotlin.math.abs

/**
 * Returns `true` while the root [Transition] is actively transitioning between two distinct states
 * (`root.currentState != root.targetState`).
 *
 * Walking up to the root transition prevents a sub-transition created via `createChildTransition`
 * from reading a stale `currentState != targetState` after the root has already snapped back to
 * rest via `SeekableTransitionState.snapTo`.
 */
@Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
val Transition<*>.isSegmentActive: Boolean
    get() {
        var root: Transition<*> = this
        while (root.parentTransition != null) {
            root = root.parentTransition!!
        }
        return root.currentState != root.targetState
    }

/**
 * Returns a `(from, to)` pair for this transition that collapses to `(targetState, targetState)`
 * whenever the root transition is at rest (`!isSegmentActive`), and returns
 * `(currentState, targetState)` while a segment is actively running or scrubbed.
 */
fun <S> Transition<S>.stableSegment(): Pair<S, S> =
    if (isSegmentActive) currentState to targetState else targetState to targetState

/**
 * Progress `[0f..1f]` through the root [Transition]'s active segment relative to its effective
 * changing-animation duration, or `1f` when resting (`!isSegmentActive`).
 */
@Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
val Transition<*>.segmentProgressFraction: Float
    get() {
        var root: Transition<*> = this
        while (root.parentTransition != null) {
            root = root.parentTransition!!
        }
        if (root.currentState == root.targetState) return 1f
        val effective = root.effectiveSegmentDurationNanos().takeIf { it > 0L } ?: root.totalDurationNanos
        if (effective <= 0L) return 1f
        return (root.playTimeNanos.toDouble() / effective.toDouble()).toFloat().coerceIn(0f, 1f)
    }

/**
 * The longest duration among the animations in this transition tree that change their value in the
 * active segment, or `0` while this transition rests.
 *
 * The walk allocates nothing per call: it uses index loops over the snapshot lists, and it checks
 * whether an animation changes its value only when that animation could raise the result.
 */
fun Transition<*>.effectiveSegmentDurationNanos(): Long = longestChangingDurationNanos(floorNanos = 0L, memo = null)

/**
 * Same result as [effectiveSegmentDurationNanos]. [memo] remembers, per animation, whether it
 * changes its value, so repeated calls in one frame (one per animated node) do not convert the
 * animation's values to vectors again.
 */
fun Transition<*>.effectiveSegmentDurationNanos(memo: SegmentValueChangeMemo): Long =
    longestChangingDurationNanos(floorNanos = 0L, memo = memo)

// The maximum does not depend on the order of the walk, so an animation that cannot beat the
// longest duration found so far does not need the (more expensive) value-change check.
private fun Transition<*>.longestChangingDurationNanos(floorNanos: Long, memo: SegmentValueChangeMemo?): Long {
    if (currentState == targetState) return floorNanos
    var longest = floorNanos
    val animations = animations
    for (i in 0 until animations.size) {
        val animation = animations[i].animation
        val duration = animation.durationNanos
        if (duration > longest && (memo?.changesValue(animation) ?: animation.changesSegmentValue())) {
            longest = duration
        }
    }
    val children = transitions
    for (i in 0 until children.size) {
        longest = children[i].longestChangingDurationNanos(longest, memo)
    }
    return longest
}

/**
 * Remembers whether each [TargetBasedAnimation] changes its value in the active segment, keyed on
 * the animation and on the identity of its initial and target values. When Compose retargets an
 * animation, it creates a new animation or assigns new value objects to it, so a remembered answer
 * stays correct while the animation and both value references are the same.
 *
 * Not thread-safe: use one instance per render mount.
 */
class SegmentValueChangeMemo {
    private class Entry(var initialValue: Any?, var targetValue: Any?, var changes: Boolean)

    private val entries = HashMap<TargetBasedAnimation<*, *>, Entry>()

    internal fun changesValue(animation: TargetBasedAnimation<*, *>): Boolean {
        val initialValue = animation.initialValue
        val targetValue = animation.targetValue
        val entry = entries[animation]
        if (entry != null && entry.initialValue === initialValue && entry.targetValue === targetValue) {
            return entry.changes
        }
        val changes = animation.changesSegmentValue()
        if (entry != null) {
            entry.initialValue = initialValue
            entry.targetValue = targetValue
            entry.changes = changes
        } else {
            if (entries.size >= MAX_ENTRIES) entries.clear()
            entries[animation] = Entry(initialValue, targetValue, changes)
        }
        return changes
    }

    /** Forgets every remembered animation, for example when a new segment starts. */
    fun clear() {
        entries.clear()
    }

    private companion object {
        const val MAX_ENTRIES = 4096
    }
}

@Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
private fun <T, V : AnimationVector> TargetBasedAnimation<T, V>.changesSegmentValue(): Boolean {
    val from = typeConverter.convertToVector(initialValue)
    val to = typeConverter.convertToVector(targetValue)
    for (i in 0 until from.size) {
        if (abs(from[i] - to[i]) > 1e-3f) return true
    }
    return false
}
