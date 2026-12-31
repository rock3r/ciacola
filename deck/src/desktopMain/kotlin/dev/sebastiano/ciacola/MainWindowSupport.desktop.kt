@file:OptIn(org.jetbrains.jewel.foundation.ExperimentalJewelApi::class)

package dev.sebastiano.ciacola

import dev.sebastiano.ciacola.ui.shortcut.LocalStudioFocusRegionTracker
import dev.sebastiano.ciacola.core.logging.StartupTrace
import dev.sebastiano.ciacola.core.logging.StartupTrace.markFirstDraw
import dev.sebastiano.ciacola.review.LocalReviewAgentRequester
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.ApplicationScope
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.DesktopEasel
import dev.bnorm.storyboard.easel.DesktopExportActions
import dev.bnorm.storyboard.easel.EaselWindow
import dev.bnorm.storyboard.easel.overview.LocalOverviewChromeStyle
import dev.bnorm.storyboard.plus
import dev.sebastiano.ciacola.theme.DeckTheme
import dev.sebastiano.ciacola.theme.DeckEaselTheme
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.holdDurationForState
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.inspector.LocalStageDragPreview
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.LocalStageInteractiveRegistry
import dev.sebastiano.ciacola.inspector.StageDragPreview
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInteractiveRegistry
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentStageDirectEditOverlay
import dev.sebastiano.ciacola.inspector.insights.StudioInsightsController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintStageOverlay
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.sync.DeckErrorAgentHandoff
import dev.sebastiano.ciacola.inspector.sync.LocalDeckErrorAgentHandoff
import dev.sebastiano.ciacola.presenter.AwtDisplayRouter
import dev.sebastiano.ciacola.presenter.DisplayRoutingAdapter
import dev.sebastiano.ciacola.presenter.PresentScreenMemory
import dev.sebastiano.ciacola.presenter.PresenterController
import dev.sebastiano.ciacola.presenter.PresenterWindow
import dev.sebastiano.ciacola.presenter.rememberPresenterWindow
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.studio.DebugFrameTimeRecorder
import dev.sebastiano.ciacola.studio.DocumentSpeakerNotesMemo
import dev.sebastiano.ciacola.studio.ExportedDocumentFiles
import dev.sebastiano.ciacola.studio.OverviewSlideProviders
import dev.sebastiano.ciacola.studio.PlaybackAnimaticBox
import dev.sebastiano.ciacola.studio.StudioBottomDockTabs
import dev.sebastiano.ciacola.studio.StudioBottomIssuesDockBody
import dev.sebastiano.ciacola.studio.StudioBottomIssuesDockHeaderTrailing
import dev.sebastiano.ciacola.studio.StudioExportObserver
import dev.sebastiano.ciacola.studio.StudioMenus
import dev.sebastiano.ciacola.studio.RefreshPasteOnFocusAndMenu
import dev.sebastiano.ciacola.studio.stageMediaDrop
import dev.sebastiano.ciacola.studio.StudioMenuActions
import dev.sebastiano.ciacola.studio.StudioMenuWindows
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.studio.overviewSlideOperationValues
import dev.sebastiano.ciacola.studio.StudioUnifiedInspectorPane
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.rememberOverviewStoryboard
import dev.sebastiano.ciacola.studio.closeStudioAuthoringChrome
import dev.sebastiano.ciacola.studio.isLiveLoopPreviewActive
import dev.sebastiano.ciacola.studio.isTimelinePlayheadResting
import dev.sebastiano.ciacola.studio.loopTimelineScrubMillis
import dev.sebastiano.ciacola.studio.presenterWindowCommandBindings
import dev.sebastiano.ciacola.studio.rememberOverviewSlideProviders
import dev.sebastiano.ciacola.studio.rememberPlaybackTrackedLiveConfig
import dev.sebastiano.ciacola.studio.rememberStudioOverviewChromeStyle
import dev.sebastiano.ciacola.studio.saveSpeakerNote
import dev.sebastiano.ciacola.studio.selectLintIssueOnStage
import dev.sebastiano.ciacola.studio.studioCommandBindings
import dev.sebastiano.ciacola.studio.timelineLoopActivationOriginMillis
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.theme.LocalAmbientLoopsPaused
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineStageOverlay
import dev.sebastiano.ciacola.studio.StagePreviewOverlay
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import dev.sebastiano.ciacola.timeline.StopPlayOncePreviewOnInterrupt
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.CiacolaJewelWindow
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.PendingTextEdits
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioKeyPresses
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioCommandGate
import dev.sebastiano.ciacola.ui.shortcut.StudioShortcutRoot
import dev.sebastiano.ciacola.ui.shortcut.TrackWindowFocusForKeyPresses
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope

internal class MainRenderPipelines(
    val liveSession: RenderSession,
    val liveStoryboard: Storyboard,
    val overviewStoryboard: Storyboard,
    val overviewProviders: OverviewSlideProviders,
    val presenterCurrentStoryboard: Storyboard?,
    val presenterNextStoryboard: Storyboard?,
    val pdfExportStoryboardProvider: () -> Storyboard,
    val videoExportStoryboardProvider: () -> Storyboard,
    val videoHoldDurationForState: (Storyboard.Index) -> Duration,
    val windowMinimizedHolder: BooleanArray,
    val animaticBox: PlaybackAnimaticBox,
    /** The storyboard the presentation warm-up draws; composed only while its notice is up. */
    val warmUpStoryboard: @Composable () -> Storyboard,
)

@Composable
internal fun rememberDirectEditStageDecorator(
    store: DeckDocumentStore,
    elementController: DocumentElementInspectorController,
    timelineController: DocumentTimelineController,
    lintController: DocumentDeckLintController,
    studioWorkspace: StudioWorkspaceController,
    reviewStageCoordinator: ReviewStageCoordinator,
    keyboardController: DocumentKeyboardCaptureController,
    animaticRef: Array<Animatic?>,
    appScope: CoroutineScope,
): ContentDecorator = remember(
    elementController,
    timelineController,
    lintController,
    studioWorkspace,
    reviewStageCoordinator,
) {
    ContentDecorator { content ->
        val reviewOwnsClick = reviewStageCoordinator.inspectModeEnabled ||
            reviewStageCoordinator.pendingSelection != null ||
            reviewStageCoordinator.selectedPinCommentId != null
        val stageSpec = store.document.stage
        DocumentStageDirectEditOverlay(
            controller = elementController,
            enabled = studioWorkspace.isElementPickingEnabled && !reviewOwnsClick,
            keyboardCapturedProvider = { keyboardController.isCaptured },
            inlineEditBlockedProvider = { studioWorkspace.inlineEditBlockedProvider() },
            onRestoreStageFocus = { studioWorkspace.onRestoreStageFocus?.invoke() },
            // The Story window binds the stage keys itself (studioStageBindings).
            ownsStageKeys = false,
            modifier = Modifier.stageMediaDrop(studioWorkspace.media),
        ) {
            Box(modifier = Modifier.fillMaxSize().markFirstDraw(StartupTrace.STAGE_FIRST_FRAME)) {
                content()
                DocumentTimelineStageOverlay(
                    controller = timelineController,
                    enabled = studioWorkspace.isStudioOnStage,
                    stageSelectedNodeIds = elementController.selectedNodeIds,
                )
                DocumentDeckLintStageOverlay(
                    controller = lintController,
                    activeSlideId = timelineController.currentPresentedSlideId ?: elementController.activeSlideId,
                    activeBeatIndex = timelineController.currentPresentedBeatIndex,
                    isInspectionVisible = studioWorkspace.isLinterVisible,
                    stageFormatSize = IntSize(stageSpec.width, stageSpec.height),
                    onSelectIssue = { issue ->
                        selectLintIssueOnStage(issue, animaticRef[0], studioWorkspace, store.document, appScope)
                    },
                )
                // The effect or transition a picker hovers or just applied, played over the stage
                // without touching it.
                StagePreviewOverlay(
                    preview = timelineController.stagePreview,
                    document = store.document,
                    presentedSlideId = timelineController.currentPresentedSlideId,
                    presentedStep = timelineController.currentPresentedBeatIndex,
                    onFinished = { done -> if (timelineController.stagePreview == done) timelineController.stagePreview = null },
                )
                // A click, a scrub or a step elsewhere stops a play-once preview early.
                StopPlayOncePreviewOnInterrupt(timelineController)
            }
        }
    }
}

@Composable
internal fun rememberMainRenderPipelines(
    activeDeck: DeckEntry,
    store: DeckDocumentStore,
    currentDoc: DeckDocument,
    activeSpecimens: DeckSpecimenRegistry,
    resolvedThemeName: String,
    effectiveReducedMotion: Boolean,
    assetsRootDir: String?,
    deckFontsDir: String?,
    freeClockState: LongState,
    presenterVisible: Boolean,
    studioWorkspace: StudioWorkspaceController,
    elementController: DocumentElementInspectorController,
    timelineController: DocumentTimelineController,
    lintController: DocumentDeckLintController,
    insightsController: StudioInsightsController,
    keyboardController: DocumentKeyboardCaptureController,
    reviewStageCoordinator: ReviewStageCoordinator,
    directEditStageDecorator: ContentDecorator,
): MainRenderPipelines {
    // Isolated RenderSessions #1 (Live Stage) and #2a/#2b (Presenter Current & Next previews).
    // Keyed only on (store, activeDeck.id) so mid-drag tx.update frames never rebuild them.
    fun newPresentSession(): RenderSession = RenderSession.forPresent(
        store = store,
        freeClockMillis = { freeClockState.longValue },
        masterPlayheadMillis = {
            if (isLiveLoopPreviewActive(studioWorkspace.isStudioOnStage, timelineController)) {
                null
            } else if (studioWorkspace.isStudioOnStage || timelineController.hasActiveGesture) {
                timelineController.playheadMs.toLong()
            } else {
                null
            }
        },
        subCompositionScrubMillis = { loopTimelineScrubMillis(studioWorkspace.isStudioOnStage, timelineController, it) },
        loopActivationOriginMillis = { loopId, rawMs ->
            timelineLoopActivationOriginMillis(studioWorkspace.isStudioOnStage, timelineController, loopId, rawMs)
        },
        playheadResting = { isTimelinePlayheadResting(studioWorkspace.isStudioOnStage, timelineController) },
        playheadSlideTiming = { slideId ->
            timelineController.snapshot.playheadSlideTiming(slideId, timelineController.playheadMs)
        },
    )
    val liveSession = remember(store, activeDeck.id) { newPresentSession() }
    val presenterCurrentSession = remember(store, activeDeck.id, presenterVisible, liveSession) {
        if (presenterVisible) {
            newPresentSession().also {
                it.clipMirrorSource = liveSession
                it.playsHeldLoops = false
            }
        } else {
            null
        }
    }
    val presenterNextSession = remember(store, activeDeck.id, presenterVisible) {
        if (presenterVisible) newPresentSession().also { it.playsHeldLoops = false } else null
    }
    // Committed document snapshot for Overview so mid-drag tx.update frames never rebuild Overview thumbnails.
    var committedOverviewDoc by remember(activeDeck.id) { mutableStateOf(currentDoc) }
    LaunchedEffect(currentDoc, store.hasOpenTransaction) {
        if (!store.hasOpenTransaction) {
            committedOverviewDoc = currentDoc
        }
    }
    val committedOverviewSlides = remember(committedOverviewDoc) { committedOverviewDoc.slides.filterNot { it.skipped } }
    val overviewProviders = rememberOverviewSlideProviders(committedOverviewSlides, committedOverviewDoc.slides)
    // Isolated RenderSession #6 holder: Video Export (Video @ 60 fps).
    val videoExportSessionHolder = remember(activeDeck.id) { VideoExportSessionHolder() }

    val liveConfig = DocumentRenderConfig(
        themeName = resolvedThemeName,
        specimens = activeSpecimens,
        reducedMotion = effectiveReducedMotion,
        assetsRootDir = assetsRootDir,
        fontsDir = deckFontsDir,
        isEditMode = studioWorkspace.isStudioOnStage,
        clipScrubbing = studioWorkspace.mode == StudioMode.Present,
        keyboardController = keyboardController,
        onNodeClick = { _, nodeId -> if (studioWorkspace.isElementPickingEnabled) elementController.selectNode(nodeId) },
        onNodeDoubleClick = { _, nodeId -> if (studioWorkspace.isElementPickingEnabled) elementController.startInlineTextEdit(nodeId) },
        stageDecorator = reviewStageCoordinator.stageDecorator + directEditStageDecorator +
            DebugFrameTimeRecorder.stageDecorator,
    )

    val stillConfig = DocumentRenderConfig(
        themeName = resolvedThemeName,
        specimens = activeSpecimens,
        reducedMotion = effectiveReducedMotion,
        assetsRootDir = assetsRootDir,
        fontsDir = deckFontsDir,
        isEditMode = false,
        keyboardController = null,
        stageDecorator = ContentDecorator.None,
    )

    val windowMinimizedHolder = remember { booleanArrayOf(false) }
    val animaticBox = remember { PlaybackAnimaticBox() }
    val effectiveLiveConfig = rememberPlaybackTrackedLiveConfig(
        activeDeck.id, currentDoc, activeSpecimens, resolvedThemeName, studioWorkspace, timelineController,
        lintController, insightsController, liveConfig, liveSession, animaticBox, { windowMinimizedHolder[0] },
    )
    // A file that failed to load has no title of its own: the window keeps the deck's catalog title.
    val liveTitle = activeDeck.title.takeIf { currentDoc.title.isBlank() && currentDoc.id.isBlank() }
    val liveStoryboard = rememberDocumentStoryboard(session = liveSession, config = effectiveLiveConfig, title = liveTitle)
    // Isolated RenderSession #7: the presentation warm-up draws the live slides without any
    // authoring decorator, click handler or keyboard capture, and without the playback tracker.
    val warmUpConfig = liveConfig.copy(
        isEditMode = false,
        clipScrubbing = true,
        keyboardController = null,
        onNodeClick = null,
        onNodeDoubleClick = null,
        stageDecorator = ContentDecorator.None,
    )
    val warmUpStoryboard: @Composable () -> Storyboard = {
        val session = remember(store, activeDeck.id) {
            RenderSession.forPresent(store = store, freeClockMillis = { freeClockState.longValue })
        }
        rememberDocumentStoryboard(session = session, config = warmUpConfig)
    }
    // Isolated RenderSession #3: Overview thumbnails each receive their own Still RenderSession.
    val overviewStoryboard = rememberOverviewStoryboard(frozenDoc = committedOverviewDoc, config = stillConfig)
    // The presenter's small pictures stay sharp, so the show has the graphics card to itself.
    val presenterConfig = stillConfig.copy(liveMotionBlur = false)
    val presenterCurrentStoryboard = if (presenterVisible && presenterCurrentSession != null) {
        rememberDocumentStoryboard(session = presenterCurrentSession, config = presenterConfig)
    } else null
    val presenterNextStoryboard = if (presenterVisible && presenterNextSession != null) {
        rememberDocumentStoryboard(session = presenterNextSession, config = presenterConfig)
    } else null

    // Isolated RenderSession #5 (PDF Export, Still) & #6a/#6b (Video Export measurement vs render pass).
    val pdfExportStoryboardProvider: () -> Storyboard = remember(store, activeDeck, stillConfig) {
        { buildPdfExportStoryboard(store.document, stillConfig) }
    }
    val videoExportStoryboardProvider: () -> Storyboard = remember(store, activeDeck, stillConfig, videoExportSessionHolder) {
        { buildVideoExportStoryboard(store.document, stillConfig, videoExportSessionHolder) }
    }
    val videoHoldDurationForState = remember(videoExportSessionHolder, liveSession) {
        { index: Storyboard.Index ->
            holdDurationForState(videoExportSessionHolder.session ?: liveSession, defaultHoldMs = 400L)(index)
        }
    }

    return MainRenderPipelines(
        liveSession = liveSession,
        liveStoryboard = liveStoryboard,
        overviewStoryboard = overviewStoryboard,
        overviewProviders = overviewProviders,
        presenterCurrentStoryboard = presenterCurrentStoryboard,
        presenterNextStoryboard = presenterNextStoryboard,
        pdfExportStoryboardProvider = pdfExportStoryboardProvider,
        videoExportStoryboardProvider = videoExportStoryboardProvider,
        videoHoldDurationForState = videoHoldDurationForState,
        windowMinimizedHolder = windowMinimizedHolder,
        animaticBox = animaticBox,
        warmUpStoryboard = warmUpStoryboard,
    )
}

@Composable
internal fun rememberMainTimelineWindow(
    studioWorkspace: StudioWorkspaceController,
    timelineController: DocumentTimelineController,
    lintController: DocumentDeckLintController,
    currentPreset: DeckThemePreset,
    isAnyTextInputActive: () -> Boolean,
    reviewStageCoordinator: ReviewStageCoordinator,
    onGoToSlide: () -> Unit,
    animatic: Animatic,
    appScope: CoroutineScope,
    onSendToReview: (DocumentLintIssue, Boolean) -> Unit,
): DocumentTimelineWindow {
    val hoistedTrailingPane: @Composable () -> Unit = remember(studioWorkspace, animatic, appScope) {
        {
            StudioUnifiedInspectorPane(
                workspace = studioWorkspace,
                animatic = animatic,
                scope = appScope,
            )
        }
    }

    var timelineWindowHolder by remember { mutableStateOf<DocumentTimelineWindow?>(null) }
    // The tabs stay in the header band when the dock collapses (#152).
    val bottomDockTabs: @Composable () -> Unit = remember(studioWorkspace, lintController) { { StudioBottomDockTabs(studioWorkspace, lintController) } }
    val timelineWindow = rememberDocumentTimelineWindow(
        controller = timelineController,
        currentPresetProvider = { currentPreset },
        suppressShortcutsProvider = isAnyTextInputActive,
        onReturnFocusToStage = {
            runCatching { reviewStageCoordinator.stageFocusRequester.requestFocus() }
        },
        onGoToSlide = onGoToSlide,
        trailingPane = hoistedTrailingPane,
        // The deck switcher lives in the App Bar now, never in the timeline transport bar.
        leadingToolbarContent = null,
        // The detached timeline window binds Studio's commands at its own focus root.
        commandBindings = remember(studioWorkspace) { Modifier.studioCommandBindings(studioWorkspace) },
        // Studio opens in Edit mode: timeline docked under the stage, collapsed to the header band.
        initialDocked = true,
        initialExpanded = false,
        bottomDockHeaderLeading = bottomDockTabs,
        bottomDockHeaderTrailing = if (studioWorkspace.issuesDockOpen) {
            { StudioBottomIssuesDockHeaderTrailing(studioWorkspace) }
        } else {
            null
        },
        alternateBottomContent = if (studioWorkspace.issuesDockOpen) {
            { StudioBottomIssuesDockBody(studioWorkspace, animatic, appScope, onSendToReview = onSendToReview) }
        } else {
            null
        },
        showStudioChrome = studioWorkspace.isAppBarActive,
    )
    // This root reads the holder and the workspace's timeline window above, so it keeps them only
    // once the frame is applied: composition never writes state that it has read (#228).
    SideEffect {
        timelineWindowHolder = timelineWindow
        studioWorkspace.timelineWindow = timelineWindow
        // Focus that left the timeline for another control of the shell (the App Bar, the warm-up
        // notice, a banner) stays there: the recovery is only for focus that went nowhere.
        timelineWindow.suppressFocusRecoveryProvider = {
            isAnyTextInputActive() || studioWorkspace.chromeHasFocus || studioWorkspace.shellHasFocus
        }
    }
    return timelineWindow
}

/** The Presenter window, with Studio's keys, its text-input guard and Clean Show Mode wired to [studioWorkspace]. */
@Composable
internal fun rememberMainPresenterWindow(
    animatic: Animatic,
    store: DeckDocumentStore,
    activeDeck: DeckEntry,
    currentPreset: DeckThemePreset,
    studioWorkspace: StudioWorkspaceController,
    elementController: DocumentElementInspectorController,
    reviewStageCoordinator: ReviewStageCoordinator,
    keyboardController: DocumentKeyboardCaptureController,
    textInputTracker: AuthoringTextInputFocusTracker,
    timelineWindow: DocumentTimelineWindow,
    presenterWindowProvider: () -> PresenterWindow?,
    previewStoryboardProvider: (() -> Storyboard)?,
    nextPreviewStoryboardProvider: (() -> Storyboard)?,
    notesEditingBlockedProvider: () -> Boolean = { false },
    initialNotesFontSizeSp: Float = PresenterController.DEFAULT_NOTES_FONT_SP,
    onNotesFontSizeChanged: ((Float) -> Unit)? = null,
    presentScreenMemory: PresentScreenMemory? = null,
    displayRouter: DisplayRoutingAdapter = remember { AwtDisplayRouter() },
): PresenterWindow {
    val speakerNotesMemo = remember(store) { DocumentSpeakerNotesMemo() }
    // The window gets this document together with the animatic that plays it. Reading the store itself
    // would pair a reloaded deck with the old position for a moment, and show another slide's notes.
    val document = store.document
    val window = rememberPresenterWindow(
        animatic = animatic,
        speakerNotesProvider = { speakerNotesMemo.notesFor(document) },
        documentProvider = { document },
        openDeckProvider = { store },
        deckTitleProvider = { activeDeck.title },
        onSaveSpeakerNote = if (store.isReadOnly) null else { id, beat, note -> saveSpeakerNote(store, id, beat, note) },
        initialNotesFontSizeSp = initialNotesFontSizeSp,
        onNotesFontSizeChanged = onNotesFontSizeChanged,
        notesEditingBlockedProvider = notesEditingBlockedProvider,
        previewStoryboardProvider = previewStoryboardProvider,
        nextPreviewStoryboardProvider = nextPreviewStoryboardProvider,
        currentPresetProvider = { currentPreset },
        isStudioOpenProvider = { studioWorkspace.hasExpandedAuthoringTools },
        isStageAuthoringChromeOpenProvider = { studioWorkspace.isAnyAuthoringToolOpen },
        isInspectOpenProvider = { reviewStageCoordinator.inspectModeEnabled },
        openAuthoringToolsProvider = { studioWorkspace.openAuthoringToolLabels(reviewStageCoordinator.inspectModeEnabled) },
        onEnterCleanShowMode = {
            closeStudioAuthoringChrome(timelineWindow, elementController, reviewStageCoordinator)
            studioWorkspace.markPresentMode()
        },
        isShowRunningProvider = { studioWorkspace.mode == StudioMode.Present },
        onStartShow = {
            studioWorkspace.switchMode(StudioMode.Present) // As F5 does. It refuses a deck with no slide to show.
            studioWorkspace.mode == StudioMode.Present
        },
        isExternalTextInputActiveProvider = {
            textInputTracker.hasFocusedTextInput ||
                keyboardController.isCaptured ||
                elementController.textInputHasFocus ||
                elementController.inlineEditingNodeId != null ||
                reviewStageCoordinator.pendingSelection != null ||
                reviewStageCoordinator.selectedPinCommentId != null ||
                presenterWindowProvider()?.controller?.notesEditorTakesKeys == true
        },
        onRestoreStageFocus = { runCatching { reviewStageCoordinator.stageFocusRequester.requestFocus() }.isSuccess },
        commandBindings = remember(studioWorkspace) { Modifier.presenterWindowCommandBindings(studioWorkspace) },
        presentScreenMemory = presentScreenMemory,
        displayRouter = displayRouter,
    )
    // An edit in Studio can renumber the Build Steps, so a draft typed in this window is saved before it.
    DisposableEffect(window.controller, studioWorkspace.pendingTextEdits) {
        val controller = window.controller
        val unregister = studioWorkspace.pendingTextEdits.register(flush = { controller.commitChangedEditingNotes() })
        onDispose { unregister() }
    }
    SaveRefusedNotesEffect(store, studioWorkspace.pendingTextEdits, window.controller)
    return window
}

/**
 * Saves the speaker notes that [store] refused, as soon as it takes edits again: after the drag that was open,
 * or when a read-only deck can be edited again. It tries once for each change of the deck, not in a loop.
 */
@Composable
internal fun SaveRefusedNotesEffect(store: DeckDocumentStore, typing: PendingTextEdits, presenter: PresenterController?) {
    DisposableEffect(store, typing) { onDispose { typing.dropRefused() } }
    if (!typing.hasRefused && presenter?.hasRefusedNotes != true) return
    // The presenter gets its document and its save callback with the frame that this effect follows.
    val document = store.document
    val takesEdits = !store.isReadOnly && !store.hasOpenTransaction && presenter?.isNotesReadOnly != true
    LaunchedEffect(store, document, takesEdits) {
        if (!takesEdits) return@LaunchedEffect
        typing.saveRefused()
        presenter?.saveRefusedNotes()
    }
}

@Composable
internal fun ApplicationScope.MainDesktopEaselHost(
    animatic: Animatic,
    decoratedWindows: List<EaselWindow>,
    onCloseRequest: () -> Unit,
    renderPipelines: MainRenderPipelines,
    studioWorkspace: StudioWorkspaceController,
    studioCommands: StudioMenuActions,
    menuWindows: StudioMenuWindows,
    isDarkTheme: Boolean,
    ambientLoopsPaused: Boolean,
    textInputTracker: AuthoringTextInputFocusTracker,
    stageDragPreview: StageDragPreview,
    stageInspectionRegistry: StageInspectionRegistry,
    stageInteractiveRegistry: StageInteractiveRegistry,
    overviewProviders: OverviewSlideProviders,
    hostTheme: DeckTheme,
    onRegisterExportActions: (DesktopExportActions) -> Unit,
    deckErrorAgentHandoff: DeckErrorAgentHandoff,
) {
    StudioWindowsHost(
        studioWorkspace = studioWorkspace,
        isDarkTheme = isDarkTheme,
        ambientLoopsPaused = ambientLoopsPaused,
        textInputTracker = textInputTracker,
        stageDragPreview = stageDragPreview,
        stageInspectionRegistry = stageInspectionRegistry,
        stageInteractiveRegistry = stageInteractiveRegistry,
        overviewProviders = overviewProviders,
        hostTheme = hostTheme,
        deckErrorAgentHandoff = deckErrorAgentHandoff,
    ) {
        val windowMinimizedHolder = renderPipelines.windowMinimizedHolder
        val exportedFiles = remember(studioWorkspace) {
            ExportedDocumentFiles(StudioExportObserver(studioWorkspace)) { studioWorkspace.syncController?.documentCopy }
        }
        val pdfProvider = renderPipelines.pdfExportStoryboardProvider
        val videoProvider = renderPipelines.videoExportStoryboardProvider
        DesktopEasel(
            animatic = animatic,
            windows = decoratedWindows,
            onCloseRequest = onCloseRequest,
            overviewStoryboard = renderPipelines.overviewStoryboard,
            overview = studioWorkspace.overview,
            pdfExportStoryboardProvider = remember(exportedFiles, pdfProvider) { exportedFiles.keptFor(pdfProvider) },
            videoExportStoryboardProvider = remember(exportedFiles, videoProvider) { exportedFiles.keptFor(videoProvider) },
            holdDurationForState = renderPipelines.videoHoldDurationForState,
            onRegisterExportActions = onRegisterExportActions,
            exportObserver = exportedFiles,
            isShownToAudience = studioWorkspace.stageShownToAudienceProvider,
            menuBar = { easel ->
                val sections = remember(menuWindows, easel) { menuWindows.sections(easel) }
                StudioMenus(studioWorkspace, studioCommands, sections)
            },
            fullscreenShortcut = studioWorkspace.keymap.keyShortcut(StudioActions.Fullscreen),
            runFullscreen = { toggle -> studioWorkspace.runCommand(StudioActions.Fullscreen, StudioCommandGate.Origin.Menu, toggle) },
            windowHost = { onClose, state, title, content ->
                SideEffect { windowMinimizedHolder[0] = state.isMinimized }
                // One shortcut host per window: every key goes through the keymap (#329).
                val shortcutHost = rememberStudioShortcutHost(studioWorkspace.keymap)
                CiacolaJewelWindow(
                    onCloseRequest = onClose,
                    state = state,
                    title = title,
                ) {
                    MarkWindowShown(window)
                    RefreshPasteOnFocusAndMenu(window, studioWorkspace.media)
                    StudioShortcutRoot(shortcutHost) { content() }
                }
            },
        )
    }
}

/**
 * What every Studio window needs from above it: the held-key tracker, the values that the windows
 * share, and the Studio theme. The app and the QA Studio application both put all their windows in
 * [content], so a value added here reaches both.
 */
@Composable
internal fun StudioWindowsHost(
    studioWorkspace: StudioWorkspaceController,
    isDarkTheme: Boolean,
    ambientLoopsPaused: Boolean,
    textInputTracker: AuthoringTextInputFocusTracker,
    stageDragPreview: StageDragPreview,
    stageInspectionRegistry: StageInspectionRegistry,
    stageInteractiveRegistry: StageInteractiveRegistry,
    overviewProviders: OverviewSlideProviders,
    hostTheme: DeckTheme,
    deckErrorAgentHandoff: DeckErrorAgentHandoff,
    content: @Composable () -> Unit,
) {
    TrackWindowFocusForKeyPresses(studioWorkspace.keyPresses)
    CompositionLocalProvider(
        // One for all windows: a key held in one window can repeat in another.
        LocalStudioKeyPresses provides studioWorkspace.keyPresses,
        LocalAmbientLoopsPaused provides ambientLoopsPaused,
        LocalAuthoringTextInputTracker provides textInputTracker,
        // The Story window's focus regions, for the playhead keys' scope (the detached timeline has its own).
        LocalStudioFocusRegionTracker provides studioWorkspace.focusRegions,
        // Fields holding typed text register here, so leaving the deck flushes them first.
        LocalPendingTextEdits provides studioWorkspace.pendingTextEdits,
        LocalStageDragPreview provides stageDragPreview,
        LocalStageInspectionRegistry provides stageInspectionRegistry,
        LocalStageInteractiveRegistry provides stageInteractiveRegistry,
        // Every Studio window (the story stage, the detached timeline) reaches "Ask Agent…" here.
        LocalReviewAgentRequester provides studioWorkspace.reviewAgentRequester,
        // The invalid-deck Details popup sends its error report to a listening agent from here.
        LocalDeckErrorAgentHandoff provides deckErrorAgentHandoff,
        *overviewProviders.localValues(),
        *studioWorkspace.overviewSlideOperationValues(),
    ) {
        StudioHostTheme(isDark = isDarkTheme, hostTheme = hostTheme, content = content)
    }
}

/**
 * The Studio's theme: Jewel for all of its chrome, and [hostTheme] only for what the Storyboard
 * Easel draws (the stage pasteboard, the overview and the default slide text style), which Jewel
 * never reads. The deck's text selection colours stay on the deck surfaces: the document stage
 * applies them itself, so Studio text fields select with Jewel's colours (#217).
 */
@Composable
internal fun StudioHostTheme(
    isDark: Boolean,
    hostTheme: DeckTheme,
    content: @Composable () -> Unit,
) {
    CiacolaJewelTheme(isDark = isDark) {
        CompositionLocalProvider(LocalOverviewChromeStyle provides rememberStudioOverviewChromeStyle()) {
            DeckEaselTheme(hostTheme, content)
        }
    }
}

/**
 * The window instance that the last applied composition used. Set [current] from a `SideEffect`.
 * When a `remember` key change builds a new window, [carryVisibilityTo] opens it if the one it
 * replaces was open. It writes only the new window's own state, so composition never writes state
 * that it has already read (#228).
 */
internal class CommittedWindowRef<W : EaselWindow> {
    var current: W? = null

    fun carryVisibilityTo(next: W) {
        val previous = current
        if (previous != null && previous !== next) next.visible = previous.visible
    }
}

/** Marks [StartupTrace.WINDOW_SHOWN] once the first Studio window is on screen. */
@Composable
private fun MarkWindowShown(window: java.awt.Window) {
    DisposableEffect(window) {
        val listener = object : java.awt.event.ComponentAdapter() {
            override fun componentShown(e: java.awt.event.ComponentEvent) = StartupTrace.mark(StartupTrace.WINDOW_SHOWN)
        }
        window.addComponentListener(listener)
        if (window.isShowing) StartupTrace.mark(StartupTrace.WINDOW_SHOWN)
        onDispose { window.removeComponentListener(listener) }
    }
}
