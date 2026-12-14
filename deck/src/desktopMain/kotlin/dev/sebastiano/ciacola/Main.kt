package dev.sebastiano.ciacola

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.LocalWindowExceptionHandlerFactory
import androidx.compose.ui.window.application
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.DesktopExportActions
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.bnorm.storyboard.easel.resolveStoryboardWorkspaceRoot
import dev.sebastiano.ciacola.core.logging.CiacolaLogging
import dev.sebastiano.ciacola.core.logging.LoggingWindowExceptionHandlerFactory
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.DECKS_DIR_SYSTEM_PROPERTY
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.resolveInsightsIgnoreStore
import dev.sebastiano.ciacola.document.DeckDisplayNames
import dev.sebastiano.ciacola.document.HotReloadCompositionRecovery
import dev.sebastiano.ciacola.document.SpecimenCodeReloads
import dev.sebastiano.ciacola.document.render.AutoAdvanceEffect
import dev.sebastiano.ciacola.document.render.DefaultMagicTextV2Renderer
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import dev.sebastiano.ciacola.document.render.resolveActiveThemeSpec
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.inspector.StageDragPreview
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInteractiveRegistry
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.design.rememberDocumentThemeInspectorWindow
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintWindow
import dev.sebastiano.ciacola.inspector.element.saveInlineTextEdit
import dev.sebastiano.ciacola.inspector.element.saveOpenTextEdits
import dev.sebastiano.ciacola.inspector.lint.rememberDocumentDeckLintWindow
import dev.sebastiano.ciacola.inspector.sync.CloseGuardState
import dev.sebastiano.ciacola.inspector.sync.DocumentSyncController
import dev.sebastiano.ciacola.presenter.PresenterWindow
import dev.sebastiano.ciacola.presenter.rememberPresenterWindow
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.SlideReviewWindow
import dev.sebastiano.ciacola.review.rememberReviewStageCoordinator
import dev.sebastiano.ciacola.review.rememberSlideReviewWindow
import dev.sebastiano.ciacola.studio.ActiveDeckFileSyncEffect
import dev.sebastiano.ciacola.studio.CiacolaVisualSmokeWindow
import dev.sebastiano.ciacola.studio.DebugFrameTimeRecorderEffect
import dev.sebastiano.ciacola.studio.DeckSessionNavigationEffect
import dev.sebastiano.ciacola.studio.DeckSwitchProbeEffect
import dev.sebastiano.ciacola.studio.showDeckOpenFailed
import dev.sebastiano.ciacola.studio.studioCommandBindings
import dev.sebastiano.ciacola.studio.stepSlides
import dev.sebastiano.ciacola.studio.studioStageBindings
import dev.sebastiano.ciacola.studio.DeckSwitchTimer
import dev.sebastiano.ciacola.studio.DeckSwitcherDropdown
import dev.sebastiano.ciacola.studio.DocumentSpeakerNotesMemo
import dev.sebastiano.ciacola.studio.HotReloadSpecimensSyncEffect
import dev.sebastiano.ciacola.studio.StudioAppBarHost
import dev.sebastiano.ciacola.studio.HotReloadCompositionWatchdog
import dev.sebastiano.ciacola.studio.HotReloadProblemWindow
import dev.sebastiano.ciacola.studio.HotReloadStatusIndicator
import dev.sebastiano.ciacola.studio.StudioHotReload
import dev.sebastiano.ciacola.studio.rememberHotReloadProblemWindow
import dev.sebastiano.ciacola.studio.StudioIssuesDock
import dev.sebastiano.ciacola.studio.StudioMenuActions
import dev.sebastiano.ciacola.studio.StudioThemeSheet
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.StudioWorkspaceSyncEffects
import dev.sebastiano.ciacola.studio.TimelineAnimaticSyncEffects
import dev.sebastiano.ciacola.studio.awaitNextDrawnFrame
import dev.sebastiano.ciacola.studio.bindLintWindowInsights
import dev.sebastiano.ciacola.studio.clearDesktopQuitHandler
import dev.sebastiano.ciacola.studio.createDebouncedNotesFontSizeSaver
import dev.sebastiano.ciacola.studio.externalDeckEntryFor
import dev.sebastiano.ciacola.studio.flushOutgoingBeforeSwap
import dev.sebastiano.ciacola.studio.formatStudioBreadcrumb
import dev.sebastiano.ciacola.studio.installDesktopQuitHandler
import dev.sebastiano.ciacola.studio.isLiveLoopPreviewActive
import dev.sebastiano.ciacola.studio.loadPersistedInspectorWidthDp
import dev.sebastiano.ciacola.studio.loadPersistedSpeakerNotesSplitFraction
import dev.sebastiano.ciacola.studio.loadPersistedPresenterNotesFontSizeSp
import dev.sebastiano.ciacola.studio.mergeDiscoveredAndExternalDecks
import dev.sebastiano.ciacola.studio.openRecoveryCopyIntoStore
import dev.sebastiano.ciacola.studio.persistActiveDeckId
import dev.sebastiano.ciacola.studio.persistSelectedThemeForDeck
import dev.sebastiano.ciacola.studio.requestCurrentSlideImageExport
import dev.sebastiano.ciacola.studio.pickCodeSchemeFile
import dev.sebastiano.ciacola.studio.pickDeckFileForCopyThemes
import dev.sebastiano.ciacola.studio.pickDeckJsonFile
import dev.sebastiano.ciacola.studio.preOpenDeckSession
import dev.sebastiano.ciacola.studio.prepareToLeaveDeck
import dev.sebastiano.ciacola.studio.presentedDocumentSlideIndex
import dev.sebastiano.ciacola.studio.presentedLocation
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.ciacola.studio.PresentedLocationScope
import dev.sebastiano.ciacola.studio.rememberDeckMenuWindow
import dev.sebastiano.ciacola.studio.ReviewQueueDeckErrorAgentHandoff
import dev.sebastiano.ciacola.studio.rememberDocumentSyncGateWindow
import dev.sebastiano.ciacola.studio.rememberFreeLoopClock
import dev.sebastiano.ciacola.studio.rememberFreeLoopClockDecorator
import dev.sebastiano.ciacola.studio.rememberFreeLoopClockWindow
import dev.sebastiano.ciacola.studio.StudioMenuWindows
import dev.sebastiano.ciacola.studio.rememberStudioShellWindow
import dev.sebastiano.ciacola.studio.warmup.loadPresentationWarmUpEnabled
import dev.sebastiano.ciacola.studio.warmup.persistPresentationWarmUpEnabled
import dev.sebastiano.ciacola.studio.warmup.presentationWarmUpSceneKey
import dev.sebastiano.ciacola.studio.warmup.rememberPresentationWarmUp
import dev.sebastiano.ciacola.studio.resolveDeckAssetsRootDir
import dev.sebastiano.ciacola.studio.resolveDeckFontsDir
import dev.sebastiano.ciacola.studio.resolveSelectedThemeForDeck
import dev.sebastiano.ciacola.studio.saveSpeakerNote
import dev.sebastiano.ciacola.studio.storyboardDirForDeck
import dev.sebastiano.ciacola.studio.wireReviewAndWorkspaceCallbacks
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.theme.ReducedMotionMode
import dev.sebastiano.ciacola.theme.parseReducedMotionEnv
import dev.sebastiano.ciacola.theme.rememberSystemReducedMotion
import dev.sebastiano.ciacola.ui.LocalStudioReducedMotion
import dev.sebastiano.ciacola.theme.resolveEffectiveReducedMotion
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.system.exitProcess
import dev.sebastiano.ciacola.decks.DeckCli
import dev.sebastiano.ciacola.cli.AppCommandServerEffect

@OptIn(ExperimentalJewelApi::class)
fun main(args: Array<String>) {
    // `<app> lint --deck=<id> --dir=<decks folder>` and the other commands of scripts/ciacola-cli run
    // without a window, so the packaged app binary also works as the command line tool. Any other
    // argument is ignored, as before.
    if (DeckCli.isCommand(args)) {
        System.setProperty("apple.awt.UIElement", "true")
        DeckCli.main(args)
        return
    }
    // Names the macOS application menu "Ciacola" instead of the main class. It must be set before AWT
    // starts; the run configuration and the packaged app also pass it (with -Xdock:name) on launch.
    if (System.getProperty("apple.awt.application.name") == null) {
        System.setProperty("apple.awt.application.name", "Ciacola")
    }
    val logFile = CiacolaLogging.install()
    CiacolaLogging.installUncaughtExceptionHandler()
    CiacolaLogging.logStartup(logFile)
    StudioHotReload.install()
    val smokeDirectory = System.getenv("DECK_VISUAL_SMOKE_DIR")
    // Enable native JDialog popups only for real desktop Studio/sidecar windows, not the
    // plain Compose smoke-capture window where LocalPopupRenderer stays DefaultPopupRenderer.
    if (smokeDirectory == null) {
        JewelFlags.useCustomPopupRenderer = true
    }
    // Decode + lock the initial deck before any composition exists: the store's snapshot state must
    // live in the global snapshot, never be created mid-composition from another thread.
    val launch = if (smokeDirectory == null) {
        val workspaceRoot = resolveStoryboardWorkspaceRoot()
        StudioLaunch.resolve(workspaceRoot, workspaceRoot.resolve(".storyboard"))
    } else {
        null
    }
    ciacolaApplication(smokeDirectory, launch)
    launch?.sessions?.close()
    StudioHotReload.relaunchIfRequested()
    CiacolaLogging.logExit()
    CiacolaLogging.shutdown()
    // application() would call exitProcess itself; doing it here lets the exit be logged first.
    exitProcess(0)
}

@OptIn(ExperimentalComposeUiApi::class)
private fun ciacolaApplication(smokeDirectory: String?, launch: StudioLaunch?) = application(exitProcessOnExit = false) {
    var motionMode by remember {
        mutableStateOf(parseReducedMotionEnv(System.getenv("CIACOLA_REDUCE_MOTION")))
    }
    var ambientLoopsPaused by remember { mutableStateOf(false) }
    val systemReducedMotion = rememberSystemReducedMotion()
    val effectiveReducedMotion = resolveEffectiveReducedMotion(motionMode, systemReducedMotion)
    val textInputTracker = remember { AuthoringTextInputFocusTracker() }
    val exitScope = rememberCoroutineScope()

    // Log window crashes with their stack trace before Compose shows its error dialog.
    val windowExceptionHandlerFactory = remember { LoggingWindowExceptionHandlerFactory() }
    // Each Studio window turns LocalStudioReducedMotion into its StudioMotion values (#507).
    CompositionLocalProvider(LocalWindowExceptionHandlerFactory provides windowExceptionHandlerFactory, LocalStudioReducedMotion provides effectiveReducedMotion) {
        DeckTextRendererProvider(DefaultMagicTextV2Renderer) {
            if (StudioHotReload.isActive && smokeDirectory == null) {
                HotReloadCompositionWatchdog(StudioHotReload.supervisor)
                HotReloadProblemWindow(
                    supervisor = StudioHotReload.supervisor,
                    safeExit = launch?.safeExit,
                    isDark = true,
                    onRetry = StudioHotReload::retry,
                    // Works without the Studio composition: it saves the deck and reviews, then restarts.
                    onRestart = {
                        launch?.safeExit?.saveThenExit(exitScope, restart = true) { StudioHotReload.requestRestart(); exitApplication() }
                    },
                )
            }
            if (smokeDirectory == null && launch != null) {
                CiacolaStudioApplication(
                    launch = launch,
                    motionMode = motionMode,
                    onSelectMotionMode = { motionMode = it },
                    ambientLoopsPaused = ambientLoopsPaused,
                    onToggleAmbientLoopsPaused = { ambientLoopsPaused = it },
                    systemReducedMotion = systemReducedMotion,
                    effectiveReducedMotion = effectiveReducedMotion,
                    textInputTracker = textInputTracker,
                    onExitApplication = ::exitApplication,
                )
            } else if (smokeDirectory != null) {
                CiacolaVisualSmokeWindow(
                    smokeDirectory = smokeDirectory,
                    ambientLoopsPaused = ambientLoopsPaused,
                    effectiveReducedMotion = effectiveReducedMotion,
                    onExitApplication = ::exitApplication,
                )
            }
        }
    }
}

@OptIn(ExperimentalJewelApi::class)
@Composable
private fun ApplicationScope.CiacolaStudioApplication(
    launch: StudioLaunch,
    motionMode: ReducedMotionMode,
    onSelectMotionMode: (ReducedMotionMode) -> Unit,
    ambientLoopsPaused: Boolean,
    onToggleAmbientLoopsPaused: (Boolean) -> Unit,
    systemReducedMotion: Boolean,
    effectiveReducedMotion: Boolean,
    textInputTracker: AuthoringTextInputFocusTracker,
    onExitApplication: () -> Unit,
) {
    StudioCompositionProbe.composed(StudioCompositionProbe.StudioAppRoot)
    val appScope = rememberCoroutineScope()
    val workspaceRoot = launch.workspaceRoot
    val rootStoryboardDir = launch.rootStoryboardDir
    val recoveryRootDir = launch.recoveryRootDir

    // Atomic deck session: decoded & opened BEFORE state swap for zero-flash deck switching. The
    // launch owns it, so a remount (for example after a code reload) keeps the session and its sync.
    val sessions = launch.sessions
    val activeSession = sessions.active
    val deckSwitchCount = sessions.switchCount
    var switchJob by remember { mutableStateOf<Job?>(null) }
    var switchingToDeckId by remember { mutableStateOf<String?>(null) }
    val deckSwitchTimer = remember { DeckSwitchTimer() }
    val activeDeck = activeSession.entry
    val deckSource = activeSession.source
    val store = activeSession.store
    val fileSync = activeSession.fileSync

    // Bumped by StudioHotReload's reload hook before any recomposition; 0 in normal runs.
    val hotReloadEpoch = SpecimenCodeReloads.generation
    val activeSpecimens = remember(activeDeck.id, hotReloadEpoch) {
        AllDocumentDecks.resolveSpecimensForDeck(activeDeck.id)
    }

    val deckStoryboardDir = remember(rootStoryboardDir, activeDeck.id) {
        storyboardDirForDeck(rootStoryboardDir, activeDeck.id)
    }
    val resolvedDeckFilePath: String? = remember(deckSource, workspaceRoot) {
        resolveDeckFilePath(deckSource, workspaceRoot)
    }
    val reviewStore = remember(deckStoryboardDir, workspaceRoot) {
        ReviewCommentStore(storyboardDir = deckStoryboardDir, workspaceRoot = workspaceRoot)
    }.also {
        it.defaultDeckId = activeDeck.id
        it.defaultDeckFilePath = resolvedDeckFilePath
    }
    DisposableEffect(reviewStore) {
        launch.safeExit.reviewStore = reviewStore
        onDispose {
            if (launch.safeExit.reviewStore === reviewStore) launch.safeExit.reviewStore = null
            reviewStore.close()
        }
    }
    var discoveredCatalogEntries by remember { mutableStateOf(DeckCatalog.cachedEntries()) }
    val catalogRefreshCoordinator = remember { DeckCatalogRefreshCoordinator() }
    val publishCatalogEntries: (List<DeckEntry>) -> Unit = { refreshed ->
        Snapshot.withMutableSnapshot {
            discoveredCatalogEntries = refreshed
        }
    }
    LaunchedEffect(hotReloadEpoch) {
        catalogRefreshCoordinator.launchBackgroundRefresh(
            scope = appScope,
            forceRefresh = hotReloadEpoch > 0,
            onPublish = publishCatalogEntries,
        )
    }
    val sessionOpenedExternalDecks = remember { mutableStateListOf<DeckEntry>() }
    val currentAvailableDecks: () -> List<DeckEntry> = {
        mergeDiscoveredAndExternalDecks(
            discovered = discoveredCatalogEntries,
            sessionOpenedExternalDecks = sessionOpenedExternalDecks,
        )
    }

    ActiveDeckFileSyncEffect(fileSync)
    DisposableEffect(Unit) {
        onDispose {
            switchJob?.cancel()
            catalogRefreshCoordinator.cancelAll()
        }
    }

    val syncController: DocumentSyncController? = remember(store, fileSync, activeDeck.id) {
        fileSync?.let { sync ->
            DocumentSyncController(
                store = store,
                fileSync = sync,
                onOpenRecoveryFile = { recoveryPath ->
                    openRecoveryCopyIntoStore(recoveryPath, activeDeck, store)
                },
            )
        }
    }

    val currentDoc = store.document
    var selectedThemeName by remember(activeDeck.id) {
        mutableStateOf<String?>(null)
    }
    val persistedThemeName = remember(rootStoryboardDir, activeDeck.id, currentDoc.themes, currentDoc.defaultTheme) {
        lazy { resolveSelectedThemeForDeck(rootStoryboardDir, activeDeck.id, currentDoc) }
    }
    val resolvedThemeName = selectedThemeName ?: persistedThemeName.value

    val activeThemeSpec = remember(currentDoc, resolvedThemeName) {
        resolveActiveThemeSpec(currentDoc, resolvedThemeName)
    }
    val isLightPreset = activeThemeSpec?.preset.equals("stageLight", ignoreCase = true) ||
        activeThemeSpec?.preset.equals("keynoteLight", ignoreCase = true)
    val isDarkTheme = !isLightPreset
    val currentPreset = if (isDarkTheme) DeckThemePreset.StageDark else DeckThemePreset.KeynoteLight
    val hostTheme = remember(currentDoc, resolvedThemeName) {
        resolveDeckTheme(currentDoc, resolvedThemeName)
    }

    val elementController = remember(store, activeDeck.id) {
        DocumentElementInspectorController(
            store = store,
            specimens = activeSpecimens,
        )
    }
    val themeController = remember(store, activeDeck.id) {
        DocumentThemeInspectorController(
            store = store,
            initialThemeName = resolvedThemeName,
        )
    }
    LaunchedEffect(themeController.activeThemeName, currentDoc.themes) {
        val next = themeController.activeThemeName
        if (currentDoc.themes.isNotEmpty() && next.isNotBlank() && next in currentDoc.themes && next != selectedThemeName) {
            selectedThemeName = next
            persistSelectedThemeForDeck(rootStoryboardDir, activeDeck.id, next)
        }
    }

    // Isolated RenderSession #4: Lint Engine (owns its own Still RenderSession internally).
    val lintController = remember(store, activeDeck.id, deckSource, fileSync) {
        DocumentDeckLintController(
            store = store,
            specimens = activeSpecimens,
            deckDir = (deckSource as? DeckSource.File)?.file?.toAbsolutePath()?.normalize()?.parent,
            assetsDir = (deckSource as? DeckSource.File)?.assetsDir,
            ignoreStore = deckSource.resolveInsightsIgnoreStore(),
            externalEditWarningsProvider = { fileSync?.externalEditLintWarnings.orEmpty() },
        )
    }
    DisposableEffect(lintController) { onDispose { lintController.close() } }

    val latestReducedMotion by rememberUpdatedState(effectiveReducedMotion)
    val timelineController = remember(store, activeDeck.id) {
        DocumentTimelineController(
            store = store,
            specimens = activeSpecimens,
            themeNameProvider = { themeController.activeThemeName.ifBlank { store.document.defaultTheme } },
            reducedMotionProvider = { latestReducedMotion },
        )
    }
    HotReloadSpecimensSyncEffect(
        activeSpecimens = activeSpecimens,
        store = store,
        fileSync = fileSync,
        elementController = elementController,
        lintController = lintController,
        timelineController = timelineController,
        appScope = appScope,
    )
    WireStudioFontAxisCatalog(store, deckSource, elementController, themeController, timelineController)

    val reviewStageCoordinator = rememberReviewStageCoordinator()
    val keyboardController = remember(activeDeck.id) { DocumentKeyboardCaptureController() }
    val stageDragPreview = remember(activeDeck.id) { StageDragPreview() }
    val stageInspectionRegistry = remember(activeDeck.id) { StageInspectionRegistry() }
    val stageInteractiveRegistry = remember(activeDeck.id) { StageInteractiveRegistry() }

    var presenterWindowHolder by remember { mutableStateOf<PresenterWindow?>(null) }
    var exportActionsHolder by remember { mutableStateOf<DesktopExportActions?>(null) }
    val isPresenterVisibleProvider = remember { { presenterWindowHolder?.visible == true } }

    val studioWorkspace = remember(rootStoryboardDir) {
        StudioWorkspaceController(
            store = store,
            timelineController = timelineController,
            elementController = elementController,
            themeController = themeController,
            lintController = lintController,
            syncController = syncController,
            keyboardController = keyboardController,
            initialInspectorWidthDp = loadPersistedInspectorWidthDp(rootStoryboardDir),
            initialSpeakerNotesSplitFraction = loadPersistedSpeakerNotesSplitFraction(rootStoryboardDir),
        )
    }.also {
        it.updateBindings(
            newStore = store,
            newTimelineController = timelineController,
            newElementController = elementController,
            newThemeController = themeController,
            newLintController = lintController,
            newSyncController = syncController,
            newKeyboardController = keyboardController,
        )
        it.isPresenterVisibleProvider = isPresenterVisibleProvider
        dev.sebastiano.ciacola.studio.bindInspectorLayoutPersistence(it, rootStoryboardDir)
        dev.sebastiano.ciacola.studio.bindWarmUpNoticePersistence(it, rootStoryboardDir)
    }
    // Studio's window-global commands, bound in every window that serves them (#329).
    val studioCommandKeys = remember(studioWorkspace) { Modifier.studioCommandBindings(studioWorkspace) }
    val insightsController = dev.sebastiano.ciacola.studio.rememberStudioInsightsController(lintController, studioWorkspace)
    LaunchedEffect(timelineController, effectiveReducedMotion, resolvedThemeName, studioWorkspace.isTimelineBackgroundSyncPaused) {
        if (!studioWorkspace.isTimelineBackgroundSyncPaused) timelineController.refreshSnapshot()
    }

    val assetsRootDir: String? = remember(deckSource, activeDeck) {
        resolveDeckAssetsRootDir(deckSource, activeDeck.assetsResourceDir)
    }
    val deckFontsDir: String? = remember(deckSource) { resolveDeckFontsDir(deckSource) }
    dev.sebastiano.ciacola.studio.BindEffectPreviewRenderer(timelineController)
    dev.sebastiano.ciacola.studio.rememberStudioVisualCritique(insightsController, activeSpecimens, assetsRootDir, deckFontsDir, activeDeck.id, resolvedDeckFilePath, resolvedThemeName)

    // Free-running ambient loop clock for Show Mode or Edit-mode live loop preview. Every window that
    // shows loops ticks it from its own frame clock: the Story window (freeClockWindow) and the
    // Presenter window (presenterClockTicker), so loops keep moving while either one is drawing.
    val liveLoopsActive = isLiveLoopPreviewActive(studioWorkspace.isStudioOpen, timelineController)
    val freeLoopClock = rememberFreeLoopClock(activeDeck.id)
    val freeClockState = freeLoopClock.millis
    val loopClockAnimates =
        !ambientLoopsPaused && !effectiveReducedMotion && (!studioWorkspace.isStudioOpen || liveLoopsActive)
    val freeClockWindow = rememberFreeLoopClockWindow(clock = freeLoopClock, animate = loopClockAnimates)
    val presenterClockTicker = rememberFreeLoopClockDecorator(clock = freeLoopClock, animate = loopClockAnimates)

    val presenterVisible = presenterWindowHolder?.visible == true
    val animaticRef = remember { arrayOfNulls<Animatic>(1) }
    val directEditStageDecorator = rememberDirectEditStageDecorator(
        store = store,
        elementController = elementController,
        timelineController = timelineController,
        lintController = lintController,
        studioWorkspace = studioWorkspace,
        reviewStageCoordinator = reviewStageCoordinator,
        keyboardController = keyboardController,
        animaticRef = animaticRef,
        appScope = appScope,
    )
    val renderPipelines = rememberMainRenderPipelines(
        activeDeck = activeDeck,
        store = store,
        currentDoc = currentDoc,
        activeSpecimens = activeSpecimens,
        resolvedThemeName = resolvedThemeName,
        effectiveReducedMotion = effectiveReducedMotion,
        assetsRootDir = assetsRootDir,
        deckFontsDir = deckFontsDir,
        freeClockState = freeClockState,
        presenterVisible = presenterVisible,
        studioWorkspace = studioWorkspace,
        elementController = elementController,
        timelineController = timelineController,
        lintController = lintController,
        insightsController = insightsController,
        keyboardController = keyboardController,
        reviewStageCoordinator = reviewStageCoordinator,
        directEditStageDecorator = directEditStageDecorator,
    )

    val liveStoryboard = renderPipelines.liveStoryboard
    val animatic = key(activeSession.entry.id, activeSession.loadToken) {
        rememberAnimatic(
            initialIndex = Storyboard.Index(0, 0),
            storyboard = { liveStoryboard },
        )
    }
    animaticRef[0] = animatic
    renderPipelines.animaticBox.animatic = animatic

    TimelineAnimaticSyncEffects(
        timelineController = timelineController,
        animatic = animatic,
        appScope = appScope,
        paused = studioWorkspace.isTimelineBackgroundSyncPaused,
        pendingSlideJump = studioWorkspace.pendingSlideJump,
    )

    // Presentation warm-up: draws every beat and transition in the background while the deck is open
    // in Studio, so the first play of each transition while presenting has fewer slow frames.
    var warmUpEnabled by remember(rootStoryboardDir) { mutableStateOf(loadPresentationWarmUpEnabled(rootStoryboardDir)) }
    val presentationWarmUp = rememberPresentationWarmUp(
        animatic = animatic,
        enabled = warmUpEnabled,
        presenting = studioWorkspace.mode == dev.sebastiano.ciacola.studio.StudioMode.Present,
        contentVersion = store.revision to themeController.activeThemeName,
        sceneKey = remember(store.document, themeController.activeThemeName) {
            presentationWarmUpSceneKey(store.document, themeController.activeThemeName)
        },
        mode = { studioWorkspace.mode },
        hasSelection = { elementController.selectedNodeIds.isNotEmpty() },
        gestureActive = { studioWorkspace.hasAnyActiveGesture },
        warmStoryboard = renderPipelines.warmUpStoryboard,
    )

    AutoAdvanceEffect(
        animatic = animatic,
        session = renderPipelines.liveSession,
        enabled = !studioWorkspace.isStudioOpen,
        isScrubbing = timelineController.hasActiveGesture || timelineController.isScrubbingRuler,
    )

    DeckSessionNavigationEffect(
        controller = launch.sessionNavigation,
        animatic = animatic,
        document = currentDoc,
        deckId = activeDeck.id,
        restoreOnEnter = deckSwitchCount == 0,
    )

    // Guarded close & deck-switch flow.
    var pendingCloseAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    // `true` while a switch/quit flush is in flight; speaker-note editing is disabled meanwhile.
    var closingDeckTransition by remember { mutableStateOf(false) }
    // A switch, open or quit is in progress, including while an unsaved-changes prompt is open. Typed
    // text was flushed before it began, so neither the Presenter's notes nor any Studio text field
    // takes new text until the leave completes or is cancelled.
    val leavingDeck: () -> Boolean = remember(syncController) {
        {
            switchingToDeckId != null || closingDeckTransition ||
                (syncController != null && syncController.closeGuard !is CloseGuardState.Idle)
        }
    }
    SideEffect { studioWorkspace.pendingTextEdits.leavingProvider = leavingDeck }
    SideEffect { launch.safeExit.prepareToLeave = { prepareToLeaveDeck(studioWorkspace, elementController, presenterWindowHolder?.controller) } }

    fun isSameDeckTarget(a: DeckEntry, b: DeckEntry): Boolean =
        a.id == b.id && a.externalFilePath == b.externalFilePath

    fun performSwitchToDeck(target: DeckEntry, decksDirOverride: String? = null) {
        if (isSameDeckTarget(target, activeSession.entry) && switchingToDeckId == null) return
        if (target.id == switchingToDeckId && target.externalFilePath == null) return
        switchJob?.cancel()
        val token = sessions.nextSwitchToken()
        val outgoingRevision = store.revision
        val outgoingDirty = store.isDirty
        switchingToDeckId = target.id
        deckSwitchTimer.markRequested(activeSession.entry.id, target.id)
        switchJob = appScope.launch {
            try {
                val nextSession = preOpenDeckSession(
                    entry = target,
                    recoveryRootDir = recoveryRootDir,
                    loadToken = token,
                    decksDirProperty = decksDirOverride ?: System.getProperty(DECKS_DIR_SYSTEM_PROPERTY),
                )
                deckSwitchTimer.markPreOpened()
                if (!sessions.isLatestSwitchToken(token)) {
                    runCatching { nextSession.fileSync?.close() }
                    return@launch
                }
                prepareToLeaveDeck(studioWorkspace, elementController, presenterWindowHolder?.controller)
                if (!flushOutgoingBeforeSwap(syncController, outgoingRevision, outgoingDirty)) {
                    runCatching { nextSession.fileSync?.close() }
                    pendingCloseAction = { performSwitchToDeck(target, decksDirOverride) }
                    return@launch
                }
                if (!sessions.isLatestSwitchToken(token)) {
                    runCatching { nextSession.fileSync?.close() }
                    return@launch
                }
                elementController.selectNode(null)
                timelineController.clearSelection()
                keyboardController.exitInteractive()
                reviewStageCoordinator.preferredTargetNodeId = null
                reviewStageCoordinator.dismissActivePopups()
                presenterWindowHolder?.controller?.cancelEditingNotes()
                persistActiveDeckId(rootStoryboardDir, target.id)
                sessions.switchTo(nextSession) { switchingToDeckId = null }
                awaitNextDrawnFrame()
                deckSwitchTimer.markFirstFrameDrawn()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                studioWorkspace.showDeckOpenFailed(target.title, t)
            } finally {
                if (sessions.isLatestSwitchToken(token)) switchingToDeckId = null
            }
        }
    }

    fun requestSwitchToDeck(target: DeckEntry, decksDirOverride: String? = null) {
        if (isSameDeckTarget(target, activeSession.entry) && switchingToDeckId == null) return
        if (target.id == switchingToDeckId && target.externalFilePath == null) return
        // Cancel uncommitted gestures and commit an open speaker-notes draft BEFORE flushing/closing.
        prepareToLeaveDeck(studioWorkspace, elementController, presenterWindowHolder?.controller)
        val sync = syncController
        if (sync != null) {
            val action = { performSwitchToDeck(target, decksDirOverride) }
            pendingCloseAction = action
            closingDeckTransition = true
            appScope.launch {
                try {
                    sync.requestClose(onAllowClose = {
                        pendingCloseAction = null
                        action()
                    })
                } finally {
                    closingDeckTransition = false
                }
            }
        } else {
            performSwitchToDeck(target, decksDirOverride)
        }
    }

    fun requestOpenDeckFile() {
        val file = pickDeckJsonFile() ?: return
        val entry = externalDeckEntryFor(file) ?: return
        sessionOpenedExternalDecks.removeAll { it.externalFilePath == entry.externalFilePath }
        sessionOpenedExternalDecks.add(entry)
        requestSwitchToDeck(entry)
    }

    val latestReviewStore by rememberUpdatedState(reviewStore)
    fun exitApplicationWithReviewFlush() {
        appScope.launch {
            latestReviewStore.closeAndAwait(timeoutMs = 1_500L)
            onExitApplication()
        }
    }

    fun requestExitApplication() {
        // A stuck Studio composition cannot show the close-hold dialog: save from outside it instead.
        if (StudioHotReload.isActive && HotReloadCompositionRecovery.currentErrors().isNotEmpty()) {
            return launch.safeExit.saveThenExit(appScope, restart = false, onExitApplication)
        }
        // Cancel uncommitted gestures and commit an open speaker-notes draft BEFORE flushing/closing.
        prepareToLeaveDeck(studioWorkspace, elementController, presenterWindowHolder?.controller)
        val sync = syncController
        if (sync != null) {
            pendingCloseAction = ::exitApplicationWithReviewFlush
            closingDeckTransition = true
            appScope.launch {
                try {
                    sync.requestClose(onAllowClose = {
                        pendingCloseAction = null
                        exitApplicationWithReviewFlush()
                    })
                } finally {
                    closingDeckTransition = false
                }
            }
        } else {
            exitApplicationWithReviewFlush()
        }
    }

    // Intercept macOS ⌘Q / Dock Quit / app menu Quit through the guarded close-hold flow.
    val latestRequestExit by rememberUpdatedState(::requestExitApplication)
    DisposableEffect(Unit) {
        val installed = installDesktopQuitHandler {
            latestRequestExit()
        }
        onDispose {
            if (installed) {
                clearDesktopQuitHandler()
            }
        }
    }

    // Debug-only frame-time logging and automatic run; inert unless a ciacola.debug.* property is set.
    DebugFrameTimeRecorderEffect(
        animatic = animatic,
        slideIdAt = { sceneIndex -> currentDoc.slides.filterNot { it.skipped }.getOrNull(sceneIndex)?.id },
        onEnterPresent = { studioWorkspace.switchMode(dev.sebastiano.ciacola.studio.StudioMode.Present) },
        onExitApplication = ::requestExitApplication,
        isWarmingUp = {
            warmUpEnabled && presentationWarmUp.controller.phase != dev.sebastiano.ciacola.studio.warmup.WarmUpPhase.Ready
        },
    )

    val isAnyTextInputActive = {
        textInputTracker.hasFocusedTextInput ||
            elementController.textInputHasFocus ||
            elementController.inlineEditingNodeId != null ||
            reviewStageCoordinator.pendingSelection != null ||
            reviewStageCoordinator.selectedPinCommentId != null ||
            presenterWindowHolder?.controller?.jumpDialogOpen == true ||
            presenterWindowHolder?.controller?.isEditingNotes == true
    }
    studioWorkspace.isTextInputActiveProvider = isAnyTextInputActive
    studioWorkspace.isStageFocusedProvider = { reviewStageCoordinator.stageHasFocus }
    studioWorkspace.inlineEditBlockedProvider = {
        studioWorkspace.themeSheetOpen || studioWorkspace.insightsSettingsOpen || reviewStageCoordinator.inspectModeEnabled ||
            reviewStageCoordinator.pendingSelection != null || reviewStageCoordinator.selectedPinCommentId != null
    }
    studioWorkspace.onTogglePresenter = { presenterWindowHolder?.let { it.visible = !it.visible } }
    studioWorkspace.isPresenterOpenProvider = { presenterWindowHolder?.visible == true }
    studioWorkspace.onSelectDeckByIndex = { idx ->
        catalogRefreshCoordinator.launchActionRefresh(
            scope = appScope,
            forceRefresh = true,
            onPublish = publishCatalogEntries,
        ) { refreshed ->
            mergeDiscoveredAndExternalDecks(
                discovered = refreshed,
                sessionOpenedExternalDecks = sessionOpenedExternalDecks,
            ).getOrNull(idx)?.let { requestSwitchToDeck(it) }
        }
    }
    DeckSwitchProbeEffect(
        timer = deckSwitchTimer,
        onRequestSwitch = { requestSwitchToDeck(it) },
        entriesProvider = { currentAvailableDecks() },
    )

    val activeNonSkipped = remember(currentDoc) { currentDoc.slides.filterNot { it.skipped } }
    // The slide and build step on stage are read in leaf scopes only, so a build step does not recompose this root (#228).
    PresentedLocationScope(animatic) { sceneIndex, beatIndex ->
        StudioWorkspaceSyncEffects(studioWorkspace, activeNonSkipped.getOrNull(sceneIndex)?.id, beatIndex, animatic, sceneIndex, appScope)
    }

    val themeWindow = rememberDocumentThemeInspectorWindow(
        controller = themeController,
        isDarkProvider = { isDarkTheme },
        currentMotionModeProvider = { motionMode },
        systemReducedMotionProvider = { systemReducedMotion },
        ambientLoopsPausedProvider = { ambientLoopsPaused },
        onSelectMotionMode = onSelectMotionMode,
        onToggleAmbientLoopsPaused = onToggleAmbientLoopsPaused,
        isEditorShownProvider = { studioWorkspace.isDesignEditorVisible },
        onToggleEditor = { studioWorkspace.toggleDesignSystemEditor() },
        onPickDeckFileToCopyThemes = ::pickDeckFileForCopyThemes,
        onPickCodeSchemeFile = ::pickCodeSchemeFile,
    )

    val sendIssueToReview: (dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue, Boolean) -> Unit = { issue, edit ->
        dev.sebastiano.ciacola.studio.handleIssueSendToReview(
            issue, edit, studioWorkspace, animatic, reviewStore, reviewStageCoordinator,
            activeDeck.specimens, assetsRootDir, deckFontsDir, activeDeck.id, resolvedDeckFilePath, appScope,
        )
    }

    val lintWindowRef = remember { CommittedWindowRef<DocumentDeckLintWindow>() }
    val lintWindow = rememberDocumentDeckLintWindow(
        controller = lintController,
        isDarkProvider = { isDarkTheme },
        currentSlideIndexProvider = {
            animatic.presentedDocumentSlideIndex(store.document, activeNonSkipped) ?: animatic.presentedLocation().first
        },
        onJumpToIssue = { issue ->
            dev.sebastiano.ciacola.studio.selectLintIssueOnStage(issue, animatic, studioWorkspace, store.document, appScope)
        },
        isLinterShownProvider = { studioWorkspace.isLinterVisible },
        onToggleLinter = { studioWorkspace.toggleDeckLinter() },
        commandBindings = studioCommandKeys,
        auditScope = appScope,
        onSendToReview = sendIssueToReview,
        onRestoreStageFocus = { runCatching { reviewStageCoordinator.stageFocusRequester.requestFocus() } },
    ).also {
        bindLintWindowInsights(it, insightsController, studioWorkspace)
        lintWindowRef.carryVisibilityTo(it)
    }
    SideEffect { lintWindowRef.current = lintWindow }

    studioWorkspace.designSidecarVisibleProvider = { themeWindow.visible }
    studioWorkspace.setDesignSidecarVisible = { themeWindow.visible = it }
    studioWorkspace.lintSidecarVisibleProvider = { lintWindow.visible }
    studioWorkspace.setLintSidecarVisible = { lintWindow.visible = it }

    val timelineWindow = rememberMainTimelineWindow(
        studioWorkspace = studioWorkspace,
        timelineController = timelineController,
        lintController = lintController,
        currentPreset = currentPreset,
        isAnyTextInputActive = isAnyTextInputActive,
        reviewStageCoordinator = reviewStageCoordinator,
        onGoToSlide = { presenterWindowHolder?.controller?.openJumpDialog() },
        animatic = animatic,
        appScope = appScope,
        onSendToReview = sendIssueToReview,
    )

    fun closeAuthoringChrome() {
        timelineWindow.dockedInStoryWindow = false
        timelineWindow.detachedWindowVisible = false
        themeWindow.visible = false
        lintWindow.visible = false
        elementController.saveInlineTextEdit()
        elementController.selectNode(null)
        reviewStageCoordinator.inspectModeEnabled = false
        reviewStageCoordinator.dismissActivePopups()
    }

    val speakerNotesMemo = remember(store) { DocumentSpeakerNotesMemo() }
    val presenterWindow = rememberPresenterWindow(
        animatic = animatic,
        speakerNotesProvider = { speakerNotesMemo.notesFor(store.document) },
        documentProvider = { store.document },
        onSaveSpeakerNote = if (store.isReadOnly) null else { id, beat, note -> saveSpeakerNote(store, id, beat, note) },
        initialNotesFontSizeSp = remember(rootStoryboardDir) { loadPersistedPresenterNotesFontSizeSp(rootStoryboardDir) },
        onNotesFontSizeChanged = remember(appScope, rootStoryboardDir) {
            createDebouncedNotesFontSizeSaver(appScope, rootStoryboardDir)
        },
        notesEditingBlockedProvider = leavingDeck, // No new note edits mid switch/quit (drafts commit first).
        previewStoryboardProvider = renderPipelines.presenterCurrentStoryboard?.let { sb -> { sb } },
        nextPreviewStoryboardProvider = renderPipelines.presenterNextStoryboard?.let { sb -> { sb } },
        currentPresetProvider = { currentPreset },
        isStudioOpenProvider = { studioWorkspace.hasExpandedAuthoringTools },
        isStageAuthoringChromeOpenProvider = { studioWorkspace.isAnyAuthoringToolOpen },
        isInspectOpenProvider = { reviewStageCoordinator.inspectModeEnabled },
        openAuthoringToolsProvider = { studioWorkspace.openAuthoringToolLabels(reviewStageCoordinator.inspectModeEnabled) },
        onEnterCleanShowMode = {
            closeAuthoringChrome()
            studioWorkspace.markPresentMode()
        },
        isExternalTextInputActiveProvider = {
            textInputTracker.hasFocusedTextInput ||
                keyboardController.isCaptured ||
                elementController.textInputHasFocus ||
                elementController.inlineEditingNodeId != null ||
                reviewStageCoordinator.pendingSelection != null ||
                reviewStageCoordinator.selectedPinCommentId != null ||
                presenterWindowHolder?.controller?.isEditingNotes == true
        },
        onRestoreStageFocus = {
            runCatching { reviewStageCoordinator.stageFocusRequester.requestFocus() }.isSuccess
        },
        commandBindings = studioCommandKeys,
        presentScreenMemory = remember(appScope, rootStoryboardDir) {
            dev.sebastiano.ciacola.studio.SessionPresentScreenMemory(rootStoryboardDir, appScope)
        },
    )
    // Kept once the frame is applied: this root read the holder above, so composition must not write it (#228).
    SideEffect {
        presenterWindow.windowContentDecorator = presenterClockTicker
        presenterWindowHolder = presenterWindow
    }
    // Starting to present goes full screen on the chosen screen, with the presenter view on another
    // one when there are two or more; leaving Present mode leaves that full screen (#330).
    val presentMode = studioWorkspace.mode == dev.sebastiano.ciacola.studio.StudioMode.Present
    LaunchedEffect(presenterWindow, presentMode) {
        if (presentMode) {
            // Typed text (live text edits, notes, field values) reaches the document before the
            // presenter view reads it.
            elementController.saveOpenTextEdits()
            studioWorkspace.pendingTextEdits.flushAll()
            presenterWindow.controller.startPresenting { presenterWindow.visible = it }
        } else {
            presenterWindow.controller.stopPresenting()
        }
    }
    // Slide and beat changes while presenting, at DEBUG only (see README: raising the log level).
    LaunchedEffect(presenterWindow, presentMode) {
        if (presentMode) presenterWindow.controller.logNavigation()
    }
    // A presenter view the speaker moves to another screen goes back there next time.
    LaunchedEffect(presenterWindow, presentMode) {
        if (presentMode) presenterWindow.controller.rememberPresenterScreenWhilePresenting()
    }
    // Lets scripts/ciacola-cli run read-only commands for this deck in this app instead of a new JVM.
    AppCommandServerEffect(deckFilePath = resolvedDeckFilePath, presenting = presentMode, store = store)

    val reviewWindowRef = remember { CommittedWindowRef<SlideReviewWindow>() }
    val reviewWindow = rememberSlideReviewWindow(
        animatic = animatic,
        store = reviewStore,
        stageCoordinator = reviewStageCoordinator,
        currentPresetProvider = { currentPreset },
        timelineDockedProvider = { timelineWindow.dockedInStoryWindow },
        onToggleTimeline = { studioWorkspace.toggleStudioTimeline() },
        deckIdProvider = { activeDeck.id },
        deckFilePathProvider = { resolvedDeckFilePath },
        slideIdProvider = { sceneIdx -> activeNonSkipped.getOrNull(sceneIdx)?.id },
    ).also { reviewWindowRef.carryVisibilityTo(it) }
    SideEffect { reviewWindowRef.current = reviewWindow }

    val restoreStageFocus: () -> Unit = {
        runCatching { reviewStageCoordinator.stageFocusRequester.requestFocus() }
    }
    val isAudiencePresentingProvider = remember(studioWorkspace) { { studioWorkspace.isAudiencePresenting } }
    wireReviewAndWorkspaceCallbacks(
        reviewStageCoordinator = reviewStageCoordinator,
        stageInspectionRegistry = stageInspectionRegistry,
        studioWorkspace = studioWorkspace,
        reviewWindowHolderProvider = { reviewWindowRef.current },
        appScope = appScope,
        isAnyTextInputActive = isAnyTextInputActive,
        documentRevision = { store.revision },
        closeAuthoringChrome = ::closeAuthoringChrome,
        restoreStageFocus = restoreStageFocus,
    )

    val studioCommands = StudioMenuActions(
        onOpenDeck = ::requestOpenDeckFile,
        onExportPdf = { exportActionsHolder?.exportPdf?.invoke() },
        onExportVideo = { exportActionsHolder?.exportVideo?.invoke() },
        onExportSlideImage = { requestCurrentSlideImageExport(exportActionsHolder, animatic, store.document, store.document.title.ifBlank { activeDeck.title }) },
        isExporting = exportActionsHolder?.isExporting?.invoke() == true,
        reducedMotion = effectiveReducedMotion,
        onToggleReducedMotion = { onSelectMotionMode(if (effectiveReducedMotion) ReducedMotionMode.Full else ReducedMotionMode.Reduced) },
        ambientLoopsPaused = ambientLoopsPaused,
        onToggleAmbientLoopsPaused = { onToggleAmbientLoopsPaused(!ambientLoopsPaused) },
        onOpenQuickJump = { presenterWindowHolder?.controller?.openJumpDialog() },
        presentationWarmUp = warmUpEnabled,
        onTogglePresentationWarmUp = {
            warmUpEnabled = !warmUpEnabled
            persistPresentationWarmUpEnabled(rootStoryboardDir, warmUpEnabled)
        },
    )
    val shellWindow = rememberStudioShellWindow(
        workspace = studioWorkspace,
        appBar = {
            PresentedLocationScope(animatic) { sceneIndex, beatIndex ->
                val activeSlide = activeNonSkipped.getOrNull(sceneIndex)
                StudioAppBarHost(
                    workspace = studioWorkspace,
                    breadcrumb = formatStudioBreadcrumb(
                        sceneIndex = sceneIndex,
                        sceneCount = activeNonSkipped.size,
                        title = activeSlide?.let { DeckDisplayNames.slideName(it, activeSpecimens) },
                        beatIndex = beatIndex,
                        beatCount = activeSlide?.beats?.size ?: 1,
                    ),
                    presenterOpen = presenterWindow.visible,
                    onTogglePresenter = { presenterWindow.visible = !presenterWindow.visible },
                    commands = studioCommands,
                    insightsScope = appScope,
                    reviewStore = reviewStore,
                    onOpenReviewPanel = { reviewWindowRef.current?.visible = true },
                    hotReloadStatus = if (StudioHotReload.isActive) {
                        { HotReloadStatusIndicator(StudioHotReload.supervisor.status) }
                    } else null,
                    deckSwitcher = {
                        val availableDecks = currentAvailableDecks()
                        DeckSwitcherDropdown(
                            activeDeck = activeDeck,
                            onSelectDeck = { requestSwitchToDeck(it) },
                            entries = availableDecks,
                            entriesProvider = {
                                catalogRefreshCoordinator.launchBackgroundRefresh(
                                    scope = appScope,
                                    forceRefresh = true,
                                    onPublish = publishCatalogEntries,
                                )
                                currentAvailableDecks()
                            },
                            onOpenDeckFile = ::requestOpenDeckFile,
                            onPopupClosed = restoreStageFocus,
                        )
                    },
                )
            }
        },
        themeSheet = {
            StudioThemeSheet(studioWorkspace, ::pickDeckFileForCopyThemes, ::pickCodeSchemeFile)
        },
        insightsSheet = {
            dev.sebastiano.ciacola.studio.StudioInsightsSettingsSheet(
                insightsController, appScope, { studioWorkspace.closeInsightsSettings() },
                currentSlideIndexProvider = {
                    animatic.presentedDocumentSlideIndex(store.document, activeNonSkipped) ?: animatic.presentedIndex.sceneIndex.coerceAtLeast(0)
                },
            )
        },
        issuesDock = if (timelineWindow.dockedInStoryWindow) null else {
            { StudioIssuesDock(studioWorkspace, animatic, appScope, onSendToReview = sendIssueToReview) }
        },
    ).also { it.warmUp = presentationWarmUp }

    val deckMenuWindow = rememberDeckMenuWindow(
        activeDeckProvider = { activeDeck },
        onSelectDeck = { requestSwitchToDeck(it) },
        animaticProvider = { animatic },
        isTextInputActiveProvider = isAnyTextInputActive,
        isStudioOpenProvider = { studioWorkspace.isStudioOpen },
        keyboardController = keyboardController,
        onBeforeNavigate = { presenterWindowHolder?.controller?.clearCurtain() },
        // Outermost first: the nearer binding wins where actions share a key (Esc, Enter, Space, arrows).
        shortcutBindings = remember(studioCommandKeys, studioWorkspace, presenterWindow) {
            studioCommandKeys
                .studioStageBindings(studioWorkspace, onStepSlide = { animaticRef[0]?.stepSlides(it, appScope) })
                .then(presenterWindow.stageShortcutBindings)
        },
        entries = currentAvailableDecks(),
        entriesProvider = { currentAvailableDecks() },
    )

    val syncGateWindow = rememberDocumentSyncGateWindow(
        syncController = syncController,
        store = store,
        onAllowClose = {
            val action = pendingCloseAction ?: ::exitApplicationWithReviewFlush
            pendingCloseAction = null
            action()
        },
        // Sync notices about the agent's edits hide only while the stage is in front of an audience.
        isAudiencePresentingProvider = studioWorkspace.stageShownToAudienceProvider,
    )

    // Hot-reload runs only: a banner above the Studio chrome for reload and specimen failures.
    val hotReloadWindow = if (StudioHotReload.isActive) {
        rememberHotReloadProblemWindow(
            supervisor = StudioHotReload.supervisor,
            isPresentingProvider = { presentMode || isAudiencePresentingProvider() },
            onRetry = StudioHotReload::retry,
            onRestart = { launch.safeExit.saveThenExit(appScope, restart = true) { StudioHotReload.requestRestart(); onExitApplication() } },
        )
    } else null

    // Outermost first: the shell sits directly outside the timeline so the App Bar spans the stage
    // and the hoisted right inspector.
    val decoratedWindows = remember(
        deckMenuWindow, syncGateWindow, presenterWindow, shellWindow, timelineWindow, reviewWindow, themeWindow, lintWindow,
        freeClockWindow, hotReloadWindow,
    ) {
        listOfNotNull(
            deckMenuWindow, syncGateWindow, hotReloadWindow, presenterWindow, shellWindow, timelineWindow, reviewWindow,
            themeWindow, lintWindow, freeClockWindow,
        )
    }
    val menuWindows = remember(deckMenuWindow, presenterWindow, shellWindow, timelineWindow, reviewWindow, themeWindow, lintWindow) {
        StudioMenuWindows(
            deck = deckMenuWindow,
            presenter = presenterWindow,
            studio = shellWindow,
            timeline = timelineWindow,
            review = reviewWindow,
            theme = themeWindow,
            linter = lintWindow,
        )
    }

    MainDesktopEaselHost(
        animatic = animatic,
        decoratedWindows = decoratedWindows,
        onCloseRequest = ::requestExitApplication,
        renderPipelines = renderPipelines,
        studioWorkspace = studioWorkspace,
        studioCommands = studioCommands,
        menuWindows = menuWindows,
        isDarkTheme = isDarkTheme,
        ambientLoopsPaused = ambientLoopsPaused,
        textInputTracker = textInputTracker,
        stageDragPreview = stageDragPreview,
        stageInspectionRegistry = stageInspectionRegistry,
        stageInteractiveRegistry = stageInteractiveRegistry,
        overviewProviders = renderPipelines.overviewProviders,
        hostTheme = hostTheme,
        onRegisterExportActions = { exportActionsHolder = it },
        deckErrorAgentHandoff = remember(reviewStore, store) {
            ReviewQueueDeckErrorAgentHandoff(reviewStore, documentProvider = { store.document })
        },
    )
}
