package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.timeline.scrubStepIsInPlace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Connects Timeline scrubbing → [Animatic] through a conflated worker (so 60 Hz pointer drags never
 * starve multi-frame cross-slide seeks), Timeline transport (step / play) → [Animatic], and stage
 * navigation → Timeline playhead.
 */
@Composable
internal fun TimelineAnimaticSyncEffects(
    timelineController: DocumentTimelineController,
    animatic: Animatic,
    appScope: CoroutineScope,
    paused: Boolean = false,
) {
    val pendingScrubRequest = remember(animatic) { MutableStateFlow<Pair<Long, Int>?>(null) }
    var scrubSeq by remember(animatic) { mutableStateOf(0L) }
    var isApplyingScrub by remember(animatic) { mutableStateOf(false) }
    var playbackJob by remember(animatic) { mutableStateOf<Job?>(null) }
    val latestPaused by rememberUpdatedState(paused)

    DisposableEffect(timelineController, animatic) {
        timelineController.onPlayheadChanged = { timeMs ->
            if (!latestPaused) {
                scrubSeq += 1L
                pendingScrubRequest.value = scrubSeq to timeMs
            }
        }
        timelineController.onStepBeat = { delta ->
            playbackJob?.cancel()
            playbackJob = null
            timelineController.isPlaying = false
            val cur = animatic.currentIndex
            val canStep = if (!timelineController.playCurrentSlideOnly) {
                true
            } else if (delta >= 0) {
                val maxBeat = animatic.storyboard.indices
                    .filter { it.sceneIndex == cur.sceneIndex }
                    .maxOfOrNull { it.frameIndex } ?: cur.frameIndex
                cur.frameIndex < maxBeat
            } else {
                cur.frameIndex > 0
            }
            if (canStep) {
                val direction = if (delta >= 0) AdvanceDirection.Forward else AdvanceDirection.Backward
                appScope.launch {
                    animatic.advance(direction)
                }
            }
        }
        timelineController.onTogglePlayback = {
            if (timelineController.activeSubCompLoopId != null) {
                playbackJob?.cancel()
                playbackJob = null
                timelineController.isPlaying = !timelineController.isPlaying
            } else if (timelineController.isPlaying) {
                playbackJob?.cancel()
                playbackJob = null
                timelineController.isPlaying = false
            } else if (!latestPaused) {
                timelineController.isPlaying = true
                playbackJob?.cancel()
                playbackJob = appScope.launch {
                    try {
                        if (timelineController.playCurrentSlideOnly) {
                            val targetScene = animatic.currentIndex.sceneIndex
                            val slideIndices = animatic.storyboard.indices.filter { it.sceneIndex == targetScene }
                            if (slideIndices.size <= 1) {
                                // Single-beat slide: preview any ambient loops on this slide until paused.
                                val hasLoops = timelineController.snapshot.trackRefsByTrackId.values
                                    .filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
                                    .any { targetScene in it.sceneIndices }
                                if (hasLoops) {
                                    val wasLive = timelineController.previewLoopsLive
                                    timelineController.previewLoopsLive = true
                                    try {
                                        snapshotFlow {
                                            timelineController.isPlaying &&
                                                timelineController.previewLoopsLive &&
                                                animatic.currentIndex.sceneIndex == targetScene
                                        }.first { !it }
                                    } finally {
                                        if (!wasLive) timelineController.previewLoopsLive = false
                                    }
                                }
                                return@launch
                            }
                            if (animatic.currentIndex == slideIndices.last()) {
                                val startState = animatic.stateDescriptors.firstOrNull {
                                    it.sceneIndex == targetScene && !it.isBoundaryStart && !it.isBoundaryEnd && it.frameIndex == 0
                                }
                                if (startState != null) {
                                    animatic.seekToSegment(startState.stateIndex, 0f, rebuildScene = false)
                                    delay(120)
                                }
                            }
                            while (timelineController.isPlaying) {
                                val cur = animatic.currentIndex
                                if (cur.sceneIndex != targetScene || cur == slideIndices.last()) {
                                    break
                                }
                                animatic.advance(AdvanceDirection.Forward)
                                delay(350)
                            }
                        } else {
                            while (timelineController.isPlaying) {
                                val indices = animatic.storyboard.indices
                                if (indices.isEmpty() || animatic.currentIndex == indices.last()) {
                                    break
                                }
                                animatic.advance(AdvanceDirection.Forward)
                                delay(350)
                            }
                        }
                    } finally {
                        timelineController.isPlaying = false
                        playbackJob = null
                    }
                }
            }
        }
        onDispose {
            playbackJob?.cancel()
            playbackJob = null
            timelineController.isPlaying = false
            timelineController.onPlayheadChanged = null
            timelineController.onStepBeat = null
            timelineController.onTogglePlayback = null
        }
    }
    LaunchedEffect(timelineController, paused) {
        if (paused) {
            playbackJob?.cancel()
            playbackJob = null
            timelineController.isPlaying = false
            pendingScrubRequest.value = null
        }
    }
    LaunchedEffect(animatic, timelineController, paused) {
        if (paused) return@LaunchedEffect
        pendingScrubRequest.collect { req ->
            if (req == null) return@collect
            pendingScrubRequest.compareAndSet(req, null)
            val snap = timelineController.snapshot.snapshot
            if (snap.stateSpans.isEmpty()) return@collect
            val (stateIdx, frac) = snap.stateFractionForTimeMs(req.second)
            val inPlace = scrubStepIsInPlace(
                activeFrom = animatic.activeFromStateIndex,
                activeTo = animatic.activeToStateIndex,
                stateIndex = stateIdx,
                fraction = frac,
            )
            isApplyingScrub = true
            try {
                animatic.seekToSegment(stateIdx, frac, rebuildScene = !inPlace)
            } finally {
                isApplyingScrub = false
            }
        }
    }
    LaunchedEffect(animatic, timelineController, paused) {
        if (paused) return@LaunchedEffect
        timelineController.refreshSnapshot()
        snapshotFlow { animatic.activeFromStateIndex to animatic.activeFraction }
            .distinctUntilChanged()
            .collect { (stateIdx, frac) ->
                if (!timelineController.hasActiveGesture && !isApplyingScrub && pendingScrubRequest.value == null) {
                    val syncedMs = timelineController.snapshot.snapshot.timeMsForStateFraction(stateIdx, frac)
                    timelineController.syncPlayheadFromStage(syncedMs)
                }
            }
    }
}

internal fun isLiveLoopPreviewActive(
    isStudioOpen: Boolean,
    timelineController: DocumentTimelineController,
): Boolean =
    isStudioOpen &&
        timelineController.previewLoopsLive &&
        !timelineController.isScrubbingRuler &&
        !timelineController.hasActiveGesture &&
        timelineController.activeSubCompLoopId == null

/**
 * Returns the master-timeline activation origin for [loopId] at [rawMs] when driven by the Studio
 * timeline playhead (preserving continuity for merged shared-loop bars across adjacent slides), or
 * `null` when live free-clock loop playback is active.
 */
internal fun timelineLoopActivationOriginMillis(
    isStudioOpen: Boolean,
    timelineController: DocumentTimelineController,
    loopId: String,
    rawMs: Long,
): Long? {
    if (isLiveLoopPreviewActive(isStudioOpen, timelineController)) return null
    if (!isStudioOpen && !timelineController.hasActiveGesture) return null
    val row = timelineController.snapshot.snapshot.tracks.firstOrNull { it.trackId == "doc:loop:$loopId" } ?: return null
    val block = row.blocks.firstOrNull { rawMs in it.startMs.toLong()..(it.startMs + it.durationMs).toLong() }
        ?: row.blocks.lastOrNull { it.startMs.toLong() <= rawMs }
        ?: row.blocks.firstOrNull()
    return block?.startMs?.toLong()
}

@Composable
internal fun rememberFreeLoopClockMillis(
    deckKey: String,
    animate: Boolean,
): LongState {
    val freeClockMs = remember(deckKey) { mutableLongStateOf(0L) }
    LaunchedEffect(deckKey, animate) {
        if (!animate) return@LaunchedEffect
        var prevNanos = -1L
        while (true) {
            withFrameNanos { nanos ->
                if (prevNanos >= 0L) {
                    freeClockMs.longValue += ((nanos - prevNanos) / 1_000_000L).coerceAtLeast(0L)
                }
                prevNanos = nanos
            }
        }
    }
    return freeClockMs
}
