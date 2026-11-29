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
import dev.sebastiano.ciacola.timeline.DeckTimelineSnapshot
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.timeline.scrubStepIsInPlace
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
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
    val lastScrubbedStageState = remember(animatic) { mutableStateOf<Pair<Int, Float>?>(null) }
    val expectedPlaybackStageState = remember(animatic) { mutableStateOf<Triple<Int, Int, Float>?>(null) }
    var playbackStartNavEpoch by remember(animatic) { mutableStateOf<Int?>(null) }
    var isPlaybackSeeking by remember(animatic) { mutableStateOf(false) }
    var playbackEnabledLiveLoop by remember(animatic) { mutableStateOf(false) }
    val latestPaused by rememberUpdatedState(paused)

    fun cancelPlayback(resetPlaying: Boolean = true) {
        val prev = playbackJob
        playbackJob = null
        prev?.cancel()
        expectedPlaybackStageState.value = null
        playbackStartNavEpoch = null
        if (playbackEnabledLiveLoop) {
            playbackEnabledLiveLoop = false
            timelineController.previewLoopsLive = false
        }
        timelineController.isSweepingTimeline = false
        if (resetPlaying) {
            timelineController.isPlaying = false
        }
    }

    fun performPlaybackSeek(timeMs: Int, allowCrossSlide: Boolean) {
        isPlaybackSeeking = true
        try {
            timelineController.seekToMs(timeMs, allowCrossSlide = allowCrossSlide)
        } finally {
            isPlaybackSeeking = false
        }
    }

    DisposableEffect(timelineController, animatic) {
        timelineController.onPlayheadChanged = { timeMs ->
            if (!latestPaused) {
                if (
                    !isPlaybackSeeking &&
                    timelineController.activeSubCompLoopId == null &&
                    (timelineController.isPlaying || playbackJob != null)
                ) {
                    cancelPlayback()
                }
                scrubSeq += 1L
                pendingScrubRequest.value = scrubSeq to timeMs
            }
        }
        timelineController.onStepBeat = { delta ->
            cancelPlayback()
            pendingScrubRequest.value = null
            lastScrubbedStageState.value = null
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
                cancelPlayback(resetPlaying = false)
                timelineController.isPlaying = !timelineController.isPlaying
            } else if (timelineController.isPlaying) {
                cancelPlayback()
            } else if (!latestPaused) {
                cancelPlayback(resetPlaying = false)
                val navEpoch = animatic.navigationEpoch
                playbackStartNavEpoch = navEpoch
                timelineController.isPlaying = true
                lateinit var launchedJob: Job
                launchedJob = appScope.launch(start = CoroutineStart.LAZY) {
                    try {
                        if (timelineController.playCurrentSlideOnly) {
                            runCurrentSlidePlayback(
                                timelineController = timelineController,
                                animatic = animatic,
                                startNavEpoch = navEpoch,
                                isApplyingScrub = { isApplyingScrub },
                                hasPendingScrub = { pendingScrubRequest.value != null },
                                expectedStageState = { expectedPlaybackStageState.value },
                                onMarkEnabledLiveLoop = { enabled -> playbackEnabledLiveLoop = enabled },
                                seekPlayback = ::performPlaybackSeek,
                            )
                        } else {
                            runAllSlidesPlayback(
                                timelineController = timelineController,
                                animatic = animatic,
                                startNavEpoch = navEpoch,
                                isApplyingScrub = { isApplyingScrub },
                                hasPendingScrub = { pendingScrubRequest.value != null },
                                expectedStageState = { expectedPlaybackStageState.value },
                                seekPlayback = ::performPlaybackSeek,
                            )
                        }
                    } finally {
                        if (playbackJob === launchedJob) {
                            expectedPlaybackStageState.value = null
                            playbackStartNavEpoch = null
                            if (playbackEnabledLiveLoop) {
                                playbackEnabledLiveLoop = false
                                timelineController.previewLoopsLive = false
                            }
                            timelineController.isSweepingTimeline = false
                            timelineController.isPlaying = false
                            playbackJob = null
                        }
                    }
                }
                playbackJob = launchedJob
                launchedJob.start()
            }
        }
        onDispose {
            cancelPlayback()
            timelineController.onPlayheadChanged = null
            timelineController.onStepBeat = null
            timelineController.onTogglePlayback = null
        }
    }
    LaunchedEffect(timelineController, paused) {
        if (paused) {
            cancelPlayback()
            pendingScrubRequest.value = null
        }
    }
    LaunchedEffect(animatic, timelineController, paused) {
        if (paused) return@LaunchedEffect
        pendingScrubRequest.collect { req ->
            if (req == null) return@collect
            pendingScrubRequest.compareAndSet(req, null)
            val navEpoch = playbackStartNavEpoch
            if (timelineController.isPlaying && navEpoch != null && animatic.navigationEpoch != navEpoch) {
                cancelPlayback()
                return@collect
            }
            val snap = timelineController.snapshot.snapshot
            if (snap.stateSpans.isEmpty()) return@collect
            val (stateIdx, frac) = snap.stateFractionForTimeMs(req.second)
            val inPlace = scrubStepIsInPlace(
                activeFrom = animatic.activeFromStateIndex,
                activeTo = animatic.activeToStateIndex,
                stateIndex = stateIdx,
                fraction = frac,
            )
            val expected = normalizedSeekTarget(animatic, stateIdx, frac)
            isApplyingScrub = true
            try {
                animatic.seekToSegment(stateIdx, frac, rebuildScene = !inPlace)
                val actual = animatic.activeFromStateIndex to animatic.activeToStateIndex
                if (actual == expected) {
                    val activeFrac = animatic.activeFraction
                    lastScrubbedStageState.value = animatic.activeFromStateIndex to activeFrac
                    if (timelineController.isPlaying) {
                        expectedPlaybackStageState.value = Triple(actual.first, actual.second, activeFrac)
                    }
                } else if (timelineController.isPlaying) {
                    cancelPlayback()
                }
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
                val scrubbed = lastScrubbedStageState.value
                if (scrubbed != null && scrubbed.first == stateIdx && scrubbed.second == frac) {
                    return@collect
                }
                lastScrubbedStageState.value = null
                if (!isApplyingScrub && pendingScrubRequest.value == null) {
                    if (
                        timelineController.isPlaying &&
                        hasExternalStageNavigation(
                            animatic = animatic,
                            startNavEpoch = playbackStartNavEpoch,
                            isApplyingScrub = { isApplyingScrub },
                            hasPendingScrub = { pendingScrubRequest.value != null },
                            expectedStageState = { expectedPlaybackStageState.value },
                        )
                    ) {
                        cancelPlayback()
                    }
                    if (!timelineController.isPlaying && !timelineController.hasActiveGesture) {
                        val syncedMs = timelineController.snapshot.snapshot.timeMsForStateFraction(stateIdx, frac)
                        timelineController.syncPlayheadFromStage(syncedMs)
                    }
                }
            }
    }
}

private fun hasExternalStageNavigation(
    animatic: Animatic,
    startNavEpoch: Int?,
    isApplyingScrub: () -> Boolean,
    hasPendingScrub: () -> Boolean,
    expectedStageState: () -> Triple<Int, Int, Float>?,
): Boolean {
    if (startNavEpoch != null && animatic.navigationEpoch != startNavEpoch) return true
    val expected = expectedStageState() ?: return false
    if (isApplyingScrub() || hasPendingScrub()) return false
    return animatic.activeFromStateIndex != expected.first ||
        animatic.activeToStateIndex != expected.second ||
        abs(animatic.activeFraction - expected.third) > 1e-3f
}

private fun activeSceneIndex(animatic: Animatic): Int =
    animatic.stateDescriptors.getOrNull(animatic.activeFromStateIndex)?.sceneIndex
        ?: animatic.currentIndex.sceneIndex

private fun normalizedSeekTarget(animatic: Animatic, stateIdx: Int, frac: Float): Pair<Int, Int> {
    val lastIdx = animatic.stateDescriptors.lastIndex.coerceAtLeast(0)
    var segment = stateIdx.coerceIn(0, lastIdx)
    var clampedFraction = frac.coerceIn(0f, 1f)
    if (clampedFraction >= 1f && segment < lastIdx) {
        segment += 1
        clampedFraction = 0f
    }
    if (segment == lastIdx) clampedFraction = 0f
    val toIdx = if (clampedFraction > 0f && segment < lastIdx) segment + 1 else segment
    return segment to toIdx
}

private fun hasInfiniteLoopOnScene(
    timelineController: DocumentTimelineController,
    sceneIndex: Int,
): Boolean = timelineController.snapshot.trackRefsByTrackId.values
    .filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
    .any { sceneIndex in it.sceneIndices && it.effectiveIterations == null }

private fun currentSlideOwnTimeRange(
    timelineController: DocumentTimelineController,
    sceneIndex: Int,
): Pair<Int, Int> {
    if (timelineController.currentPresentedSceneIndex == sceneIndex) {
        timelineController.activeSlideOwnTimeRange()?.let { return it }
    }
    return slideOwnTimeRange(timelineController.snapshot.snapshot, sceneIndex)
}

private fun slideOwnTimeRange(snapshot: DeckTimelineSnapshot, sceneIndex: Int): Pair<Int, Int> {
    val slideBar = snapshot.slides.firstOrNull { it.sceneIndex == sceneIndex }
        ?: return 0 to snapshot.totalDurationMs.coerceAtLeast(0)
    val ownStart = (slideBar.startMs + slideBar.overlapInMs).coerceAtLeast(0)
    val holdEnd = (slideBar.endMs - slideBar.overlapOutMs).coerceAtLeast(ownStart)
    val isLastSlide = slideBar.sceneIndex >= snapshot.slides.lastIndex
    val ownEnd = if (isLastSlide) holdEnd else (holdEnd - 1).coerceAtLeast(ownStart)
    return ownStart to ownEnd
}

private suspend fun sweepTimelinePlayhead(
    timelineController: DocumentTimelineController,
    startMs: Int,
    endMsProvider: () -> Int,
    allowCrossSlide: Boolean,
    canContinue: () -> Boolean,
    seekPlayback: (Int, Boolean) -> Unit,
): Int {
    var curMs = startMs
    var prevNanos = -1L
    timelineController.isSweepingTimeline = true
    try {
        while (curMs < endMsProvider() && canContinue()) {
            val deltaMs = withFrameNanos { nanos ->
                if (prevNanos < 0L) {
                    prevNanos = nanos
                    0L
                } else {
                    val rawDeltaNanos = (nanos - prevNanos).coerceAtLeast(0L)
                    if (rawDeltaNanos > 100_000_000L) {
                        prevNanos = nanos
                        100L
                    } else {
                        prevNanos = nanos - (rawDeltaNanos % 1_000_000L)
                        rawDeltaNanos / 1_000_000L
                    }
                }
            }
            if (!canContinue()) break
            val latestEndMs = endMsProvider()
            if (deltaMs > 0L || curMs > latestEndMs) {
                curMs = (curMs + deltaMs.toInt()).coerceAtMost(latestEndMs)
                seekPlayback(curMs, allowCrossSlide)
            }
        }
    } finally {
        timelineController.isSweepingTimeline = false
    }
    return curMs
}

private suspend fun runCurrentSlidePlayback(
    timelineController: DocumentTimelineController,
    animatic: Animatic,
    startNavEpoch: Int,
    isApplyingScrub: () -> Boolean,
    hasPendingScrub: () -> Boolean,
    expectedStageState: () -> Triple<Int, Int, Float>?,
    onMarkEnabledLiveLoop: (Boolean) -> Unit,
    seekPlayback: (Int, Boolean) -> Unit,
) {
    val targetScene = activeSceneIndex(animatic)
    val initialRange = currentSlideOwnTimeRange(timelineController, targetScene)
    val initialMs = timelineController.playheadMs
    val sweepStartMs = if (initialMs < initialRange.first || initialMs >= initialRange.second - 16) {
        seekPlayback(
            initialRange.first,
            timelineController.currentPresentedSceneIndex != targetScene,
        )
        initialRange.first
    } else {
        initialMs
    }

    val hasExternalNavigation = {
        hasExternalStageNavigation(
            animatic = animatic,
            startNavEpoch = startNavEpoch,
            isApplyingScrub = isApplyingScrub,
            hasPendingScrub = hasPendingScrub,
            expectedStageState = expectedStageState,
        )
    }

    try {
        val curMs = sweepTimelinePlayhead(
            timelineController = timelineController,
            startMs = sweepStartMs,
            endMsProvider = { currentSlideOwnTimeRange(timelineController, targetScene).second },
            allowCrossSlide = false,
            canContinue = {
                timelineController.isPlaying &&
                    timelineController.playCurrentSlideOnly &&
                    !timelineController.isScrubbingRuler &&
                    !timelineController.hasActiveGesture &&
                    timelineController.activeSubCompLoopId == null &&
                    activeSceneIndex(animatic) == targetScene &&
                    !hasExternalNavigation()
            },
            seekPlayback = seekPlayback,
        )
        val latestEndMs = currentSlideOwnTimeRange(timelineController, targetScene).second
        val stillActive = curMs >= latestEndMs &&
            timelineController.isPlaying &&
            timelineController.playCurrentSlideOnly &&
            !timelineController.isScrubbingRuler &&
            !timelineController.hasActiveGesture &&
            timelineController.activeSubCompLoopId == null &&
            activeSceneIndex(animatic) == targetScene &&
            !hasExternalNavigation()

        if (stillActive && hasInfiniteLoopOnScene(timelineController, targetScene)) {
            if (!timelineController.previewLoopsLive) {
                timelineController.previewLoopsLive = true
                onMarkEnabledLiveLoop(true)
            }
            val endBeatIndex = animatic.storyboard.indices.lastOrNull { it.sceneIndex == targetScene }
            // Keep live loop preview running after reaching the slide's end until paused,
            // scrubbed, switched to All mode, loop-edited to finite, or navigated away.
            snapshotFlow {
                timelineController.isPlaying &&
                    timelineController.previewLoopsLive &&
                    timelineController.playCurrentSlideOnly &&
                    !timelineController.isScrubbingRuler &&
                    !timelineController.hasActiveGesture &&
                    timelineController.activeSubCompLoopId == null &&
                    activeSceneIndex(animatic) == targetScene &&
                    hasInfiniteLoopOnScene(timelineController, targetScene) &&
                    (
                        isApplyingScrub() ||
                            hasPendingScrub() ||
                            endBeatIndex == null ||
                            (animatic.currentIndex == endBeatIndex && animatic.activeFraction <= 0f)
                        )
            }.first { !it }
        }
    } finally {
        if (
            activeSceneIndex(animatic) != targetScene &&
            !timelineController.hasActiveGesture &&
            !isApplyingScrub() &&
            !hasPendingScrub()
        ) {
            val syncedMs = timelineController.snapshot.snapshot.timeMsForStateFraction(
                animatic.activeFromStateIndex,
                animatic.activeFraction,
            )
            timelineController.syncPlayheadFromStage(syncedMs)
        }
    }
}

private suspend fun runAllSlidesPlayback(
    timelineController: DocumentTimelineController,
    animatic: Animatic,
    startNavEpoch: Int,
    isApplyingScrub: () -> Boolean,
    hasPendingScrub: () -> Boolean,
    expectedStageState: () -> Triple<Int, Int, Float>?,
    seekPlayback: (Int, Boolean) -> Unit,
) {
    val initialTotalMs = timelineController.snapshot.snapshot.totalDurationMs.coerceAtLeast(0)
    val sweepStartMs = if (timelineController.playheadMs >= initialTotalMs - 16) {
        seekPlayback(0, true)
        0
    } else {
        timelineController.playheadMs.coerceIn(0, initialTotalMs)
    }
    val hasExternalNavigation = {
        hasExternalStageNavigation(
            animatic = animatic,
            startNavEpoch = startNavEpoch,
            isApplyingScrub = isApplyingScrub,
            hasPendingScrub = hasPendingScrub,
            expectedStageState = expectedStageState,
        )
    }
    sweepTimelinePlayhead(
        timelineController = timelineController,
        startMs = sweepStartMs,
        endMsProvider = { timelineController.snapshot.snapshot.totalDurationMs.coerceAtLeast(0) },
        allowCrossSlide = true,
        canContinue = {
            timelineController.isPlaying &&
                !timelineController.playCurrentSlideOnly &&
                !timelineController.isScrubbingRuler &&
                !timelineController.hasActiveGesture &&
                timelineController.activeSubCompLoopId == null &&
                !hasExternalNavigation()
        },
        seekPlayback = seekPlayback,
    )
}

internal fun isLiveLoopPreviewActive(
    isStudioOpen: Boolean,
    timelineController: DocumentTimelineController,
): Boolean =
    isStudioOpen &&
        timelineController.previewLoopsLive &&
        !timelineController.isScrubbingRuler &&
        !timelineController.isSweepingTimeline &&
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
