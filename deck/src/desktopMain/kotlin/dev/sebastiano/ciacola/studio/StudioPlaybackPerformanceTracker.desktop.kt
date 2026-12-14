package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalWindowInfo
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.plus
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.LocalDeckClock
import dev.sebastiano.ciacola.document.LocalDeckClockProvider
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreStore
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.inspector.insights.StudioInsightsController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckPlaybackInsights
import dev.sebastiano.ciacola.inspector.lint.PlayableClipProbe
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.lint.PlaybackFrameBudgetSampler
import dev.sebastiano.ciacola.inspector.lint.PlaybackFrameBudgetThresholds
import dev.sebastiano.ciacola.theme.LocalAmbientLoopsPaused
import dev.sebastiano.ciacola.theme.LocalReducedMotion
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import kotlinx.coroutines.isActive

/**
 * Coordinates silent runtime frame-budget sampling during active motion windows inside Present
 * mode and Studio mechanical playback, publishing `FRAME_BUDGET_DROP` (`LintSeverity.Insight`)
 * findings strictly when presenting exits or mechanical playback stops.
 *
 * Recording happens inside the stage draw modifier (measuring real produced-frame intervals and
 * synchronous draw work duration, gated on active motion windows, window focus, and non-minimized
 * state) so static `0 Hz` idle slides and unfocused/minimized windows never trigger false drops,
 * and zero HUDs, badges, or lint list mutations are emitted while presenting.
 */
@Stable
class StudioPlaybackPerformanceTracker(
    thresholds: PlaybackFrameBudgetThresholds = PlaybackFrameBudgetThresholds(),
    private val nanoTimeProvider: () -> Long = { System.nanoTime() },
    logWarn: ((String) -> Unit)? = null,
) {
    private val sampler = PlaybackFrameBudgetSampler(thresholds)

    /** App-log frame-budget warnings: on whenever a session is active, whatever the Insights level. */
    internal val logWatcher = if (logWarn != null) {
        FrameBudgetLogWatcher(thresholds) { line -> logWarn(line()) }
    } else {
        FrameBudgetLogWatcher(thresholds)
    }
    private var lastSessionActive: Boolean = false
    private var lastDeckId: String? = null
    private var stageWidthPx: Int = 0
    private var stageHeightPx: Int = 0

    internal var currentInsightsEnabled: Boolean = true
    internal var currentDocument: DeckDocument? = null
    internal var currentSpecimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty
    internal var currentThemeName: String? = null
    internal var currentIgnoreStore: InsightsIgnoreStore? = null

    /**
     * Findings evaluated when a session ended but not yet merged into the lint controller, because
     * Present mode or the lint pause had not lifted yet. Later findings for the same issue id win.
     */
    internal var pendingPublish: List<DocumentLintIssue> by mutableStateOf(emptyList())

    internal fun queueForPublish(issues: List<DocumentLintIssue>) {
        if (issues.isEmpty()) return
        pendingPublish = (pendingPublish + issues).associateBy { it.id }.values.toList()
    }

    /** Updates stage viewport dimensions so resizes trigger clean warmup skipping. */
    fun updateStageSize(widthPx: Int, heightPx: Int) {
        stageWidthPx = widthPx
        stageHeightPx = heightPx
    }

    /**
     * Records a produced stage frame observation during a live recording session.
     *
     * When [sessionActive] is `false` (neither presenting nor mechanically playing timeline),
     * no samples are buffered.
     */
    fun onStageFrameDrawn(
        sessionActive: Boolean,
        slideId: String?,
        beatIndex: Int,
        drawWorkNanos: Long,
        isMotionActive: Boolean,
        isWindowFocused: Boolean,
        isWindowMinimized: Boolean,
        isScrubSettling: Boolean,
        timestampNanos: Long = nanoTimeProvider(),
    ) {
        if (!sessionActive || !currentInsightsEnabled || slideId.isNullOrBlank()) {
            sampler.endMotionSegment()
            return
        }
        sampler.recordFrame(
            slideId = slideId,
            beatIndex = beatIndex,
            frameTimestampNanos = timestampNanos,
            renderWorkNanos = drawWorkNanos,
            isMotionActive = isMotionActive,
            isWindowFocused = isWindowFocused,
            isWindowMinimized = isWindowMinimized,
            isScrubSettling = isScrubSettling,
            stageWidthPx = stageWidthPx,
            stageHeightPx = stageHeightPx,
            evaluateIntervalCadence = true,
        )
    }

    /**
     * Synchronizes active recording state (Present mode or mechanical timeline playback) and
     * flushes collected hotspots as [DocumentLintIssue] insights when transitioning from active to
     * idle, or discards buffered samples on deck switch or Insights deactivation.
     */
    fun syncSessionState(
        deckId: String,
        sessionActive: Boolean,
        insightsEnabled: Boolean,
        onPublishIssues: (List<DocumentLintIssue>) -> Unit,
    ) {
        currentInsightsEnabled = insightsEnabled
        if (!sessionActive || (lastDeckId != null && lastDeckId != deckId)) {
            logWatcher.flush()
        }
        if (lastDeckId != null && lastDeckId != deckId) {
            sampler.resetAll()
            pendingPublish = emptyList()
            lastSessionActive = false
        }
        lastDeckId = deckId

        if (!insightsEnabled) {
            sampler.resetAll()
            pendingPublish = emptyList()
            lastSessionActive = false
            return
        }

        if (lastSessionActive && !sessionActive) {
            sampler.endMotionSegment()
            val issues = evaluatePendingIssues()
            sampler.resetAll()
            if (issues.isNotEmpty()) {
                onPublishIssues(issues)
            }
        }
        lastSessionActive = sessionActive
    }

    /** Evaluates pending buffered samples without resetting accumulated buckets (for tests). */
    internal fun evaluatePendingIssues(): List<DocumentLintIssue> {
        val doc = currentDocument ?: return emptyList()
        val hotspots = sampler.evaluateHotspots()
        if (hotspots.isEmpty()) return emptyList()
        return DocumentDeckPlaybackInsights.buildIssues(
            document = doc,
            hotspots = hotspots,
            specimens = currentSpecimens,
            themeName = currentThemeName,
            ignoreStore = currentIgnoreStore,
        )
    }

    /** Creates a stage [ContentDecorator] that observes drawn stage frames silently. */
    fun stageDecorator(
        session: RenderSession,
        animatic: Animatic,
        specimens: DeckSpecimenRegistry,
        sessionActiveProvider: () -> Boolean,
        isTimelinePlayingProvider: () -> Boolean,
        isWindowMinimizedProvider: () -> Boolean = { false },
        isPlayableClip: PlayableClipProbe = PlayableClipProbe { _, _, _ -> null },
    ): ContentDecorator = ContentDecorator { content ->
        val structuralClock = LocalDeckClock.current
        val clockProvider = LocalDeckClockProvider.current
        val reducedMotion = LocalReducedMotion.current
        val ambientLoopsPaused = LocalAmbientLoopsPaused.current
        val isWindowFocused = LocalWindowInfo.current.isWindowFocused
        val sessionActiveState = rememberUpdatedState(sessionActiveProvider())
        val timelinePlayingState = rememberUpdatedState(isTimelinePlayingProvider())
        val minimizedState = rememberUpdatedState(isWindowMinimizedProvider())
        val specimensState = rememberUpdatedState(specimens)

        // The stage content sits in its own graphics layers, so a looping specimen, live particles
        // or a playing clip on a resting beat redraws without re-running this modifier. While such
        // a beat is on stage during a recording session, tick a frame-time state that the draw
        // block reads so every produced frame is observed. Resting beats without continuous motion
        // never start the ticker, so idle slides stay at 0 Hz.
        val frameTick = remember { mutableLongStateOf(0L) }
        val restingLoopCandidate = sessionActiveState.value &&
            structuralClock?.isActive != true &&
            DocumentDeckPlaybackInsights.activeLocationForSegment(structuralClock?.segment, 1f)?.let { loc ->
                session.document.slides.firstOrNull { it.id == loc.slideId }?.let { slide ->
                    DocumentDeckPlaybackInsights.hasContinuousMotionAtBeat(
                        slide = slide,
                        beatIndex = loc.beatIndex,
                        specimens = specimens,
                        reducedMotion = reducedMotion,
                        ambientLoopsPaused = ambientLoopsPaused,
                        isPlayableClip = isPlayableClip,
                    )
                }
            } == true
        LaunchedEffect(restingLoopCandidate) {
            if (restingLoopCandidate) {
                while (isActive) {
                    withFrameNanos { frameTick.longValue = it }
                }
            }
        }

        androidx.compose.foundation.layout.Box(
            modifier = Modifier.drawWithContent {
                // Read so the ticker above invalidates this draw block once per produced frame.
                frameTick.longValue
                val clock = clockProvider?.invoke() ?: structuralClock
                val activeRecording = sessionActiveState.value
                if (!activeRecording) {
                    drawContent()
                    return@drawWithContent
                }

                val doc = session.document
                val clockSeg = clock?.segment
                val beatLoc = DocumentDeckPlaybackInsights.activeLocationForSegment(
                    segment = clockSeg,
                    progress = clock?.progress() ?: 0f,
                    lastBeatOf = DocumentDeckPlaybackInsights.lastBeatIn(doc),
                )
                val slide = beatLoc?.let { loc -> doc.slides.firstOrNull { it.id == loc.slideId } }
                val hasTransitionOrSweep = (clock?.isActive == true && (clock.effMs > 0f)) || timelinePlayingState.value
                val hasContinuousLoop = if (slide != null) {
                    DocumentDeckPlaybackInsights.hasContinuousMotionAtBeat(
                        slide = slide,
                        beatIndex = beatLoc.beatIndex,
                        specimens = specimensState.value,
                        session = session,
                        reducedMotion = reducedMotion,
                        ambientLoopsPaused = ambientLoopsPaused,
                        isPlayableClip = isPlayableClip,
                    )
                } else {
                    false
                }
                val isMotionActive = hasTransitionOrSweep || hasContinuousLoop

                updateStageSize(size.width.toInt(), size.height.toInt())
                val t0 = nanoTimeProvider()
                drawContent()
                val t1 = nanoTimeProvider()
                onStageFrameDrawn(
                    sessionActive = true,
                    slideId = beatLoc?.slideId,
                    beatIndex = beatLoc?.beatIndex ?: 0,
                    drawWorkNanos = (t1 - t0).coerceAtLeast(0L),
                    isMotionActive = isMotionActive,
                    isWindowFocused = isWindowFocused,
                    isWindowMinimized = minimizedState.value,
                    isScrubSettling = animatic.scrubSettling,
                    timestampNanos = t1,
                )
                logWatcher.onFrame(
                    slideId = beatLoc?.slideId,
                    beatIndex = beatLoc?.beatIndex ?: 0,
                    timestampNanos = t1,
                    drawWorkNanos = (t1 - t0).coerceAtLeast(0L),
                    isMotionActive = isMotionActive,
                    isWindowFocused = isWindowFocused,
                    isWindowMinimized = minimizedState.value,
                    isScrubSettling = animatic.scrubSettling,
                    stageWidthPx = size.width.toInt(),
                    stageHeightPx = size.height.toInt(),
                )
            },
        ) {
            content()
        }
    }
}

/**
 * Remembers and binds a [StudioPlaybackPerformanceTracker] to [workspace], [timelineController],
 * [lintController], and [insightsController], flushing accumulated runtime hotspot findings silently
 * when Present mode exits or Studio mechanical playback completes.
 */
@Composable
fun rememberStudioPlaybackPerformanceTracker(
    deckId: String,
    document: DeckDocument,
    specimens: DeckSpecimenRegistry,
    themeName: String?,
    workspace: StudioWorkspaceController,
    timelineController: DocumentTimelineController,
    lintController: DocumentDeckLintController,
    insightsController: StudioInsightsController?,
): StudioPlaybackPerformanceTracker {
    val tracker = remember { StudioPlaybackPerformanceTracker() }
    val insightsEnabled = (insightsController?.config?.level ?: InsightsLevel.Structure) != InsightsLevel.Off &&
        lintController.includeStructuralInsights
    val isPresenting = workspace.isAudiencePresenting
    val isMechanicalPlayback = timelineController.isPlaying || timelineController.isSweepingTimeline
    val sessionActive = isPresenting || isMechanicalPlayback

    tracker.currentDocument = document
    tracker.currentSpecimens = specimens
    tracker.currentThemeName = themeName
    // No hide rules here: the lint controller keeps hidden findings so Show Hidden can list them.
    tracker.currentIgnoreStore = null
    tracker.currentInsightsEnabled = insightsEnabled

    LaunchedEffect(deckId, sessionActive, insightsEnabled) {
        tracker.syncSessionState(
            deckId = deckId,
            sessionActive = sessionActive,
            insightsEnabled = insightsEnabled,
            // Exiting Present mode ends the session before the lint pause lifts, so findings are
            // queued and merged by the effect below once publishing is allowed.
            onPublishIssues = tracker::queueForPublish,
        )
    }

    val canPublish = !workspace.isAudiencePresenting && !lintController.isPaused
    val pending = tracker.pendingPublish
    LaunchedEffect(canPublish, pending) {
        if (canPublish && pending.isNotEmpty()) {
            tracker.pendingPublish = emptyList()
            lintController.mergePlaybackPerformanceInsights(pending)
        }
    }

    DisposableEffect(tracker) {
        onDispose {
            tracker.syncSessionState(
                deckId = deckId,
                sessionActive = false,
                insightsEnabled = insightsEnabled,
                onPublishIssues = {},
            )
        }
    }
    return tracker
}

/**
 * Holder bridging the live [Animatic] created below `liveStoryboard` into its stage decorator. Studio's
 * root sets it once each frame is applied (#228); it is snapshot state, so the decorator follows.
 */
@Stable
class PlaybackAnimaticBox {
    var animatic: Animatic? by mutableStateOf(null, referentialEqualityPolicy())
}

/**
 * Wraps [baseConfig]'s `stageDecorator` with silent frame-budget observation tied to [workspace],
 * [timelineController], and [isWindowMinimizedProvider].
 */
@Composable
fun rememberPlaybackDecoratedConfig(
    tracker: StudioPlaybackPerformanceTracker,
    baseConfig: DocumentRenderConfig,
    session: RenderSession,
    specimens: DeckSpecimenRegistry,
    workspace: StudioWorkspaceController,
    timelineController: DocumentTimelineController,
    animaticBox: PlaybackAnimaticBox,
    isWindowMinimizedProvider: () -> Boolean,
): DocumentRenderConfig {
    val assetsRootDir = baseConfig.assetsRootDir
    val decorator = remember(tracker, session, specimens, workspace, timelineController, animaticBox, assetsRootDir) {
        val isPlayableClip = DocumentDeckPlaybackInsights.playableClipProbe(session.document.id, assetsRootDir, session)
        ContentDecorator { content ->
            val currentAnimatic = animaticBox.animatic
            if (currentAnimatic != null) {
                tracker.stageDecorator(
                    session = session,
                    animatic = currentAnimatic,
                    specimens = specimens,
                    sessionActiveProvider = {
                        workspace.isAudiencePresenting ||
                            timelineController.isPlaying ||
                            timelineController.isSweepingTimeline
                    },
                    isTimelinePlayingProvider = {
                        timelineController.isPlaying || timelineController.isSweepingTimeline
                    },
                    isWindowMinimizedProvider = isWindowMinimizedProvider,
                    isPlayableClip = isPlayableClip,
                ).decorate(content)
            } else {
                content()
            }
        }
    }
    return baseConfig.copy(stageDecorator = decorator + baseConfig.stageDecorator)
}

/**
 * Combines [rememberStudioPlaybackPerformanceTracker] and [rememberPlaybackDecoratedConfig]
 * into a single concise binding call for `Main.kt`.
 */
@Composable
fun rememberPlaybackTrackedLiveConfig(
    deckId: String,
    document: DeckDocument,
    specimens: DeckSpecimenRegistry,
    themeName: String?,
    workspace: StudioWorkspaceController,
    timelineController: DocumentTimelineController,
    lintController: DocumentDeckLintController,
    insightsController: StudioInsightsController?,
    baseConfig: DocumentRenderConfig,
    session: RenderSession,
    animaticBox: PlaybackAnimaticBox,
    isWindowMinimizedProvider: () -> Boolean,
): DocumentRenderConfig {
    val tracker = rememberStudioPlaybackPerformanceTracker(
        deckId = deckId,
        document = document,
        specimens = specimens,
        themeName = themeName,
        workspace = workspace,
        timelineController = timelineController,
        lintController = lintController,
        insightsController = insightsController,
    )
    return rememberPlaybackDecoratedConfig(
        tracker = tracker,
        baseConfig = baseConfig,
        session = session,
        specimens = specimens,
        workspace = workspace,
        timelineController = timelineController,
        animaticBox = animaticBox,
        isWindowMinimizedProvider = isWindowMinimizedProvider,
    )
}
