package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.document.presentedStageIndex
import dev.sebastiano.ciacola.timeline.DeckTimelineSnapshot
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.timeline.LoopSubCompPlaybackEffect
import dev.sebastiano.ciacola.timeline.ScrubStepEndpoint
import dev.sebastiano.ciacola.timeline.loopBarOriginMs
import dev.sebastiano.ciacola.timeline.scrubStepPolicy
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private data class TimelineScrubRequest(
    val seq: Long,
    val timeMs: Int,
    /** The snapshot [timeMs] was computed against. A reload can land before the request is applied. */
    val snapshot: DeckTimelineSnapshot,
    /** [Animatic.navigationEpoch] when this was asked for. A jump or a step after that moves the stage on. */
    val navEpoch: Int,
    val forceRebuild: Boolean = false,
)

private data class TimelineSettleWatchKey(
    val scrubbing: Boolean,
    val applying: Boolean,
    val hasPending: Boolean,
    val needsSettle: Boolean,
)

/** The timeline snapshot the stage last matched, and the playhead time it matched at. */
private class StageMatch(val snapshot: DeckTimelineSnapshot, val playheadMs: Int)

private data class TimelineStageSyncKey(
    val stateIdx: Int,
    val frac: Float,
    val busy: Boolean,
)

/** [presentedStageIndex] as `(sceneIndex, beatIndex)`, so App Bar, Inspector, Timeline and Review agree. */
internal fun Animatic.presentedLocation(): Pair<Int, Int> =
    presentedStageIndex().let { it.sceneIndex to it.frameIndex }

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
    pendingSlideJump: PendingSlideJump? = null,
    reducedMotion: Boolean = false,
) {
    val pendingScrubRequest = remember(animatic) { MutableStateFlow<TimelineScrubRequest?>(null) }
    var scrubSeq by remember(animatic) { mutableStateOf(0L) }
    var isApplyingScrub by remember(animatic) { mutableStateOf(false) }
    var hasPendingScrubRequest by remember(animatic) { mutableStateOf(false) }
    var needsCleanSettleRebuild by remember(animatic) { mutableStateOf(false) }
    var lastAppliedAnimaticPos by remember(animatic) { mutableStateOf<Pair<Int, Float>?>(null) }
    var playbackJob by remember(animatic) { mutableStateOf<Job?>(null) }
    val expectedPlaybackStageState = remember(animatic) { mutableStateOf<Triple<Int, Int, Float>?>(null) }
    var playbackStartNavEpoch by remember(animatic) { mutableStateOf<Int?>(null) }
    var isPlaybackSeeking by remember(animatic) { mutableStateOf(false) }
    var playbackEnabledLiveLoop by remember(animatic) { mutableStateOf(false) }
    // The timeline snapshot that the stage position last matched, with the playhead time at that
    // moment: refreshSnapshot can clamp the playhead to a shorter deck before the retime effect runs.
    // Not snapshot state: only read when the snapshot changes (see the retime effect below).
    val stageMatch = remember(animatic) { arrayOfNulls<StageMatch>(1) }
    val composedLength = remember(animatic) { ComposedSegmentLength() }
    if (!paused) LoopSubCompPlaybackEffect(timelineController)
    val latestPaused by rememberUpdatedState(paused)
    val latestReducedMotion by rememberUpdatedState(reducedMotion)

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

    fun clearPendingScrubState(forceClearInFlight: Boolean = false) {
        pendingScrubRequest.value = null
        hasPendingScrubRequest = false
        needsCleanSettleRebuild = false
        if (forceClearInFlight || !isApplyingScrub) {
            timelineController.isTimelineSeekInFlight = false
        }
    }

    /** A jump or a step moved the stage after a seek was asked for: the stage stays there, and the playhead follows it. */
    fun yieldToNavigation() {
        needsCleanSettleRebuild = false
        lastAppliedAnimaticPos = null
        // Playback that began after the move goes on.
        if (timelineController.isPlaying && playbackStartNavEpoch != animatic.navigationEpoch) cancelPlayback()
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
                hasPendingScrubRequest = true
                timelineController.isTimelineSeekInFlight = true
                pendingScrubRequest.value = TimelineScrubRequest(
                    seq = scrubSeq,
                    timeMs = timeMs,
                    snapshot = timelineController.snapshot.snapshot,
                    navEpoch = animatic.navigationEpoch,
                )
            }
        }
        timelineController.onStepBeat = { delta ->
            cancelPlayback()
            clearPendingScrubState()
            val cur = animatic.currentIndex
            val lockedScene = timelineController.currentPresentedSceneIndex
            val activeDesc = animatic.stateDescriptors.getOrNull(animatic.activeFromStateIndex)
            val atLockedBoundaryStart = activeDesc?.isBoundaryStart == true &&
                activeDesc.sceneIndex == lockedScene &&
                animatic.activeFraction <= 0f
            // While a step still plays, another press goes on from the step it heads for, not from the one it left.
            val heading = animatic.targetIndex.takeIf { !animatic.isParkedBetweenFrames && it != cur }
            val canStep = if (!timelineController.playCurrentSlideOnly) {
                true
            } else if (delta >= 0 && heading != null) {
                val next = Storyboard.Index(lockedScene, heading.frameIndex + 1)
                heading.sceneIndex == lockedScene && next in animatic.storyboard.indices
            } else if (atLockedBoundaryStart) {
                delta > 0
            } else if (delta >= 0) {
                val maxBeat = animatic.storyboard.indices
                    .filter { it.sceneIndex == lockedScene }
                    .maxOfOrNull { it.frameIndex } ?: cur.frameIndex
                (cur.sceneIndex == lockedScene && cur.frameIndex < maxBeat) ||
                    (activeDesc?.isBoundaryStart == true && activeDesc.sceneIndex == lockedScene)
            } else {
                cur.sceneIndex == lockedScene &&
                    (cur.frameIndex > 0 || (animatic.activeFraction > 0f && animatic.targetIndex.sceneIndex == lockedScene))
            }
            if (canStep) {
                lastAppliedAnimaticPos = null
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
                lastAppliedAnimaticPos = null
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
            clearPendingScrubState(forceClearInFlight = true)
            lastAppliedAnimaticPos = null
            timelineController.onPlayheadChanged = null
            timelineController.onStepBeat = null
            timelineController.onTogglePlayback = null
        }
    }
    LaunchedEffect(timelineController, paused) {
        if (paused) {
            cancelPlayback()
            clearPendingScrubState(forceClearInFlight = true)
            lastAppliedAnimaticPos = null
            // The timeline can leave the stage in the middle of an animation, or at the start of a slide
            // whose first Build Step has not played. An audience must not see that frame, so the stage
            // rests on the Build Step that Studio shows for it.
            if (animatic.isParkedBetweenFrames) {
                val (sceneIndex, beatIndex) = animatic.presentedLocation()
                animatic.jumpTo(Storyboard.Index(sceneIndex, beatIndex))
            }
        }
    }
    // A step with Next enters a segment without a seek from here, and an edit can stop it inside. This
    // runs once per segment, also while paused, so the length is the one from before any later edit.
    LaunchedEffect(animatic, timelineController) {
        snapshotFlow { animatic.activeFromStateIndex to animatic.activeToStateIndex }.collect { (from, to) ->
            composedLength.record(timelineController.snapshot.snapshot, from, to, latestReducedMotion)
        }
    }
    LaunchedEffect(animatic, timelineController, paused) {
        if (paused) return@LaunchedEffect
        pendingScrubRequest.collect { req ->
            if (req == null) return@collect
            pendingScrubRequest.compareAndSet(req, null)
            hasPendingScrubRequest = pendingScrubRequest.value != null
            val navEpoch = playbackStartNavEpoch
            val leftPlayback = timelineController.isPlaying && navEpoch != null && animatic.navigationEpoch != navEpoch
            if (leftPlayback || animatic.navigationEpoch != req.navEpoch) {
                yieldToNavigation()
                if (pendingScrubRequest.value == null) {
                    timelineController.isTimelineSeekInFlight = false
                }
                return@collect
            }
            // Map the time through the snapshot it was computed against. If a reload has landed since,
            // the retime effect then remaps the stage from this pair to the newer snapshot.
            val snap = req.snapshot
            if (snap.stateSpans.isEmpty()) {
                if (pendingScrubRequest.value == null && !needsCleanSettleRebuild) {
                    timelineController.isTimelineSeekInFlight = false
                }
                return@collect
            }
            val (stateIdx, frac) = snap.stateFractionForTimeMs(req.timeMs)
            val dragging = timelineController.isScrubbingRuler
            val motion = latestReducedMotion
            val prev = ScrubStepEndpoint.fromActiveAnimatic(animatic)
            val next = ScrubStepEndpoint.fromStateIndex(animatic, stateIdx, frac)
            val decision = scrubStepPolicy(
                prev = prev,
                next = next,
                dragging = dragging,
                forceRebuild = req.forceRebuild ||
                    (!dragging && needsCleanSettleRebuild) ||
                    composedLength.isOutdated(snap, stateIdx, frac, motion),
            )
            val expected = normalizedSeekTarget(animatic, stateIdx, frac)
            if (!decision.inPlace) {
                needsCleanSettleRebuild = false
            } else if (decision.crossedIntraSlideBeat) {
                needsCleanSettleRebuild = true
            }
            isApplyingScrub = true
            timelineController.isTimelineSeekInFlight = true
            try {
                animatic.seekToSegment(stateIdx, frac, rebuildScene = !decision.inPlace)
                if (animatic.navigationEpoch != req.navEpoch) {
                    yieldToNavigation()
                    return@collect
                }
                // The seek suspends across frames, and a reload can clamp the playhead meanwhile. Pair the
                // snapshot with the time this seek mapped through it, not with the playhead now.
                stageMatch[0] = StageMatch(snap, req.timeMs)
                composedLength.record(snap, animatic.activeFromStateIndex, animatic.activeToStateIndex, motion)
                val activeFrac = animatic.activeFraction
                lastAppliedAnimaticPos = animatic.activeFromStateIndex to activeFrac
                val actual = animatic.activeFromStateIndex to animatic.activeToStateIndex
                if (actual == expected) {
                    if (timelineController.isPlaying) {
                        expectedPlaybackStageState.value = Triple(actual.first, actual.second, activeFrac)
                    }
                } else if (timelineController.isPlaying) {
                    cancelPlayback()
                }
            } finally {
                isApplyingScrub = false
                hasPendingScrubRequest = pendingScrubRequest.value != null
                if (pendingScrubRequest.value == null && !needsCleanSettleRebuild) {
                    timelineController.isTimelineSeekInFlight = false
                }
            }
        }
    }
    LaunchedEffect(animatic, timelineController, paused) {
        if (paused) return@LaunchedEffect
        var wasScrubbing = timelineController.isScrubbingRuler
        snapshotFlow {
            TimelineSettleWatchKey(
                scrubbing = timelineController.isScrubbingRuler,
                applying = isApplyingScrub,
                hasPending = hasPendingScrubRequest,
                needsSettle = needsCleanSettleRebuild,
            )
        }.collect { (scrubbing, applying, hasPending, needsSettle) ->
            val dragJustEnded = wasScrubbing && !scrubbing
            wasScrubbing = scrubbing
            if (!scrubbing && !applying && !hasPending) {
                if (needsSettle) {
                    scrubSeq += 1L
                    hasPendingScrubRequest = true
                    timelineController.isTimelineSeekInFlight = true
                    pendingScrubRequest.value = TimelineScrubRequest(
                        seq = scrubSeq,
                        timeMs = timelineController.playheadMs,
                        snapshot = timelineController.snapshot.snapshot,
                        navEpoch = animatic.navigationEpoch,
                        forceRebuild = true,
                    )
                } else if (dragJustEnded) {
                    timelineController.isTimelineSeekInFlight = false
                }
            }
        }
    }
    // A slide command's jump (see showSlide), applied to the animatic built for its edit. When that
    // rebuild lands, this effect restarts with the new animatic and finds the same jump.
    LaunchedEffect(animatic, timelineController, paused, pendingSlideJump) {
        if (paused || pendingSlideJump == null) return@LaunchedEffect
        snapshotFlow { pendingSlideJump.request }.collect { request ->
            if (request != null) applySlideJump(request, pendingSlideJump, timelineController, animatic)
        }
    }
    LaunchedEffect(animatic, timelineController, paused) {
        if (paused) return@LaunchedEffect
        timelineController.refreshSnapshot()
        if (stageMatch[0] == null) stageMatch[0] = StageMatch(timelineController.snapshot.snapshot, timelineController.playheadMs)
        snapshotFlow {
            val busy = timelineController.hasActiveGesture ||
                timelineController.isScrubbingRuler ||
                timelineController.isTimelineSeekInFlight ||
                isApplyingScrub ||
                hasPendingScrubRequest ||
                pendingSlideJump?.request != null ||
                animatic.scrubSettling
            TimelineStageSyncKey(
                stateIdx = animatic.activeFromStateIndex,
                frac = animatic.activeFraction,
                busy = busy,
            )
        }
            .distinctUntilChanged()
            .collect { (stateIdx, frac, busy) ->
                if (busy) return@collect
                val applied = lastAppliedAnimaticPos
                if (applied != null && stateIdx == applied.first && abs(frac - applied.second) <= 1e-3f) {
                    return@collect
                }
                val snap = timelineController.snapshot.snapshot
                if (snap.stateSpans.isNotEmpty()) {
                    val (expectedStateIdx, expectedFrac) = snap.stateFractionForTimeMs(timelineController.playheadMs)
                    val inActiveZeroDurationSegment = animatic.activeFromStateIndex != animatic.activeToStateIndex &&
                        animatic.effectiveDurationNanos() == 0L
                    val matchesExpected = stateIdx == expectedStateIdx &&
                        (abs(frac - expectedFrac) <= 1e-3f || (frac == 0f && inActiveZeroDurationSegment))
                    if (matchesExpected) {
                        stageMatch[0] = StageMatch(snap, timelineController.playheadMs)
                        return@collect
                    }
                }
                lastAppliedAnimaticPos = null
                // Play in an open loop timeline plays only that loop: the playhead still follows the stage.
                val playsLoopOnly = timelineController.activeSubCompLoopId != null
                if (
                    timelineController.isPlaying &&
                    !playsLoopOnly &&
                    hasExternalStageNavigation(
                        animatic = animatic,
                        startNavEpoch = playbackStartNavEpoch,
                        isApplyingScrub = { isApplyingScrub },
                        hasPendingScrub = { hasPendingScrubRequest },
                        expectedStageState = { expectedPlaybackStageState.value },
                    )
                ) {
                    cancelPlayback()
                }
                if (!timelineController.isPlaying || playsLoopOnly) {
                    val syncedMs = snap.timeMsForStateFraction(stateIdx, frac)
                    timelineController.syncPlayheadFromStage(syncedMs)
                    stageMatch[0] = StageMatch(snap, syncedMs)
                }
            }
    }
    // The timeline always shows full motion, but the stage plays shorter steps with reduced motion.
    // Compose keeps the length a step had when the stage entered it, so a stage parked inside a step
    // must enter it again when the setting changes. A seek that is under way does that itself.
    LaunchedEffect(animatic, timelineController, paused, reducedMotion) {
        if (paused) return@LaunchedEffect
        snapshotFlow { hasPendingScrubRequest || isApplyingScrub }.first { !it }
        if (!animatic.isParkedBetweenFrames) return@LaunchedEffect
        if (!composedLength.isFromOtherMotion(animatic.activeFromStateIndex, animatic.activeFraction, reducedMotion)) return@LaunchedEffect
        scrubSeq += 1L
        hasPendingScrubRequest = true
        timelineController.isTimelineSeekInFlight = true
        pendingScrubRequest.value = TimelineScrubRequest(
            seq = scrubSeq,
            timeMs = timelineController.playheadMs,
            snapshot = timelineController.snapshot.snapshot,
            navEpoch = animatic.navigationEpoch,
            forceRebuild = true,
        )
    }
    // A re-planned timeline (a reload from disk, or an edit to build timing) can retime the segment
    // the stage is parked in. The stage keeps its segment fraction, so without this it would show a
    // different moment than the playhead: for example a build that has already entered while the
    // playhead is still before that build's Enter bar.
    LaunchedEffect(animatic, timelineController, paused) {
        if (paused) return@LaunchedEffect
        snapshotFlow {
            // A sweep remaps its own time. After it, playback can wait on an endless loop: then nothing
            // moves the playhead, so it follows an edit here, as it does without playback.
            val busy = timelineController.isSweepingTimeline ||
                (timelineController.isPlaying && !timelineController.previewLoopsLive) ||
                timelineController.hasActiveGesture ||
                timelineController.isScrubbingRuler ||
                timelineController.isTimelineSeekInFlight ||
                isApplyingScrub ||
                hasPendingScrubRequest ||
                pendingSlideJump?.request != null ||
                animatic.scrubSettling
            timelineController.snapshot.snapshot.takeUnless { busy }
        }.collect { snap ->
            if (snap == null) return@collect
            val matched = stageMatch[0]
            if (matched == null || matched.snapshot === snap) return@collect
            val currentMs = timelineController.playheadMs
            // Every StageMatch pairs a snapshot with the time that put the stage where it is, mapped
            // through that snapshot. Unchanged spans keep that time valid in the new snapshot.
            if (matched.snapshot.stateSpans == snap.stateSpans) {
                stageMatch[0] = StageMatch(snap, matched.playheadMs)
                return@collect
            }
            // Remap from the time the stage matched, not from a playhead that the refresh clamped to
            // a shorter deck. A playhead that moved for another reason is taken as it is.
            val clampedMatchedMs = matched.playheadMs.coerceIn(0, snap.totalDurationMs.coerceAtLeast(0))
            val parkedMs = if (currentMs == matched.playheadMs || currentMs == clampedMatchedMs) matched.playheadMs else currentMs
            // Without a remap, keep the old pair: it still says truthfully where the stage is.
            val remappedMs = remapPlayheadAfterRetime(matched.snapshot, snap, parkedMs) ?: return@collect
            if (remappedMs != timelineController.playheadMs) timelineController.syncPlayheadFromStage(remappedMs)
            // Pair the new snapshot with the remapped time even when the stage needs no seek below, so
            // that a later refresh remaps from where the playhead now is.
            stageMatch[0] = StageMatch(snap, remappedMs)
            val (stateIdx, frac) = snap.stateFractionForTimeMs(remappedMs)
            // The same fraction of a segment that changed length still needs the seek: it rebuilds the scene.
            val atFraction = animatic.activeFromStateIndex == stateIdx && abs(animatic.activeFraction - frac) <= 1e-3f
            if (atFraction && !composedLength.isOutdated(snap, stateIdx, frac, latestReducedMotion)) return@collect
            scrubSeq += 1L
            hasPendingScrubRequest = true
            timelineController.isTimelineSeekInFlight = true
            pendingScrubRequest.value = TimelineScrubRequest(scrubSeq, remappedMs, snap, animatic.navigationEpoch)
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
    var planned = timelineController.snapshot.snapshot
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
            // An edit or a reload can move the running step in time. Go on from the same moment of that
            // step, before the end of the new plan limits the time.
            val latest = timelineController.snapshot.snapshot
            if (latest !== planned) {
                curMs = remapSweepAfterRetime(planned, latest, curMs)
                planned = latest
            }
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

/**
 * Whether Studio's ambient loops run on the free clock instead of following the Timeline playhead.
 * They do with "Preview loops live" on, and also whenever the playhead rests, like simulations, so a
 * loop keeps playing after the slide's builds and transition instead of freezing on the last frame
 * the playhead reached. Scrubbing, sweeping and gestures still show the playhead's deterministic
 * loop frame. An open loop timeline holds only its own loop, see [loopTimelineScrubMillis].
 */
internal fun isLiveLoopPreviewActive(
    isStudioOpen: Boolean,
    timelineController: DocumentTimelineController,
): Boolean =
    isStudioOpen &&
        (timelineController.previewLoopsLive || isTimelinePlayheadResting(isStudioOpen, timelineController)) &&
        !timelineController.isScrubbingRuler &&
        !timelineController.isSweepingTimeline &&
        !timelineController.hasActiveGesture

/**
 * Whether the Studio Timeline playhead drives the stage but nothing moves it: no ruler scrub, sweep,
 * explicit seek (Home, End, a header click) queued or being applied, gesture or playback.
 * Simulations then run live, as in show mode. Play in an open loop timeline plays only that loop, so
 * the playhead rests meanwhile.
 */
internal fun isTimelinePlayheadResting(
    isStudioOpen: Boolean,
    timelineController: DocumentTimelineController,
): Boolean =
    isStudioOpen &&
        (!timelineController.isPlaying || timelineController.activeSubCompLoopId != null) &&
        !timelineController.isScrubbingRuler &&
        !timelineController.isSweepingTimeline &&
        !timelineController.isTimelineSeekInFlight &&
        !timelineController.hasActiveGesture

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
    return loopBarOriginMs(row, rawMs)
}

/**
 * The time that the open loop timeline shows for [loopId], or `null` when that loop plays as usual. A
 * loop timeline stays open while the author presents or looks at another slide, so it must hold only
 * its own loop, and only while Studio is open.
 */
internal fun loopTimelineScrubMillis(
    isStudioOpen: Boolean,
    timelineController: DocumentTimelineController,
    loopId: String,
): Long? =
    if (isStudioOpen && timelineController.activeSubCompLoopId == loopId) timelineController.subCompositionScrubMillis else null

/** A slide to show once the stage's animatic has caught up with the structural edit that made it. */
internal class PendingSlideJump {
    /** One request to show Build Step [beat] of a slide. Each one is a new object, so a later request for the same slide counts too. */
    class Request(val slideId: String, val beat: Int)

    var request: Request? by mutableStateOf(null)
        private set

    /** Asks for a jump. It takes the place of one that is still pending. */
    fun request(slideId: String, beat: Int = 0) {
        request = Request(slideId, beat)
    }

    /** Ends [done], and leaves a request that came after it. */
    fun finish(done: Request) {
        if (request === done) request = null
    }
}

/** Frames to wait for an edit's storyboard rebuild before moving the stage anyway. */
private const val SLIDE_JUMP_MAX_WAIT_FRAMES = 10

private suspend fun applySlideJump(
    request: PendingSlideJump.Request,
    jump: PendingSlideJump,
    timelineController: DocumentTimelineController,
    animatic: Animatic,
) {
    // The edit rebuilds the animatic in its next frame, which cancels this call and runs it again on
    // the new animatic. A changed slide count shows that the rebuild has landed; a move keeps the
    // count, so always wait two frames.
    var frames = 0
    while (frames < 2 ||
        (frames < SLIDE_JUMP_MAX_WAIT_FRAMES && animatic.storyboard.scenes.size != playingSlideCount(timelineController))
    ) {
        withFrameNanos { }
        frames++
    }
    // A second Undo can ask for another slide during the wait or the jump: that request comes next.
    if (jump.request !== request) return
    val slideId = request.slideId
    val sceneIdx = timelineController.store.document.slides.filter { !it.skipped }.indexOfFirst { it.id == slideId }
    if (sceneIdx >= 0) {
        val lastFrame = animatic.storyboard.scenes.getOrNull(sceneIdx)?.frames?.lastIndex ?: 0
        val beat = request.beat.coerceIn(0, lastFrame.coerceAtLeast(0))
        timelineController.updatePresentedLocation(slideId, sceneIdx, beat)
        // The stage's own slide jump (the one ⌘→ uses), not a seek to the slide's start time: that
        // time is also the end of the previous slide, and resolves to its last build. The
        // stage-to-timeline sync then moves the playhead to the slide.
        animatic.jumpTo(Storyboard.Index(sceneIdx, beat))
    }
    jump.finish(request)
}

private fun playingSlideCount(timelineController: DocumentTimelineController): Int =
    timelineController.store.document.slides.count { !it.skipped }
