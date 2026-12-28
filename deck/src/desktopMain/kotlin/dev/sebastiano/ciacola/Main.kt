package dev.sebastiano.ciacola

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.DesktopExportActions
import dev.bnorm.storyboard.easel.resolveStoryboardWorkspaceRoot
import dev.sebastiano.ciacola.core.logging.CiacolaLogging
import dev.sebastiano.ciacola.core.logging.StartupTrace
import dev.sebastiano.ciacola.core.logging.LoggingWindowExceptionHandlerFactory
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.DECKS_DIR_SYSTEM_PROPERTY
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.resolveInsightsIgnoreStore
import dev.sebastiano.ciacola.document.HotReloadCompositionRecovery
import dev.sebastiano.ciacola.document.SpecimenCodeReloads
import dev.sebastiano.ciacola.document.rememberDocumentAnimatic
import dev.sebastiano.ciacola.document.render.DefaultMagicTextV2Renderer
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import dev.sebastiano.ciacola.document.render.resolveActiveThemeSpec
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.inspector.StageDragPreview
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInteractiveRegistry
import dev.sebastiano.ciacola.inspector.design.rememberDocumentThemeInspectorWindow
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintWindow
import dev.sebastiano.ciacola.inspector.element.saveOpenTextEdits
import dev.sebastiano.ciacola.inspector.sync.CloseGuardState
import dev.sebastiano.ciacola.inspector.sync.DocumentSyncController
import dev.sebastiano.ciacola.presenter.PresenterWindow
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.SlideReviewWindow
import dev.sebastiano.ciacola.review.rememberReviewStageCoordinator
import dev.sebastiano.ciacola.review.rememberSlideReviewWindow
import dev.sebastiano.ciacola.studio.ActiveDeckFileSyncEffect
import dev.sebastiano.ciacola.studio.ActiveDeckSession
import dev.sebastiano.ciacola.studio.CiacolaVisualSmokeWindow
import dev.sebastiano.ciacola.studio.DebugFrameTimeRecorderEffect
import dev.sebastiano.ciacola.studio.DeckSessionNavigationEffect
import dev.sebastiano.ciacola.studio.DeckSwitchProbeEffect
import dev.sebastiano.ciacola.studio.chosenDeckEntry
import dev.sebastiano.ciacola.studio.externalDeckEntryFor
import dev.sebastiano.ciacola.studio.reviewDirForDeckFile
import dev.sebastiano.ciacola.studio.showDeckOpenFailed
import dev.sebastiano.ciacola.studio.StageAutoAdvanceEffect
import dev.sebastiano.ciacola.studio.studioCommandBindings
import dev.sebastiano.ciacola.studio.DeckSwitchTimer
import dev.sebastiano.ciacola.studio.DeckSwitcherDropdown
import dev.sebastiano.ciacola.studio.HotReloadSpecimensSyncEffect
import dev.sebastiano.ciacola.studio.StudioAppBarHost
import dev.sebastiano.ciacola.studio.HotReloadCompositionWatchdog
import dev.sebastiano.ciacola.studio.HotReloadProblemWindow
import dev.sebastiano.ciacola.studio.HotReloadStatusIndicator
import dev.sebastiano.ciacola.studio.StudioHotReload
import dev.sebastiano.ciacola.studio.rememberHotReloadProblemWindow
import dev.sebastiano.ciacola.studio.StudioIssuesDock
import dev.sebastiano.ciacola.studio.StudioMenuActions
import dev.sebastiano.ciacola.studio.StudioDeckThemeDialog
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.StudioWorkspaceSyncEffects
import dev.sebastiano.ciacola.studio.TimelineAnimaticSyncEffects
import dev.sebastiano.ciacola.studio.awaitNextDrawnFrame
import dev.sebastiano.ciacola.studio.closeStudioAuthoringChrome
import dev.sebastiano.ciacola.studio.rememberStudioDeckLintWindow
import dev.sebastiano.ciacola.studio.clearDesktopQuitHandler
import dev.sebastiano.ciacola.studio.createDebouncedNotesFontSizeSaver
import dev.sebastiano.ciacola.studio.exportWithTypedText
import dev.sebastiano.ciacola.studio.flushOutgoingBeforeSwap
import dev.sebastiano.ciacola.studio.formatStudioBreadcrumb
import dev.sebastiano.ciacola.studio.installDesktopQuitHandler
import dev.sebastiano.ciacola.studio.isLiveLoopPreviewActive
import dev.sebastiano.ciacola.studio.loadPersistedInspectorWidthDp
import dev.sebastiano.ciacola.studio.loadPersistedSpeakerNotesSplitFraction
import dev.sebastiano.ciacola.studio.loadPersistedPresenterNotesFontSizeSp
import dev.sebastiano.ciacola.studio.mergeDiscoveredAndExternalDecks
import dev.sebastiano.ciacola.studio.openRecoveryPickerWithTypedText
import dev.sebastiano.ciacola.studio.persistActiveDeck
import dev.sebastiano.ciacola.studio.BindNoUsableDeck
import dev.sebastiano.ciacola.studio.requestCurrentSlideImageExport
import dev.sebastiano.ciacola.studio.pickCodeSchemeFile
import dev.sebastiano.ciacola.studio.pickDeckFileForCopyThemes
import dev.sebastiano.ciacola.studio.pickDeckJsonFile
import dev.sebastiano.ciacola.studio.agentWorkspaceFor
import dev.sebastiano.ciacola.studio.preOpenDeckSession
import dev.sebastiano.ciacola.studio.presentedDocumentSlideIndex
import dev.sebastiano.ciacola.studio.presentedLocation
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.ciacola.studio.PresentedLocationScope
import dev.sebastiano.ciacola.studio.provideWindowStateDir
import dev.sebastiano.ciacola.studio.rememberDeckMenuWindow
import dev.sebastiano.ciacola.studio.ReviewQueueDeckErrorAgentHandoff
import dev.sebastiano.ciacola.studio.rememberDocumentSyncController
import dev.sebastiano.ciacola.studio.RefusedNotesDialogHost
import dev.sebastiano.ciacola.studio.RefusedNotesGuard
import dev.sebastiano.ciacola.studio.rememberDocumentSyncGateWindow
import dev.sebastiano.ciacola.studio.rememberFreeLoopClock
import dev.sebastiano.ciacola.studio.rememberFreeLoopClockDecorator
import dev.sebastiano.ciacola.studio.rememberFreeLoopClockWindow
import dev.sebastiano.ciacola.studio.StudioMenuWindows
import dev.sebastiano.ciacola.studio.rememberStudioDeckTheme
import dev.sebastiano.ciacola.studio.rememberStudioShellWindow
import dev.sebastiano.ciacola.studio.warmup.loadPresentationWarmUpEnabled
import dev.sebastiano.ciacola.studio.warmup.persistPresentationWarmUpEnabled
import dev.sebastiano.ciacola.studio.warmup.presentationWarmUpSceneKey
import dev.sebastiano.ciacola.studio.warmup.rememberPresentationWarmUp
import dev.sebastiano.ciacola.studio.resolveDeckAssetsRootDir
import dev.sebastiano.ciacola.studio.resolveDeckFontsDir
import dev.sebastiano.ciacola.studio.sessionKeyFor
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.theme.ReducedMotionMode
import dev.sebastiano.ciacola.theme.parseReducedMotionEnv
import dev.sebastiano.ciacola.theme.rememberSystemReducedMotion
import dev.sebastiano.ciacola.ui.LocalStudioReducedMotion
import dev.sebastiano.ciacola.theme.resolveEffectiveReducedMotion
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.welcome.OpenFileRequests
import dev.sebastiano.ciacola.welcome.StudioAppHost
import dev.sebastiano.ciacola.welcome.WelcomeWindow
import dev.sebastiano.ciacola.welcome.studioDeckFileCommands
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.system.exitProcess
import dev.sebastiano.ciacola.decks.DeckCli
import dev.sebastiano.ciacola.cli.AppCommandServerEffect

@OptIn(ExperimentalJewelApi::class)
fun main(args: Array<String>) {
    val mainEnteredAt = System.currentTimeMillis()
    // `<app> lint --deck=<id> --dir=<decks folder>` and the other commands of scripts/ciacola-cli run
    // without a window, so the packaged app binary also works as the command line tool. A single other
    // argument is a deck file to open (see OpenFileRequests).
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
    // Off the UI thread, while the deck decodes: the menu bar needs the AWT system fonts later.
    AwtFontPreload.start()
    val logFile = CiacolaLogging.install()
    CiacolaLogging.installUncaughtExceptionHandler()
    CiacolaLogging.logStartup(logFile)
    // Windows packages only: fixes the jar time that Expand-Archive and Explorer shift, so the next
    // start can use the AOT cache. It runs on a low-priority background thread.
    ShippedJarTimeRepair.start()
    StartupTrace.mark(StartupTrace.MAIN, mainEnteredAt)
    StudioHotReload.install()
    val smokeDirectory = System.getenv("DECK_VISUAL_SMOKE_DIR")
    // Enable native JDialog popups only for real desktop Studio/sidecar windows, not the
    // plain Compose smoke-capture window where LocalPopupRenderer stays DefaultPopupRenderer.
    if (smokeDirectory == null) {
        JewelFlags.useCustomPopupRenderer = true
    }
    // Decode + lock the initial deck, if there is one, before any composition exists: the store's snapshot
    // state must live in the global snapshot, never be created mid-composition from another thread.
    val host = if (smokeDirectory == null) {
        val openRequests = OpenFileRequests.fromArguments(args)
        StudioAppHost.start(resolveStoryboardWorkspaceRoot(), openRequests).also {
            StartupTrace.mark(StartupTrace.LAUNCH_RESOLVED)
            openRequests.listen()
            it.launch?.prewarmFontResolver()
        }
    } else {
        null
    }
    ciacolaApplication(smokeDirectory, host)
    host?.close()
    host?.restart?.let(StudioHotReload::relaunchIfRequested)
    CiacolaLogging.logExit()
    CiacolaLogging.shutdown()
    // application() would call exitProcess itself; doing it here lets the exit be logged first.
    exitProcess(0)
}

@OptIn(ExperimentalComposeUiApi::class)
private fun ciacolaApplication(smokeDirectory: String?, host: StudioAppHost?) = application(exitProcessOnExit = false) {
    val launch = host?.launch
    host?.KeepApplicationRunning()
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
    CompositionLocalProvider(LocalWindowExceptionHandlerFactory provides windowExceptionHandlerFactory, LocalStudioReducedMotion provides effectiveReducedMotion, provideWindowStateDir()) {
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
                        val restart = { StudioHotReload.requestRestart(); exitApplication() }
                        launch?.safeExit?.saveThenExit(exitScope, restart = true, restart) ?: restart()
                    },
                )
            }
            if (host != null && launch == null) {
                WelcomeWindow(host, onExitApplication = ::exitApplication)
            } else if (host != null && launch != null) key(launch) {
                CiacolaStudioApplication(
                    host = host,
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
    host: StudioAppHost,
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

    val resolvedDeckFilePath: String? = remember(deckSource, workspaceRoot) {
        resolveDeckFilePath(deckSource, workspaceRoot)
    }
    val deckStoryboardDir = remember(rootStoryboardDir, activeDeck.id, resolvedDeckFilePath) {
        reviewDirForDeckFile(rootStoryboardDir, activeDeck.id, resolvedDeckFilePath?.let { java.nio.file.Path.of(it) })
    }
    val reviewStore = remember(deckStoryboardDir, workspaceRoot) {
        ReviewCommentStore(deckStoryboardDir, agentWorkspaceFor(workspaceRoot, resolvedDeckFilePath), defaultDeckId = activeDeck.id, defaultDeckFilePath = resolvedDeckFilePath)
    }
    SideEffect {
        reviewStore.defaultDeckId = activeDeck.id
        reviewStore.defaultDeckFilePath = resolvedDeckFilePath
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
            onPublish = { entries ->
                publishCatalogEntries(entries)
                StartupTrace.mark(StartupTrace.CATALOG_READY)
            },
        )
    }
    val sessionOpenedExternalDecks = launch.openedExternalDecks
    val currentAvailableDecks: () -> List<DeckEntry> = {
        mergeDiscoveredAndExternalDecks(
            discovered = discoveredCatalogEntries,
            sessionOpenedExternalDecks = sessionOpenedExternalDecks,
        )
    }

    ActiveDeckFileSyncEffect(fileSync, activeSession.documentSync)
    DisposableEffect(Unit) {
        onDispose {
            switchJob?.cancel()
            catalogRefreshCoordinator.cancelAll()
        }
    }

    val syncController: DocumentSyncController? = rememberDocumentSyncController(store, fileSync, activeDeck, activeSession.documentCopy)

    val currentDoc = store.document
    val deckKey = remember(activeDeck.id, activeDeck.externalFilePath) { sessionKeyFor(activeDeck) }
    val deckTheme = rememberStudioDeckTheme(rootStoryboardDir, deckKey, store)
    val resolvedThemeName = deckTheme.name
    val themeController = deckTheme.controller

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

    val timelineController = remember(store, activeDeck.id) {
        DocumentTimelineController(
            store = store,
            specimens = activeSpecimens,
            themeNameProvider = { themeController.activeThemeName.ifBlank { store.document.defaultTheme } },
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
        ).also {
            // Set up once on the new workspace, before anything reads it.
            it.isPresenterVisibleProvider = isPresenterVisibleProvider
            dev.sebastiano.ciacola.studio.bindInspectorLayoutPersistence(it, rootStoryboardDir)
            dev.sebastiano.ciacola.studio.bindWarmUpNoticePersistence(it, rootStoryboardDir)
        }
    }.also {
        it.swapControllers(store, timelineController, elementController, themeController, lintController, syncController, keyboardController)
    }
    SideEffect { studioWorkspace.bindControllerHooks().also { studioWorkspace.reviewStore = reviewStore } }
    // Studio's window-global commands, bound in every window that serves them (#329).
    val studioCommandKeys = remember(studioWorkspace) { Modifier.studioCommandBindings(studioWorkspace) }
    val insightsController = dev.sebastiano.ciacola.studio.rememberStudioInsightsController(lintController, studioWorkspace)
    LaunchedEffect(timelineController, resolvedThemeName, studioWorkspace.isTimelineBackgroundSyncPaused) {
        if (!studioWorkspace.isTimelineBackgroundSyncPaused) timelineController.refreshSnapshot()
    }

    val assetsRootDir: String? = remember(deckSource, activeDeck) { resolveDeckAssetsRootDir(deckSource, activeDeck.assetsResourceDir) }
    dev.sebastiano.ciacola.studio.ActiveDeckAssetReloadEffect(store, deckSource, assetsRootDir) { !studioWorkspace.isStageShownToAudience && exportActionsHolder?.isExporting?.invoke() != true }
    val deckFontsDir: String? = remember(deckSource) { resolveDeckFontsDir(deckSource) }
    WireStudioFontAxisCatalog(store, deckSource, elementController, themeController, timelineController, studioWorkspace.fontSheets, assetsRootDir)
    dev.sebastiano.ciacola.studio.BindEffectPreviewRenderer(timelineController)
    dev.sebastiano.ciacola.studio.rememberStudioVisualCritique(insightsController, activeSpecimens, assetsRootDir, deckFontsDir, activeDeck.id, resolvedDeckFilePath, resolvedThemeName)

    // Free-running ambient loop clock for Show Mode or Edit-mode live loop preview. Every window that
    // shows loops ticks it from its own frame clock: the Story window (freeClockWindow) and the
    // Presenter window (presenterClockTicker), so loops keep moving while either one is drawing.
    val liveLoopsActive = isLiveLoopPreviewActive(studioWorkspace.isStudioOnStage, timelineController)
    val freeLoopClock = rememberFreeLoopClock(activeDeck.id)
    val freeClockState = freeLoopClock.millis
    val loopClockAnimates =
        !ambientLoopsPaused && !effectiveReducedMotion && (!studioWorkspace.isStudioOnStage || liveLoopsActive)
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
        // Stays on the slide on stage, by its id, when the deck file changes on disk.
        rememberDocumentAnimatic(liveStoryboard, currentDoc)
    }
    SideEffect {
        animaticRef[0] = animatic
        renderPipelines.animaticBox.animatic = animatic
    }

    TimelineAnimaticSyncEffects(
        timelineController = timelineController,
        animatic = animatic,
        appScope = appScope,
        paused = studioWorkspace.isTimelineBackgroundSyncPaused,
        pendingSlideJump = studioWorkspace.pendingSlideJump,
        reducedMotion = effectiveReducedMotion,
    )

    // Presentation warm-up: draws every beat and transition in the background while the deck is open
    // in Studio, so the first play of each transition while presenting has fewer slow frames.
    var warmUpEnabled by remember(rootStoryboardDir) { mutableStateOf(loadPresentationWarmUpEnabled(rootStoryboardDir)) }
    val presentScreenMemory = remember(appScope, rootStoryboardDir) { dev.sebastiano.ciacola.studio.SessionPresentScreenMemory(rootStoryboardDir, appScope) }
    val presentationWarmUp = rememberPresentationWarmUp(
        animatic = animatic,
        enabled = warmUpEnabled,
        presenting = studioWorkspace.mode == dev.sebastiano.ciacola.studio.StudioMode.Present,
        contentVersion = store.revision to themeController.activeThemeName,
        sceneKey = remember(store.document, themeController.activeThemeName, assetsRootDir) {
            presentationWarmUpSceneKey(store.document, themeController.activeThemeName) { dev.sebastiano.ciacola.document.render.DocumentImageReloads.of(store.document.id, it, assetsRootDir) }
        },
        mode = { studioWorkspace.mode },
        hasSelection = { elementController.selectedNodeIds.isNotEmpty() },
        gestureActive = { studioWorkspace.hasAnyActiveGesture },
        warmStoryboard = renderPipelines.warmUpStoryboard,
        presentScreenMemory = presentScreenMemory,
        deckSession = activeSession.loadToken,
    )

    StageAutoAdvanceEffect(
        animatic, renderPipelines.liveSession,
        presenter = { presenterWindowHolder?.controller },
        workspace = studioWorkspace,
        isScrubbing = timelineController.hasActiveGesture || timelineController.isScrubbingRuler,
    )

    DeckSessionNavigationEffect(
        controller = launch.sessionNavigation,
        animatic = animatic,
        document = currentDoc,
        deckId = deckKey,
        restoreOnEnter = deckSwitchCount == 0,
    )

    // Guarded close & deck-switch flow.
    var pendingCloseAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    // `true` while a switch/quit flush is in flight; speaker-note editing is disabled meanwhile.
    var closingDeckTransition by remember { mutableStateOf(false) }
    val notesGuard = remember(studioWorkspace) { RefusedNotesGuard(studioWorkspace) { presenterWindowHolder?.controller } }
    // A switch, open or quit is in progress, including while an unsaved-changes prompt is open. Typed
    // text was flushed before it began, so neither the Presenter's notes nor any Studio text field
    // takes new text until the leave completes or is cancelled.
    val leavingDeck: () -> Boolean = remember(syncController, notesGuard) {
        {
            switchingToDeckId != null || closingDeckTransition || notesGuard.isAsking ||
                (syncController != null && syncController.closeGuard !is CloseGuardState.Idle)
        }
    }
    SideEffect { studioWorkspace.pendingTextEdits.leavingProvider = leavingDeck }
    SideEffect { launch.safeExit.bindTypedText(notesGuard) }

    fun keepActiveDeck(target: DeckEntry, decksDirOverride: String?, fromFilePicker: Boolean): Boolean = keepOpenDeck(
        target = target,
        sessions = sessions,
        isSwitching = switchingToDeckId != null,
        decksDirProperty = decksDirOverride ?: System.getProperty(DECKS_DIR_SYSTEM_PROPERTY),
        fromFilePicker = fromFilePicker,
    ) {
        switchJob?.cancel()
        switchingToDeckId = null
    }

    fun performSwitchToDeck(target: DeckEntry, decksDirOverride: String? = null, fromFilePicker: Boolean = false) {
        if (keepActiveDeck(target, decksDirOverride, fromFilePicker)) return
        if (target.id == switchingToDeckId && target.externalFilePath == null) return
        switchJob?.cancel()
        val token = sessions.nextSwitchToken()
        val outgoingRevision = store.revision
        val outgoingDirty = store.isDirty
        switchingToDeckId = target.id
        deckSwitchTimer.markRequested(activeSession.entry.id, target.id)
        switchJob = appScope.launch {
            // The opened deck until Studio shows it. Its file lock is released on every other way out.
            var unusedSession: ActiveDeckSession? = null
            try {
                val nextSession = preOpenDeckSession(
                    entry = target,
                    recoveryRootDir = recoveryRootDir,
                    loadToken = token,
                    decksDirProperty = decksDirOverride ?: System.getProperty(DECKS_DIR_SYSTEM_PROPERTY),
                )
                unusedSession = nextSession
                deckSwitchTimer.markPreOpened()
                if (!sessions.isLatestSwitchToken(token)) return@launch
                if (notesGuard.asksBeforeLeaving { performSwitchToDeck(target, decksDirOverride, fromFilePicker) }) return@launch
                if (!flushOutgoingBeforeSwap(syncController, outgoingRevision, outgoingDirty)) {
                    pendingCloseAction = { performSwitchToDeck(target, decksDirOverride, fromFilePicker) }
                    return@launch
                }
                if (!sessions.isLatestSwitchToken(token)) return@launch
                elementController.selectNode(null)
                timelineController.clearSelection()
                keyboardController.exitInteractive()
                reviewStageCoordinator.preferredTargetNodeId = null
                reviewStageCoordinator.dismissActivePopups()
                presenterWindowHolder?.controller?.cancelEditingNotes()
                sessions.switchTo(nextSession) { switchingToDeckId = null }
                unusedSession = null
                awaitNextDrawnFrame()
                deckSwitchTimer.markFirstFrameDrawn()
            } catch (c: CancellationException) {
                throw c
            } catch (t: Throwable) {
                studioWorkspace.showDeckOpenFailed(target.title, t)
            } finally {
                unusedSession?.closeFiles()
                if (sessions.isLatestSwitchToken(token)) switchingToDeckId = null
            }
        }
    }

    fun requestSwitchToDeck(target: DeckEntry, decksDirOverride: String? = null, fromFilePicker: Boolean = false) {
        if (keepActiveDeck(target, decksDirOverride, fromFilePicker)) return
        if (target.id == switchingToDeckId && target.externalFilePath == null) return
        // Ends gestures and saves typed text BEFORE flushing/closing. It asks first when the deck refuses typed notes.
        notesGuard.leaveDeck {
            val sync = syncController
            if (sync != null) {
                val action = { performSwitchToDeck(target, decksDirOverride, fromFilePicker) }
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
                performSwitchToDeck(target, decksDirOverride, fromFilePicker)
            }
        }
    }

    fun openChosenDeck(entry: DeckEntry) {
        if (keepActiveDeck(entry, decksDirOverride = null, fromFilePicker = true)) return
        val listed = listChosenDeck(entry, activeSession.entry, discoveredCatalogEntries, sessionOpenedExternalDecks)
        requestSwitchToDeck(listed, fromFilePicker = true)
    }
    fun requestOpenDeckFile() {
        val file = pickDeckJsonFile() ?: return
        appScope.launch {
            val entry = withContext(Dispatchers.IO) { externalDeckEntryFor(file) }
            studioWorkspace.chosenDeckEntry(file, entry)?.let(::openChosenDeck)
        }
    }
    BindNoUsableDeck(studioWorkspace.deckFallback, activeSession, ::requestOpenDeckFile, { requestSwitchToDeck(it) }) {
        host.onDeckLoaded(it, activeSession)
        if (deckSwitchCount > 0 || launch.firstDeckWasChosen) persistActiveDeck(rootStoryboardDir, it, discoveredCatalogEntries)
    }

    val latestReviewStore by rememberUpdatedState(reviewStore)
    fun leaveWithReviewFlush(onLeft: () -> Unit) {
        appScope.launch {
            latestReviewStore.closeAndAwait(timeoutMs = 1_500L)
            onLeft()
        }
    }

    // Saves the deck, then calls [onLeft]: the app quits, or Close Deck goes back to the welcome window.
    fun requestLeaveDeck(onLeft: () -> Unit) {
        // A stuck Studio composition cannot show the close-hold dialog: save from outside it instead.
        if (StudioHotReload.isActive && HotReloadCompositionRecovery.currentErrors().isNotEmpty()) {
            return launch.safeExit.saveThenExit(appScope, restart = false, onLeft)
        }
        // Ends gestures and saves typed text BEFORE flushing/closing. It asks first when the deck refuses typed notes.
        notesGuard.leaveDeck {
            val sync = syncController
            if (sync != null) {
                pendingCloseAction = { leaveWithReviewFlush(onLeft) }
                closingDeckTransition = true
                appScope.launch {
                    try {
                        sync.requestClose(onAllowClose = {
                            pendingCloseAction = null
                            leaveWithReviewFlush(onLeft)
                        })
                    } finally {
                        closingDeckTransition = false
                    }
                }
            } else {
                leaveWithReviewFlush(onLeft)
            }
        }
    }
    fun requestExitApplication() = requestLeaveDeck(onExitApplication)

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

    // One lambda for the whole session: the plain fields it is handed to never keep an old one (#228).
    val isAnyTextInputActive = rememberLatestProvider {
        isStudioTextInputActive(textInputTracker, elementController, reviewStageCoordinator, presenterWindowHolder?.controller)
    }
    val selectDeckByIndex: (Int) -> Unit = { idx ->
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
        onSelectMotionMode = onSelectMotionMode,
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
    val lintWindow = rememberStudioDeckLintWindow(
        controller = lintController,
        insightsController = insightsController,
        workspace = studioWorkspace,
        isDarkProvider = { isDarkTheme },
        currentSlideIndexProvider = {
            animatic.presentedDocumentSlideIndex(store.document, activeNonSkipped) ?: animatic.presentedLocation().first
        },
        onJumpToIssue = { issue ->
            dev.sebastiano.ciacola.studio.selectLintIssueOnStage(issue, animatic, studioWorkspace, store.document, appScope)
        },
        commandBindings = studioCommandKeys,
        onSendToReview = sendIssueToReview,
        onRestoreStageFocus = { runCatching { reviewStageCoordinator.stageFocusRequester.requestFocus() } },
    ).also { lintWindowRef.carryVisibilityTo(it) }
    SideEffect { lintWindowRef.current = lintWindow }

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

    // Side windows and overlays close on the mode change itself (StudioModeSurfaces).
    fun closeAuthoringChrome() = closeStudioAuthoringChrome(timelineWindow, elementController, reviewStageCoordinator)

    val presenterWindow = rememberMainPresenterWindow(
        animatic = animatic,
        store = store,
        activeDeck = activeDeck,
        currentPreset = currentPreset,
        studioWorkspace = studioWorkspace,
        elementController = elementController,
        reviewStageCoordinator = reviewStageCoordinator,
        keyboardController = keyboardController,
        textInputTracker = textInputTracker,
        timelineWindow = timelineWindow,
        presenterWindowProvider = { presenterWindowHolder },
        previewStoryboardProvider = renderPipelines.presenterCurrentStoryboard?.let { sb -> { sb } },
        nextPreviewStoryboardProvider = renderPipelines.presenterNextStoryboard?.let { sb -> { sb } },
        notesEditingBlockedProvider = leavingDeck, // No new note edits mid switch/quit (drafts commit first).
        initialNotesFontSizeSp = remember(rootStoryboardDir) { loadPersistedPresenterNotesFontSizeSp(rootStoryboardDir) },
        onNotesFontSizeChanged = remember(appScope, rootStoryboardDir) {
            createDebouncedNotesFontSizeSaver(appScope, rootStoryboardDir)
        },
        presentScreenMemory = presentScreenMemory,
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
    dev.sebastiano.ciacola.studio.KeepDisplayAwakeDuringShow(studioWorkspace)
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
    BindStudioRootCallbacks(
        studioWorkspace, reviewStageCoordinator, stageInspectionRegistry, reviewWindowRef, themeWindow, lintWindow,
        presenterWindowProvider = { presenterWindowHolder }, isAnyTextInputActive = isAnyTextInputActive,
        documentRevision = { store.revision }, onSelectDeckByIndex = selectDeckByIndex,
        closeAuthoringChrome = ::closeAuthoringChrome, restoreStageFocus = restoreStageFocus, appScope = appScope,
    )

    val deckFiles = studioDeckFileCommands(
        host, studioWorkspace, appScope, openFile = { (sessions.active.source as? DeckSource.File)?.place },
        openDeck = ::openChosenDeck, closeDeck = { requestLeaveDeck(host::closeDeck) },
    )
    val studioCommands = StudioMenuActions(
        onOpenDeck = ::requestOpenDeckFile,
        onExportPdf = { exportWithTypedText(studioWorkspace, exportActionsHolder) { it.exportPdf() } },
        onExportVideo = { exportWithTypedText(studioWorkspace, exportActionsHolder) { it.exportVideo() } },
        onExportSlideImage = { exportWithTypedText(studioWorkspace, exportActionsHolder) { requestCurrentSlideImageExport(it, animatic, store.document, store.document.title.ifBlank { activeDeck.title }) } },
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
        canOpenRecoveryCopy = { syncController?.isBusy == false },
        onOpenRecoveryCopy = { openRecoveryPickerWithTypedText(studioWorkspace, syncController) },
        deckFiles = deckFiles,
    )
    val shellWindow = rememberStudioShellWindow(
        workspace = studioWorkspace,
        appBar = {
            PresentedLocationScope(animatic) { sceneIndex, beatIndex ->
                StudioAppBarHost(
                    workspace = studioWorkspace,
                    breadcrumb = formatStudioBreadcrumb(currentDoc, sceneIndex, beatIndex, activeSpecimens),
                    presenterOpen = presenterWindow.visible,
                    onTogglePresenter = { presenterWindow.visible = !presenterWindow.visible },
                    commands = studioCommands,
                    insightsScope = appScope,
                    reviewStore = reviewStore,
                    onOpenReviewPanel = { reviewWindowRef.current?.openPanel() },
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
            StudioDeckThemeDialog(studioWorkspace, ::pickDeckFileForCopyThemes, ::pickCodeSchemeFile)
        },
        insightsSheet = {
            dev.sebastiano.ciacola.studio.StudioInsightsSettingsDialog(
                insightsController, appScope, { studioWorkspace.closeInsightsSettings() },
                currentSlideIndexProvider = {
                    animatic.presentedDocumentSlideIndex(store.document, activeNonSkipped) ?: animatic.presentedIndex.sceneIndex.coerceAtLeast(0)
                },
            )
        },
        issuesDock = if (timelineWindow.dockedInStoryWindow) null else {
            { StudioIssuesDock(studioWorkspace, animatic, appScope, onSendToReview = sendIssueToReview) }
        },
    )
    SideEffect { shellWindow.warmUp = presentationWarmUp }

    val deckMenuWindow = rememberDeckMenuWindow(
        activeDeckProvider = { activeDeck },
        onSelectDeck = { requestSwitchToDeck(it) },
        animaticProvider = { animatic },
        isTextInputActiveProvider = isAnyTextInputActive,
        isStudioOpenProvider = { studioWorkspace.isStudioOnStage },
        keyboardController = keyboardController,
        onBeforeNavigate = { presenterWindowHolder?.controller?.clearCurtain() },
        shortcutBindings = rememberStoryShortcutBindings(studioWorkspace, presenterWindow, { animaticRef[0] }, appScope),
        entries = currentAvailableDecks(),
        entriesProvider = { currentAvailableDecks() },
    )

    val syncGateWindow = rememberDocumentSyncGateWindow(
        syncController = syncController,
        store = store,
        onAllowClose = {
            val action = pendingCloseAction ?: { leaveWithReviewFlush(onExitApplication) }
            pendingCloseAction = null
            action()
        },
        // Sync notices about the agent's edits hide only while the stage is in front of an audience.
        isAudiencePresentingProvider = studioWorkspace.stageShownToAudienceProvider,
        dialogs = { RefusedNotesDialogHost(notesGuard) },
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
