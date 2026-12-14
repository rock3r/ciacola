package dev.bnorm.storyboard.easel

import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.rememberTransition
import androidx.compose.runtime.*
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Frame
import dev.bnorm.storyboard.Scene
import dev.bnorm.storyboard.Storyboard
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Frames a freshly targeted segment rests at play time 0 before it is seeked forward, so content
 * nested a few composition levels deep is composed (and its animations created) at play time 0.
 * Settling continues past the minimum until the transition's total duration stops changing (new
 * children register their animations), up to [SEGMENT_MAX_SETTLE_FRAMES].
 */
private const val SEGMENT_SETTLE_FRAMES = 3
private const val SEGMENT_MAX_SETTLE_FRAMES = 12

/**
 * Upper bound on frames a freeze waits for the previously unfrozen frame to be drawn (see
 * `Animatic.freezePresentedFrame`). One or two frames suffice when the stage is visible; the bound
 * keeps navigation moving when nothing draws (e.g. a hidden window).
 */
private const val PRESENT_BEFORE_FREEZE_MAX_FRAMES = 4

/** Frames [Animatic.measurePlaybackDurationsNanos] rests on each beat, like a presenter would. */
private const val MEASURE_REST_FRAMES = 12

/** Counts settle frames; settled after the minimum once the total duration held for a frame. */
private class SettleTracker {
    private var frames = 0
    private var lastTotal = -1L
    private var unchanged = 0

    fun isSettled(totalDurationNanos: Long): Boolean {
        frames++
        if (totalDurationNanos == lastTotal) unchanged++ else unchanged = 0
        lastTotal = totalDurationNanos
        return frames >= SEGMENT_MAX_SETTLE_FRAMES || (frames >= SEGMENT_SETTLE_FRAMES && unchanged >= 1)
    }
}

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

    val transitionState = remember(builtStoryboard) {
        val prev = holder.current
        // If an advance() was in flight when the storyboard rebuilt (e.g. a theme switch mid-slide),
        // land on its destination beat rather than snapping back to the starting beat.
        val desiredIndex = if (prev != null && !prev.isRestingMidSegment) {
            prev.targetIndex
        } else {
            prev?.currentIndex ?: initialIndex
        }
        val clampedIndex = clampStoryboardIndex(builtStoryboard.indices, desiredIndex)
        val initialState = states.find { it.index == clampedIndex } ?: states.first()
        SeekableTransitionState(initialState)
    }

    val transition = rememberTransition(transitionState, label = "Animatic")
    // Ensure SeekableTransitionState's composition continuation always observes targetState changes
    // on CMP 1.13+ even when a caller has not yet mounted Easel(animatic).
    transition.targetState
    val animatic = remember(builtStoryboard, states, transitionState, transition) {
        val prev = holder.current
        Animatic(builtStoryboard, states, transitionState, transition).also { next ->
            if (prev != null && prev.isRestingMidSegment) {
                next.retainScrubPositionFrom(prev)
            }
            holder.current = next
        }
    }
    // A plain property, not a key: changing the policy must not rebuild the animatic.
    animatic.backwardNavigation = backwardNavigation
    LaunchedEffect(animatic) {
        animatic.restoreRetainedScrubIfNeeded()
    }
    return animatic
}

internal fun clampStoryboardIndex(
    indices: List<Storyboard.Index>,
    target: Storyboard.Index,
): Storyboard.Index {
    if (indices.isEmpty()) return target
    val exact = indices.binarySearch(target)
    if (exact >= 0) return indices[exact]

    val sameScene = indices.filter { it.sceneIndex == target.sceneIndex }
    if (sameScene.isNotEmpty()) {
        return sameScene.lastOrNull { it.frameIndex <= target.frameIndex } ?: sameScene.first()
    }

    val earlierScene = indices.lastOrNull { it.sceneIndex < target.sceneIndex }
    return earlierScene ?: indices.first()
}

@Stable
class Animatic internal constructor(
    val storyboard: Storyboard,
    private val states: List<LinkedState<*>>,
    private val transitionState: SeekableTransitionState<LinkedState<*>>,
    val transition: Transition<out State<*>>,
) {
    @Immutable
    interface State<T> {
        val scene: Scene<T>
        val frame: Frame<T>
        val index: Storyboard.Index
    }

    internal class LinkedState<T>(
        override val scene: Scene<T>,
        override val frame: Frame<T>,
        override val index: Storyboard.Index,
        val stateIndex: Int,
    ) : State<T>, Comparable<LinkedState<*>> {
        var prev: LinkedState<*>? = null
        var next: LinkedState<*>? = null

        override fun compareTo(other: LinkedState<*>): Int {
            return compareValues(stateIndex, other.stateIndex)
        }
    }

    @Immutable
    data class StateDescriptor(
        val stateIndex: Int,
        val sceneIndex: Int,
        val frameIndex: Int,
        val isBoundaryStart: Boolean,
        val isBoundaryEnd: Boolean,
    )

    val stateDescriptors: List<StateDescriptor> = states.map { s ->
        StateDescriptor(
            stateIndex = s.stateIndex,
            sceneIndex = s.index.sceneIndex,
            frameIndex = s.index.frameIndex,
            isBoundaryStart = s.frame is Frame.Start,
            isBoundaryEnd = s.frame is Frame.End,
        )
    }

    val activeFromStateIndex: Int
        get() = if (retainedScrubSegment >= 0) retainedScrubSegment else transitionState.currentState.stateIndex
    val activeToStateIndex: Int
        get() = if (retainedScrubSegment >= 0) {
            (retainedScrubSegment + 1).coerceAtMost(states.lastIndex)
        } else {
            transitionState.targetState.stateIndex
        }

    /**
     * Progress through the active segment as a fraction of its [effective duration][effectiveDurationNanos]
     * (the span in which something on stage actually changes), which is what the timeline shows.
     */
    val activeFraction: Float
        get() {
            if (retainedScrubSegment >= 0) return retainedScrubFraction
            val total = transition.totalDurationNanos
            val effective = effectiveDurationNanos()
            if (total <= 0L || effective <= 0L) return 0f
            return (transitionState.fraction * total.toDouble() / effective).toFloat().coerceIn(0f, 1f)
        }

    /**
     * How long the active segment visibly animates: the longest running animation whose start and
     * end values differ. A `Transition` otherwise also counts the full `tween` duration of every
     * animation that does not change in this segment, which would play as dead time after a click.
     */
    fun effectiveDurationNanos(): Long = transition.effectiveSegmentDurationNanos()

    /** Converts a fraction of the effective duration into a `SeekableTransitionState` fraction. */
    private fun transitionFractionFor(effectiveFraction: Float): Float {
        val total = transition.totalDurationNanos
        val effective = effectiveDurationNanos()
        if (total <= 0L || effective <= 0L) return 0f
        return (effectiveFraction.toDouble() * effective / total).toFloat().coerceIn(0f, 1f)
    }

    /**
     * Incremented on every random-access scrub step. [Easel] keys its scene subtree on this value,
     * so each scrubbed frame is composed from scratch at `(segment, fraction)`: child transitions,
     * content queues, shared-bounds anchors, and cached plans can never leak from the scrub path that
     * led there. Regular navigation ([advance], [jumpTo]) never bumps it.
     */
    var scrubEpoch: Int by mutableIntStateOf(0)
        private set

    /**
     * Incremented whenever [advance] or [jumpTo] is invoked (never by [seekToSegment]).
     */
    var navigationEpoch: Int by mutableIntStateOf(0)
        private set

    /**
     * `true` while a rebuilt scene subtree settles on its segment's `from` state. [Easel] keeps
     * presenting the previous frame during this window so the settle frames are never visible.
     */
    var scrubSettling: Boolean
        get() = settlingState
        private set(value) {
            // Unfreezing means the frame the animatic now rests on has not reached the screen yet.
            if (settlingState && !value) liveFramePresented = false
            // The stage keeps the frame it showed when it froze, so it keeps that frame's position too.
            if (!settlingState && value) frozenPosition = livePresentedPosition()
            if (settlingState && !value) frozenPosition = null
            settlingState = value
        }
    private var settlingState by mutableStateOf(false)

    /** The [presentedPosition] of the frame [Easel] keeps showing while [scrubSettling]. */
    private var frozenPosition by mutableStateOf<PresentedPosition?>(null)

    /**
     * Whether [Easel] has recorded a live (non-settling) frame since the presented frame was last
     * unfrozen. A freeze snapshots the last recorded frame, so freezing again before a live frame
     * was recorded would snapshot a stale one (e.g. back-to-back scrub steps while dragging).
     */
    private var liveFramePresented = true

    /** Whether [Easel] recorded a live frame since the presented frame was last unfrozen. */
    internal val livePresentedSinceUnfreeze: Boolean get() = liveFramePresented

    /** Called by [Easel] whenever it records a live frame into its presented-frame layer. */
    internal fun onLiveFramePresented() {
        liveFramePresented = true
    }

    private val seekMutex = Mutex()

    /**
     * Frame clock of the composition that renders this animatic ([Easel] registers it). All
     * navigation runs on it so "wait a frame" means "the stage composed a frame".
     */
    internal var renderFrameClock: MonotonicFrameClock? = null

    /**
     * Snapshots the currently presented frame ([Easel] registers it); see [freezePresentedFrame].
     * Returns `true` if a fresh snapshot of the presented frame was taken, `false` if the stage
     * kept an older snapshot (or none) because the presented frame could not be snapshotted safely.
     */
    internal var freezeCapture: (suspend () -> Boolean)? = null

    /**
     * Starts presenting a snapshot of the current frame instead of live content ([scrubSettling]).
     * No-op if already frozen, so nested freezes keep the outermost snapshot.
     *
     * If the previous freeze ended but its result has not been drawn yet, waits (up to
     * [PRESENT_BEFORE_FREEZE_MAX_FRAMES]) for [Easel] to present it first, so every completed step
     * is on screen for at least one frame and the snapshot is never a stale earlier frame.
     */
    private suspend fun freezePresentedFrame() {
        if (scrubSettling) return
        val capture = freezeCapture ?: run {
            scrubSettling = true
            return
        }
        var waited = 0
        while (!liveFramePresented && waited++ < PRESENT_BEFORE_FREEZE_MAX_FRAMES) {
            withFrameNanos { }
        }
        if (scrubSettling) return // a nested navigation froze meanwhile
        capture()
        scrubSettling = true
    }

    /** The navigation currently animating, if any; a newer navigation supersedes (cancels) it. */
    private var inFlight: Job? = null

    /** Counts calls to [exclusive], so a call can tell whether a newer one is already waiting. */
    private var exclusiveRequests = 0

    /**
     * Runs [block] exclusively: an in-flight navigation is cancelled first (so rapid arrow presses
     * skip ahead instead of queueing), then callers are serialized. Returns `null` if [block] was
     * itself superseded by a newer call.
     *
     * [block] receives `superseded`, which is `true` once a newer call is waiting for its turn.
     * That newer call cancelled whatever was in flight before this block existed, so it could not
     * cancel this block: a block that must not be lost (an [advance] press) checks it to do only
     * its essential part and leave the rest to the newer call.
     *
     * With [undispatched], [block] starts in the caller's frame and runs until its first
     * suspension, so whatever it does before suspending cannot be cancelled by a newer call.
     */
    private suspend fun <T> exclusive(
        undispatched: Boolean = false,
        block: suspend (superseded: () -> Boolean) -> T,
    ): T? {
        val request = ++exclusiveRequests
        inFlight?.cancel()
        return seekMutex.withLock {
            coroutineScope {
                // Count frames on the clock of the window that renders this animatic: callers may
                // live in another composition (e.g. an application-level controller) whose frame
                // clock ticks independently, so settle frames would elapse before anything composed.
                val work = async(
                    context = renderFrameClock ?: EmptyCoroutineContext,
                    start = if (undispatched) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT,
                ) { block { request != exclusiveRequests } }
                inFlight = work
                try {
                    work.await()
                } catch (e: CancellationException) {
                    if (work.isCancelled && currentCoroutineContext().isActive) null else throw e
                } finally {
                    if (inFlight === work) inFlight = null
                }
            }
        }
    }

    private var sceneCleanlySettled = true
    private var restedAtBoundaryBySeek = false

    /**
     * `true` after [jumpTo] snaps [transitionState] without waiting for composition frames, so the
     * next segment start (`seekTo(0f, to)`) gives the jumped-to state two resting frames first.
     */
    private var needsRestFrame = false

    /**
     * Seeks to [fraction] of the segment starting at [fromStateIndex]. A newer call supersedes an
     * older one that has not finished yet, so the last request always wins.
     *
     * @param rebuildScene when `true` (default) the scene subtree is recomposed from scratch for this
     * frame (see [scrubEpoch]). Passing `false` performs a plain in-place seek.
     */
    suspend fun seekToSegment(fromStateIndex: Int, fraction: Float, rebuildScene: Boolean = true) {
        exclusive { seekToSegmentLocked(fromStateIndex, fraction, rebuildScene) }
    }

    private suspend fun seekToSegmentLocked(fromStateIndex: Int, fraction: Float, rebuildScene: Boolean) {
        if (states.isEmpty()) return
        restingMidSegment = false
        var segment = fromStateIndex.coerceIn(0, states.lastIndex)
        var clampedFraction = fraction.coerceIn(0f, 1f)
        // Normalize the end of a segment to the start of the next one.
        if (clampedFraction >= 1f && segment < states.lastIndex) {
            segment += 1
            clampedFraction = 0f
        }
        if (segment == states.lastIndex) clampedFraction = 0f
        if (retainedScrubSegment >= 0 && (retainedScrubSegment != segment || abs(retainedScrubFraction - clampedFraction) > 1e-4f)) {
            retainedScrubSegment = -1
        }

        val fromState = states[segment]
        val alreadySettledAtFrom = !needsRestFrame &&
            transitionState.currentState == fromState &&
            transitionState.targetState == fromState
        if (clampedFraction <= 0f && alreadySettledAtFrom && sceneCleanlySettled) {
            currentState = resolveBackwardValueState(segment)
            targetState = if (fromState.frame is Frame.Value) fromState else resolveForwardValueState((segment + 1).coerceAtMost(states.lastIndex))
            restedAtBoundaryBySeek = fromState.frame !is Frame.Value
            retainedScrubSegment = -1
            return
        }

        if (!rebuildScene || (sceneCleanlySettled && alreadySettledAtFrom)) {
            if (!rebuildScene) {
                sceneCleanlySettled = false
            }
            seekInPlace(segment, clampedFraction)
            retainedScrubSegment = -1
            restingMidSegment = clampedFraction > 0f
            return
        }

        freezePresentedFrame()
        try {
            // 1. Fresh subtree, settled on `from` (presented frame stays frozen meanwhile).
            // Mark unsettled until all settle frames complete without cancellation.
            sceneCleanlySettled = false
            scrubEpoch++
            if (transitionState.currentState != fromState || transitionState.targetState != fromState) {
                transitionState.snapTo(fromState)
            }
            needsRestFrame = false
            withFrameNanos { } // recompose the fresh subtree at `from`
            withFrameNanos { } // let its SideEffects observe the settled state
            // 2. Seek the freshly composed subtree straight to the requested position.
            seekInPlace(segment, clampedFraction)
            retainedScrubSegment = -1
            withFrameNanos { } // make sure the seeked frame is composed before unfreezing
            restingMidSegment = clampedFraction > 0f
            sceneCleanlySettled = true
        } finally {
            scrubSettling = false
        }
    }

    /**
     * `true` while a scrub left the stage paused inside a segment (not animating). An advance in the
     * segment's direction then finishes that segment instead of treating it as an in-flight advance
     * (which snaps to the target and continues to the next beat).
     */
    private var restingMidSegment = false

    internal val isRestingMidSegment: Boolean
        get() = restingMidSegment && activeFromStateIndex != activeToStateIndex && activeFraction > 0f

    private var retainedScrubSegment by mutableIntStateOf(-1)
    private var retainedScrubFraction by mutableFloatStateOf(0f)

    internal fun retainScrubPositionFrom(previous: Animatic) {
        val prevFrom = previous.stateDescriptors.getOrNull(previous.activeFromStateIndex) ?: return
        val prevFrac = previous.activeFraction.coerceIn(0f, 1f)
        if (prevFrac <= 0f) return
        val matched = stateDescriptors.firstOrNull {
            it.sceneIndex == prevFrom.sceneIndex &&
                it.frameIndex == prevFrom.frameIndex &&
                it.isBoundaryStart == prevFrom.isBoundaryStart &&
                it.isBoundaryEnd == prevFrom.isBoundaryEnd
        } ?: return
        if (matched.stateIndex >= states.lastIndex) return
        retainedScrubSegment = matched.stateIndex
        retainedScrubFraction = prevFrac
        restingMidSegment = true
        currentState = resolveBackwardValueState(matched.stateIndex)
        targetState = resolveForwardValueState(matched.stateIndex + 1)
    }

    internal suspend fun restoreRetainedScrubIfNeeded() {
        val segment = retainedScrubSegment
        val fraction = retainedScrubFraction
        if (segment < 0) return
        seekToSegment(segment, fraction, rebuildScene = true)
    }

    /**
     * Plays the whole storyboard forward from its first state, exactly like arrow-key presenting,
     * and returns how long each segment (state `i` to `i + 1`) animated, in nanoseconds. Intended for
     * offscreen timeline indexing driven by a virtual frame clock.
     */
    suspend fun measurePlaybackDurationsNanos(): LongArray = exclusive {
        val result = LongArray((states.size - 1).coerceAtLeast(0))
        if (result.isEmpty()) return@exclusive result
        transitionState.snapTo(states.first())
        needsRestFrame = false
        currentState = states.first()
        targetState = states.first()
        withFrameNanos { }
        withFrameNanos { }
        for (i in result.indices) {
            result[i] = runSegmentBySeeking(states[i + 1], measureOnly = true)
            // A presenter always rests on a beat before the next click; let the resting state settle
            // the same way (state-dependent recompositions can change the next segment's length).
            if (states[i + 1].frame is Frame.Value) repeat(MEASURE_REST_FRAMES) { withFrameNanos { } }
        }
        result
    } ?: LongArray(0)

    /**
     * Animates the transition from where it is now to the adjacent state [to] by seeking it frame by
     * frame (rather than `animateTo`), so presenting renders exactly the frames a scrub renders.
     * Handles a fresh start, resuming an interrupted segment towards [to], and reversing an
     * interrupted segment back to [to]. Returns the segment's total duration in nanoseconds.
     *
     * Pass [chained] when the caller runs the next segment right after this one returns. The stage
     * then stays frozen on this segment's last frame across the snap to [to] (see
     * [frozenForChainedSegment]).
     */
    private suspend fun runSegmentBySeeking(
        to: LinkedState<*>,
        measureOnly: Boolean = false,
        chained: Boolean = false,
    ): Long {
        // A previous chained segment left the stage frozen for this one: this segment owns that
        // freeze now and ends it like one it started itself.
        val inheritedFreeze = frozenForChainedSegment
        frozenForChainedSegment = false
        restingMidSegment = false
        restedAtBoundaryBySeek = false
        retainedScrubSegment = -1
        sceneCleanlySettled = false
        val ts = transitionState
        if (ts.currentState == to && ts.targetState == to) {
            if (inheritedFreeze) scrubSettling = false
            return 0L
        }
        val reverse = ts.currentState == to
        val resume = !reverse && ts.targetState == to
        var settling = false
        val wasSettling = scrubSettling && !inheritedFreeze
        val startFraction = if (reverse || resume) {
            activeFraction
        } else {
            if (ts.currentState != ts.targetState) {
                // Complete the interrupted segment cleanly for a couple of frames first so canonical
                // shared-bounds keys (e.g. MagicText tokens inserted in the intermediate beat) lay out
                // and record their source bounds before the next segment mounts its target.
                ts.snapTo(ts.targetState)
                needsRestFrame = false
                liveFramePresented = false
                withFrameNanos { }
                withFrameNanos { }
            } else if (needsRestFrame) {
                needsRestFrame = false
                liveFramePresented = false
                withFrameNanos { }
                withFrameNanos { }
            }
            // Compose the new segment at play time 0 and give nested content a few frames to
            // compose before seeking forward (late children are delayed by the play time at which
            // they are first composed; see seekInPlace). Those frames are not presentable (shared
            // bounds have not started yet): keep showing the resting frame until the segment moves.
            if (!measureOnly) {
                freezePresentedFrame()
            }
            try {
                ts.seekTo(0f, to)
            } catch (e: Throwable) {
                scrubSettling = wasSettling
                throw e
            }
            settling = true
            0f
        }
        val segmentTarget = ts.targetState
        val settle = SettleTracker()
        var played = -1.0
        var lastFrame = -1L
        var effective = 0L
        try {
            while (true) {
                val now = withFrameNanos { it }
                val total = transition.totalDurationNanos
                effective = effectiveDurationNanos()
                if (settling) {
                    // The stage stays frozen on the resting frame while the segment settles, so
                    // play time is held at the start: the first live frame then begins at fraction
                    // 0 instead of lurching ahead by the frozen settle time.
                    lastFrame = -1L
                    if (!settle.isSettled(total)) continue
                    settling = false
                }
                if (lastFrame < 0L) {
                    played = startFraction.toDouble() * effective
                } else {
                    played += if (reverse) -(now - lastFrame).toDouble() else (now - lastFrame).toDouble()
                }
                lastFrame = now
                // Measuring only needs the settled segment's duration, not real-time playback.
                if (measureOnly) break
                if (effective <= 0L || total <= 0L) break
                if (!reverse && played >= effective) break
                if (reverse && played <= 0.0) break
                ts.seekTo((played / total).toFloat().coerceIn(0f, 1f), segmentTarget)
                scrubSettling = wasSettling
            }
            if (ts.currentState == to && ts.targetState != to) {
                if (measureOnly) snapToResting(to) else withPresentedFrameFrozen { snapToResting(to) }
            } else if (chained && !measureOnly && !wasSettling) {
                // The next segment freezes the stage as soon as it starts. Freeze before the snap,
                // so the snapshot is this segment's last presented frame and not the first frame
                // composed after the snap, which is not presentable yet. (A caller that already
                // froze the stage keeps its own freeze.)
                freezePresentedFrame()
                ts.snapTo(to)
                needsRestFrame = false
                frozenForChainedSegment = true
            } else {
                ts.snapTo(to)
                needsRestFrame = false
            }
        } finally {
            if (!frozenForChainedSegment) scrubSettling = wasSettling
        }
        return effective
    }

    /**
     * `true` while a chained segment hands its freeze to the next segment (see the `chained`
     * parameter of [runSegmentBySeeking]). The next segment clears it when it starts.
     */
    private var frozenForChainedSegment = false

    /**
     * Snaps [transitionState] to [state] without leaving child [Transition] animations stale.
     *
     * Compose's `SeekableTransitionState.snapTo(thirdState)` sets `resetSnapValue = -3f` before
     * composition, which child transitions overwrite to `-2f` during `updateTarget()`, and
     * `snapTo(targetState)` / `snapTo(currentState)` mid-seek can run before child transitions
     * have composed or evaluated at the destination endpoint. Stepping through `seekTo(0f, ...)`
     * on a `SnapCurrent` or `seekTo(1f, state)` + composition frame on a forward/third-state snap
     * ensures every child and grandchild animation evaluates at [state] before `snapTo(state)`.
     */
    private suspend fun snapTransitionCleanly(state: LinkedState<*>) {
        val ts = transitionState
        if (renderFrameClock != null && (ts.currentState != state || ts.targetState != state)) {
            if (state == ts.currentState) {
                ts.seekTo(0f, ts.targetState)
                withFrameNanos { }
            } else {
                if (state != ts.targetState && ts.currentState != ts.targetState) {
                    ts.seekTo(0f, ts.targetState)
                    withFrameNanos { }
                    ts.snapTo(ts.currentState)
                    withFrameNanos { }
                }
                ts.seekTo(1f, state)
                withFrameNanos { }
                ts.seekTo(1f, state)
            }
        }
        ts.snapTo(state)
    }

    /**
     * Snaps [transitionState] to [state] and holds two frames at rest so every child transition
     * recomposes cleanly at rest and shared-bounds anchors record their resting geometry before
     * any subsequent `seekTo(0f, next)`.
     */
    private suspend fun snapToResting(state: LinkedState<*>) {
        val ts = transitionState
        if (ts.currentState == state && ts.targetState == state && !needsRestFrame) return
        snapTransitionCleanly(state)
        needsRestFrame = false
        withFrameNanos { }
        withFrameNanos { }
    }

    private suspend fun seekInPlace(segment: Int, fraction: Float) {
        val fromState = states[segment]
        if (segment == states.lastIndex) {
            if (transitionState.currentState != fromState || transitionState.targetState != fromState || needsRestFrame) {
                sceneCleanlySettled = false
                withPresentedFrameFrozen { snapToResting(fromState) }
            }
            val settled = resolveBackwardValueState(segment)
            currentState = settled
            targetState = settled
            restedAtBoundaryBySeek = false
            return
        }

        val toState = states[segment + 1]
        if (fraction <= 0f) {
            // Resting at the start of a segment is the settled `from` state (what the audience sees
            // before the click). Targeting the next state at play time 0 is not equivalent: shared
            // bounds have not started yet, so moved elements would already sit at their targets.
            if (transitionState.currentState != fromState || transitionState.targetState != fromState || needsRestFrame) {
                sceneCleanlySettled = false
                withPresentedFrameFrozen { snapToResting(fromState) }
            }
            currentState = resolveBackwardValueState(segment)
            targetState = if (fromState.frame is Frame.Value) fromState else resolveForwardValueState(segment + 1)
            restedAtBoundaryBySeek = fromState.frame !is Frame.Value
            return
        }
        restedAtBoundaryBySeek = false
        if (transitionState.currentState != fromState || transitionState.targetState != toState) {
            // Compose the new segment from a settled `fromState` at play time 0 first, exactly like
            // animateTo does. Settling `fromState` records canonical shared-bounds anchors before
            // `toState` mounts, and settling at play time 0 prevents late-composed children from being
            // delayed by a non-zero play time (see Transition.TransitionAnimationState.updateAnimation).
            // Those settle frames are not presentable, so the last presented frame stays up.
            val wasCleanlySettled = sceneCleanlySettled &&
                !needsRestFrame &&
                transitionState.currentState == fromState &&
                transitionState.targetState == fromState
            sceneCleanlySettled = false
            withPresentedFrameFrozen {
                if (transitionState.currentState != fromState || transitionState.targetState != fromState || needsRestFrame) {
                    snapToResting(fromState)
                }
                currentState = resolveBackwardValueState(segment)
                targetState = resolveForwardValueState(segment + 1)
                if (transitionState.targetState != toState) {
                    transitionState.seekTo(0f, toState)
                    val settle = SettleTracker()
                    while (true) {
                        withFrameNanos { }
                        if (settle.isSettled(transition.totalDurationNanos)) break
                    }
                }
                transitionState.seekTo(transitionFractionFor(fraction), toState)
                if (renderFrameClock != null) withFrameNanos { }
                sceneCleanlySettled = wasCleanlySettled
            }
            return
        }
        currentState = resolveBackwardValueState(segment)
        targetState = resolveForwardValueState(segment + 1)
        transitionState.seekTo(transitionFractionFor(fraction), toState)
    }

    /** Keeps [Easel] presenting the last frame while [block] runs (see [scrubSettling]). */
    private suspend fun <T> withPresentedFrameFrozen(block: suspend () -> T): T {
        val wasSettling = scrubSettling
        freezePresentedFrame()
        try {
            return block()
        } finally {
            scrubSettling = wasSettling
        }
    }

    /**
     * Plays the segment starting at [fromStateIndex] from [startFraction] to its end in real time,
     * exactly like an arrow-key advance animates it. If the animatic already rests on (or is paused
     * inside) that segment, playback continues from there without rebuilding the scene.
     */
    suspend fun playSegmentToEnd(fromStateIndex: Int, startFraction: Float = 0f) {
        if (states.size < 2) return
        val clampedFrom = fromStateIndex.coerceIn(0, states.lastIndex - 1)
        val fraction = startFraction.coerceIn(0f, 0.999f)
        exclusive {
            val fromState = states[clampedFrom]
            val toState = states[clampedFrom + 1]
            val restingOnFrom = transitionState.currentState == fromState &&
                transitionState.targetState == fromState && fraction == 0f
            val pausedInside = transitionState.currentState == fromState &&
                transitionState.targetState == toState && abs(activeFraction - fraction) < 0.002f
            if (!restingOnFrom && !pausedInside) {
                seekToSegmentLocked(clampedFrom, fraction, rebuildScene = true)
            }
            currentState = resolveBackwardValueState(clampedFrom)
            targetState = resolveForwardValueState(clampedFrom + 1)
            runSegmentBySeeking(toState)
            if (toState.frame is Frame.Value) {
                currentState = toState
                targetState = toState
            }
        }
    }

    private fun resolveBackwardValueState(idx: Int): LinkedState<*> {
        var cursor = idx.coerceIn(0, states.lastIndex)
        while (cursor > 0 && states[cursor].frame !is Frame.Value) cursor--
        return states[cursor]
    }

    private fun resolveForwardValueState(idx: Int): LinkedState<*> {
        var cursor = idx.coerceIn(0, states.lastIndex)
        while (cursor < states.lastIndex && states[cursor].frame !is Frame.Value) cursor++
        return states[cursor]
    }

    // TODO what should the initial values be?
    private var currentState by mutableStateOf(transitionState.currentState)
    private var targetState by mutableStateOf(transitionState.targetState)

    val currentIndex: Storyboard.Index get() = currentState.index
    val targetIndex: Storyboard.Index get() = targetState.index

    /**
     * The position of the frame visibly presented on stage. While [scrubSettling], [Easel] keeps
     * showing the frame from before the settle, so this keeps that frame's position: the settle
     * frames move the transition to the new segment before [currentIndex] and [targetIndex] follow,
     * and reading them then would report the previous build step for a few frames.
     */
    val presentedPosition: PresentedPosition
        get() = frozenPosition ?: livePresentedPosition()

    private fun livePresentedPosition(): PresentedPosition {
        val fraction = activeFraction
        return PresentedPosition(
            fromStateIndex = activeFromStateIndex,
            fraction = fraction,
            index = if (fraction <= 0f) currentIndex else targetIndex,
        )
    }

    /**
     * Storyboard index visibly presented on stage: [currentIndex] when resting at the start of a
     * segment (`activeFraction <= 0f`), otherwise [targetIndex]. See [presentedPosition].
     */
    val presentedIndex: Storyboard.Index
        get() = presentedPosition.index

    /** Effective duration of the active transition segment in nanoseconds (0 when resting). */
    val activeSegmentDurationNanos: Long
        get() = effectiveDurationNanos()

    /**
     * Advances to the next resting state in [direction], animating every intermediate segment.
     * Pressing again while animating snaps the running advance to its target and continues (or
     * reverses it), exactly like the original navigation model. Segments are animated by seeking
     * (see [runSegmentBySeeking]), so presenting and timeline scrubbing render identical frames.
     * Backward steps follow [backwardNavigation]: by default they rest on the previous beat at
     * once instead of animating ([stepBackwardInstantly]).
     *
     * Every press counts, however fast presses come: a press records its step before it first
     * suspends, and a press that is still waiting for its turn when a newer one arrives only
     * records its step and leaves the animation to the newer press. Callers may launch each press
     * in its own coroutine, but must not cancel an earlier press's coroutine to supersede it
     * (this function already does that): a press cancelled before its turn is lost.
     */
    suspend fun advance(direction: AdvanceDirection): Boolean {
        navigationEpoch += 1
        return exclusive(undispatched = true) { superseded ->
            if (direction == AdvanceDirection.Backward && backwardNavigation == BackwardNavigation.Instant) {
                stepBackwardInstantly(registerOnly = superseded())
            } else {
                advanceLocked(direction, registerOnly = superseded())
            }
        } ?: true
    }

    /**
     * How [advance] steps backward. Every navigation caller (keyboard, clicker, overlay and
     * assistant buttons, the presenter, Studio's beat buttons) goes through [advance], so this one
     * policy decides for all of them. [rememberAnimatic] sets it.
     */
    var backwardNavigation: BackwardNavigation = BackwardNavigation.Instant

    /**
     * One backward step under [BackwardNavigation.Instant]: rests directly on the previous beat
     * with no reverse animation.
     *
     * The destination is one beat before the beat [advance] has recorded as reached: the previous
     * beat when resting, or the beat a forward segment (or a scrub paused inside a segment)
     * started from. Like [advanceLocked], the step is recorded in [currentState] and
     * [targetState] before the first suspension, so bursts of presses each count.
     *
     * The snap itself cannot be cancelled: a newer press waits for it, so [transitionState]
     * always rests on [currentState] when the next press starts.
     */
    private suspend fun stepBackwardInstantly(registerOnly: Boolean): Boolean {
        val heading = toDirection(currentState.index, targetState.index)
        val destination = when (heading) {
            // A forward segment is playing (or a scrub paused inside one): undo it.
            AdvanceDirection.Forward -> currentState
            // Resting, or heading backward already: one beat before where it is going.
            else -> nextValueState(targetState, AdvanceDirection.Backward)
                // Already on the first beat: nothing to do unless the transition still has to land.
                ?: if (transitionState.currentState == targetState && transitionState.targetState == targetState) {
                    return false
                } else {
                    targetState
                }
        }
        val changed = transitionState.currentState != destination || transitionState.targetState != destination
        currentState = destination
        targetState = destination
        restingMidSegment = false
        restedAtBoundaryBySeek = false
        retainedScrubSegment = -1
        sceneCleanlySettled = true
        // A cancelled chained segment may have left the stage frozen for its successor; this step
        // takes that freeze over and ends it.
        val inheritedFreeze = frozenForChainedSegment
        frozenForChainedSegment = false
        val wasSettling = scrubSettling && !inheritedFreeze
        withContext(NonCancellable) {
            if (registerOnly) {
                // The newer press steps on from here; keep the transition on the recorded beat.
                if (inheritedFreeze) scrubSettling = false
                transitionState.snapTo(destination)
                needsRestFrame = true
                liveFramePresented = false
                return@withContext
            }
            try {
                if (!changed) return@withContext
                if (renderFrameClock != null) {
                    // Keep the last presented frame up while the snap composes, so neither a
                    // mid-segment frame nor a half-snapped one reaches the screen.
                    freezePresentedFrame()
                    snapTransitionCleanly(destination)
                } else {
                    transitionState.snapTo(destination)
                }
                needsRestFrame = true
            } finally {
                scrubSettling = wasSettling
            }
        }
        return true
    }

    /**
     * Steps one resting beat in [direction]. The step is recorded in [currentState] and
     * [targetState] before the first suspension, so a newer press that cancels this one continues
     * from it. With [registerOnly] (a newer press is already waiting), only records the step, plus
     * the snap that keeps [transitionState] between [currentState] and [targetState].
     */
    private suspend fun advanceLocked(direction: AdvanceDirection, registerOnly: Boolean = false): Boolean {
        val restingAtBoundary = restedAtBoundaryBySeek &&
            !restingMidSegment &&
            transitionState.currentState == transitionState.targetState &&
            transitionState.currentState.frame !is Frame.Value
        restedAtBoundaryBySeek = false
        val currentDirection = if (restingAtBoundary) {
            null
        } else if (!restingMidSegment && currentState != targetState) {
            toDirection(currentState.index, targetState.index)
        } else {
            toDirection(transitionState.currentState.index, transitionState.targetState.index)
        }
        if (currentDirection == direction && restingMidSegment) {
            if (registerOnly) {
                // The newer press snaps this segment to its target and steps on from there.
                restingMidSegment = false
                return true
            }
            // Paused inside a segment by a scrub: finish the segment the stage shows (and any
            // boundary segments up to the next resting beat) instead of skipping its beat.
            var iterState = transitionState.targetState
            runSegmentBySeeking(iterState, chained = iterState != targetState)
            while (iterState != targetState) {
                iterState = iterState.advance(direction) ?: error("internal error")
                runSegmentBySeeking(iterState, chained = iterState != targetState)
            }
            currentState = targetState
            return true
        }
        if (currentDirection == null || currentDirection == direction) {
            if (currentDirection == direction) {
                // Record the step first: the beat the running advance was heading for is reached,
                // and this press heads for the one after it.
                val reached = targetState
                val next = nextValueState(reached, direction)
                currentState = reached
                if (next != null) targetState = next
                // Snap to the reached beat even if a newer press cancels this one meanwhile, so
                // the transition never lags behind [currentState].
                withContext(NonCancellable) { transitionState.snapTo(reached) }
                needsRestFrame = false
                liveFramePresented = false
                if (next == null) {
                    withFrameNanos { }
                    withFrameNanos { }
                    return false
                }
                if (registerOnly) return true
                // Let the reached beat compose and lay out its settled anchors (e.g. canonical
                // shared-bounds keys) before seeking the next segment.
                withFrameNanos { }
                withFrameNanos { }
            } else {
                // Find the next target frame index.
                val targetFrame = findTargetFrame(direction) ?: return false
                targetState = targetFrame
                if (registerOnly) return true
            }
        } else {
            // Reverse directions.
            val tmp = currentState
            currentState = targetState
            targetState = tmp
            // The newer press continues (or reverses again) from the interrupted segment.
            if (registerOnly) return true

            val segmentRevertTarget = if (
                toDirection(transitionState.currentState.index, transitionState.targetState.index) == direction
            ) {
                transitionState.targetState
            } else {
                transitionState.currentState
            }
            runSegmentBySeeking(segmentRevertTarget)
        }

        // Animate to the target frame.
        var iterState = transitionState.currentState
        while (iterState != targetState) {
            iterState = iterState.advance(direction) ?: error("internal error")
            runSegmentBySeeking(iterState, chained = iterState != targetState)
        }

        currentState = targetState
        return true
    }

    suspend fun jumpTo(index: Storyboard.Index): Boolean {
        navigationEpoch += 1
        return exclusive {
            restingMidSegment = false
            restedAtBoundaryBySeek = false
        retainedScrubSegment = -1
        sceneCleanlySettled = true
        // TODO a little inefficient?
        var jumpIndex = states.binarySearchBy(index) { it.index }
        if (jumpIndex < 0) return@exclusive false

        // Back up from the search index until a state frame is found.
        // Since the first frame of a storyboard is always a state frame,
        // this loop will never run out of bounds.
        while (states[jumpIndex].frame !is Frame.Value) {
            jumpIndex--
        }

        val target = states[jumpIndex]
        val changed = transitionState.currentState != target || transitionState.targetState != target
        // Note: setting targetState before the suspending snapTransitionCleanly call is intentional;
        // if a newer navigation cancels jumpTo mid-snap via exclusive {}, advanceLocked sees
        // currentState != targetState and cleanly snaps to targetState (or reverses) before proceeding.
        targetState = target
        if (changed && renderFrameClock != null) {
            withPresentedFrameFrozen { snapTransitionCleanly(target) }
        } else {
            transitionState.snapTo(target)
        }
        currentState = target
        if (changed) needsRestFrame = true
        true
        } ?: true
    }

    /** The next resting ([Frame.Value]) state after [from] in [direction], or `null` at the end. */
    private fun nextValueState(from: LinkedState<*>, direction: AdvanceDirection): LinkedState<*>? {
        var iterState = from.advance(direction) ?: return null
        while (iterState.frame !is Frame.Value) {
            iterState = iterState.advance(direction) ?: return null
        }
        return iterState
    }

    private fun findTargetFrame(direction: AdvanceDirection): LinkedState<*>? {
        require(transitionState.currentState == transitionState.targetState) {
            "cannot find target state during transition: " +
                    "currentState=${transitionState.currentState} " +
                    "targetState=${transitionState.targetState}"
        }

        var iterState = transitionState.currentState.advance(direction) ?: return null
        while (iterState.frame !is Frame.Value) {
            iterState = iterState.advance(direction) ?: error("internal error")
        }
        return iterState
    }

    private fun LinkedState<*>.advance(direction: AdvanceDirection): LinkedState<*>? = when (direction) {
        AdvanceDirection.Forward -> next
        AdvanceDirection.Backward -> prev
    }

    private fun <T : Comparable<T>> toDirection(current: T, target: T): AdvanceDirection? {
        val compare = current.compareTo(target)
        return when {
            compare < 0 -> AdvanceDirection.Forward
            compare > 0 -> AdvanceDirection.Backward
            else -> null
        }
    }

    companion object {
        internal fun buildStates(storyboard: Storyboard): List<LinkedState<*>> = buildList {
            require(storyboard.scenes.isNotEmpty()) { "cannot build frames for empty list of scenes" }

            val first = storyboard.scenes.first()
            val last = storyboard.scenes.last()
            require(first.frames.isNotEmpty() && last.frames.isNotEmpty()) { "first and last scene must have states" }

            var stateIndex = 0
            fun <T> MutableList<LinkedState<*>>.addStates(scene: Scene<T>) {
                for ((frameIndex, value) in scene.frames.withIndex()) {
                    val index = LinkedState(
                        scene = scene,
                        frame = Frame.Value(value),
                        index = Storyboard.Index(scene.index, frameIndex),
                        stateIndex = stateIndex++,
                    )
                    add(index)
                }
            }

            for (scene in storyboard.scenes) {
                if (scene != first) {
                    // TODO don't create an invalid Storyboard.Index
                    add(
                        LinkedState(
                            scene = scene,
                            frame = Frame.Start,
                            index = Storyboard.Index(scene.index, -1),
                            stateIndex = stateIndex++,
                        )
                    )
                }
                addStates(scene)
                if (scene != last) {
                    // TODO don't create an invalid Storyboard.Index
                    add(
                        LinkedState(
                            scene = scene,
                            frame = Frame.End,
                            index = Storyboard.Index(scene.index, scene.frames.size),
                            stateIndex = stateIndex++,
                        )
                    )
                }
            }

            var prev: LinkedState<*>? = null
            for (state in this) {
                state.prev = prev
                prev?.next = state
                prev = state
            }
        }
    }

    // TODO internal stuff for slider
    //  - is there a way to simplify all of this?
    //  - is there a way we can make this public without exposing too much?

    internal val storyDistance: Float
        get() = states.lastIndex.toFloat()

    internal val storyProgress: Float
        get() {
            val current = transitionState.currentState.stateIndex
            val target = transitionState.targetState.stateIndex
            val fraction = when {
                current == target -> 0f
                target > current -> transitionState.fraction
                else -> -transitionState.fraction
            }

            return current.toFloat() + fraction
        }

    internal val advancementDistance: Float
        get() {
            if (currentState == targetState) return 1f
            val start = currentState.stateIndex
            val target = targetState.stateIndex
            return abs(target - start).toFloat()
        }

    internal val advancementProgress: Float
        get() {
            if (currentIndex == targetIndex) return 1f
            val start = currentState.stateIndex
            val current = transitionState.currentState.stateIndex
            val fraction = if (current == transitionState.targetState.stateIndex) 0f else transitionState.fraction
            return abs(current - start) + fraction
        }

    internal suspend fun seek(storyFraction: Float) {
        if (states.isEmpty()) return
        val progress = (storyFraction.coerceIn(0f, 1f)) * storyDistance
        val index = progress.toInt().coerceIn(0, states.lastIndex)
        val nextFraction = (progress - index).coerceIn(0f, 1f)
        seekToSegment(index, nextFraction)
    }
}
