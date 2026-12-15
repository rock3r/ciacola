@file:OptIn(org.jetbrains.jewel.foundation.ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import dev.sebastiano.ciacola.ui.shortcut.LocalStudioFocusRegionTracker
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.ApplicationScope
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.bnorm.storyboard.plus
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.DeckTextRendererProvider
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.resolveInsightsIgnoreStore
import dev.sebastiano.ciacola.discoverEntries
import dev.sebastiano.ciacola.document.DeckDisplayNames
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DefaultMagicTextV2Renderer
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.inspector.LocalStageDragPreview
import dev.sebastiano.ciacola.inspector.LocalStageInspectionRegistry
import dev.sebastiano.ciacola.inspector.LocalStageInteractiveRegistry
import dev.sebastiano.ciacola.inspector.StageDragPreview
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.StageInteractiveRegistry
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.sync.DocumentSyncController
import dev.sebastiano.ciacola.presenter.PresenterWindow
import dev.sebastiano.ciacola.presenter.rememberPresenterWindow
import dev.sebastiano.ciacola.review.LocalReviewAgentRequester
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.SlideReviewWindow
import dev.sebastiano.ciacola.review.rememberReviewStageCoordinator
import dev.sebastiano.ciacola.review.rememberSlideReviewWindow
import dev.sebastiano.ciacola.studio.DeckSwitcherDropdown
import dev.sebastiano.ciacola.studio.DocumentSpeakerNotesMemo
import dev.sebastiano.ciacola.studio.StudioAppBarHost
import dev.sebastiano.ciacola.studio.StudioBottomDockTabStrip
import dev.sebastiano.ciacola.studio.StudioBottomIssuesDockBody
import dev.sebastiano.ciacola.studio.StudioBottomIssuesDockHeaderTrailing
import dev.sebastiano.ciacola.studio.StudioIssuesDock
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.studio.StudioThemeSheet
import dev.sebastiano.ciacola.studio.StudioUnifiedInspectorPane
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.StudioWorkspaceSyncEffects
import dev.sebastiano.ciacola.studio.TimelineAnimaticSyncEffects
import dev.sebastiano.ciacola.studio.buildPerThumbnailOverviewStoryboard
import dev.sebastiano.ciacola.studio.formatStudioBreadcrumb
import dev.sebastiano.ciacola.studio.loadPersistedInspectorWidthDp
import dev.sebastiano.ciacola.studio.persistActiveDeckId
import dev.sebastiano.ciacola.studio.persistInspectorWidthDp
import dev.sebastiano.ciacola.studio.presentedLocation
import dev.sebastiano.ciacola.studio.rememberDeckMenuWindow
import dev.sebastiano.ciacola.studio.rememberDocumentSyncGateWindow
import dev.sebastiano.ciacola.studio.rememberStudioShellWindow
import dev.sebastiano.ciacola.studio.saveSpeakerNote
import dev.sebastiano.ciacola.studio.stagePressTakesKeyboard
import dev.sebastiano.ciacola.studio.storyboardDirForDeck
import dev.sebastiano.ciacola.studio.studioCommandBindings
import dev.sebastiano.ciacola.studio.studioStageBindings
import dev.sebastiano.ciacola.studio.warmup.presentationWarmUpSceneKey
import dev.sebastiano.ciacola.studio.warmup.rememberPresentationWarmUp
import dev.sebastiano.ciacola.studio.wireAskAgent
import dev.sebastiano.ciacola.theme.DeckHostTheme
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.theme.DeckThemes
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.LocalStudioMotion
import dev.sebastiano.ciacola.ui.LocalStudioReducedMotion
import dev.sebastiano.ciacola.ui.StudioMotion
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import java.nio.file.Files

/**
 * The QA Studio application that [launchStudio] runs on its host thread. It wires the same
 * controllers, windows and callbacks as the app's Studio root in `Main.kt`, and publishes them
 * through [refs] so [QaStudio] can reach them.
 *
 * It is not restartable, so its state reads recompose the `application` content, as they did when
 * this code was written inline there.
 */
@Composable
@NonRestartableComposable
internal fun ApplicationScope.QaStudioApplication(options: QaStudioLaunchOptions, refs: QaStudioHostRefs) {
    with(options) {
        with(refs) {
            exitAppRef.set(::exitApplication)
            val appScope = rememberCoroutineScope()
            var activePreset by remember { mutableStateOf(preset) }
            presetHolder.set(activePreset)

            var activeDeckId by remember { mutableStateOf(initialDeckId) }
            val activeDeck = remember(activeDeckId) { DeckCatalog.byId(activeDeckId) }
            activeDeckHolder.set(activeDeck)
            val deckStoryboardDir = remember(storyboardDir, activeDeck.id) {
                storyboardDirForDeck(storyboardDir, activeDeck.id)
            }

            val deckSource = remember(activeDeck.id, decksDir) { qaDeckSource(activeDeck, decksDir) }
            val resolvedAssetsRootDir = remember(deckSource, activeDeck.id) { qaAssetsRootDir(deckSource, activeDeck) }

            val (initialDoc, activeSpecimens) = remember(activeDeck.id, documentFactory, deckSource) {
                qaInitialDocument(activeDeck, documentFactory, deckSource)
            }

            val store = remember(activeDeck.id, deckSource) {
                DeckDocumentStore(
                    initialDocument = initialDoc,
                    initialLoad = DeckLoadState.Loaded,
                )
            }.also(storeRef::set)

            val fileSync = remember(activeDeck.id, deckSource, store) {
                if (deckSource is DeckSource.File) {
                    val recoveryDir = tempRoot.resolve("recovery").also { Files.createDirectories(it) }
                    DeckFileSync(
                        targetFile = deckSource.file,
                        recoveryRootDir = recoveryDir,
                        store = store,
                        specimenRegistry = activeDeck.specimens,
                    )
                } else {
                    null
                }
            }
            LaunchedEffect(fileSync) {
                if (fileSync != null) {
                    fileSync.open()
                    fileSync.startBackgroundSync(this)
                }
            }
            DisposableEffect(fileSync) {
                onDispose { fileSync?.close() }
            }
            val syncController = remember(store, fileSync, activeDeck.id) {
                fileSync?.let { sync ->
                    DocumentSyncController(
                        store = store,
                        fileSync = sync,
                    )
                }
            }

            val reviewStore = remember(deckStoryboardDir, tempRoot) {
                ReviewCommentStore(storyboardDir = deckStoryboardDir, workspaceRoot = tempRoot)
            }.also(reviewStoreRef::set)
            // A deck switch replaces the store; close the one it replaces, as Main does (#288).
            DisposableEffect(reviewStore) { onDispose { reviewStore.close() } }

            val textInputTracker = remember { AuthoringTextInputFocusTracker() }.also(textInputTrackerRef::set)
            val stageInspectionRegistry = remember(activeDeck.id) { StageInspectionRegistry() }.also(inspectionRegistryRef::set)
            val stageInteractiveRegistry = remember(activeDeck.id) { StageInteractiveRegistry() }
            val stageDragPreview = remember(activeDeck.id) { StageDragPreview() }
            val keyboardController = remember(activeDeck.id) { DocumentKeyboardCaptureController() }
            val reviewStageCoordinator = rememberReviewStageCoordinator().also(reviewRef::set)

            val initialThemeName = if (useDeckDefaultTheme) {
                store.document.defaultTheme
            } else if (activePreset == DeckThemePreset.KeynoteLight) {
                if ("light" in store.document.themes) "light" else store.document.defaultTheme
            } else {
                if ("dark" in store.document.themes) "dark" else store.document.defaultTheme
            }

            val themeController = remember(store) {
                DocumentThemeInspectorController(
                    store = store,
                    initialThemeName = initialThemeName,
                )
            }.also(themeControllerRef::set)

            presetSetterRef.set { next ->
                presetHolder.set(next)
                activePreset = next
                val targetName = if (next == DeckThemePreset.KeynoteLight) "light" else "dark"
                if (targetName in store.document.themes) {
                    themeController.selectTheme(targetName)
                }
            }

            val elementController = remember(store, activeSpecimens) {
                DocumentElementInspectorController(
                    store = store,
                    specimens = activeSpecimens,
                )
            }.also(elementControllerRef::set)

            val lintController = remember(store, activeSpecimens, deckSource) {
                DocumentDeckLintController(
                    store = store,
                    specimens = activeSpecimens,
                    deckDir = (deckSource as? DeckSource.File)?.file?.parent,
                    ignoreStore = deckSource?.resolveInsightsIgnoreStore(),
                )
            }.also(lintControllerRef::set)
            DisposableEffect(lintController) {
                onDispose { lintController.close() }
            }

            val timelineController = remember(store, activeSpecimens) {
                DocumentTimelineController(
                    store = store,
                    specimens = activeSpecimens,
                    themeNameProvider = { themeController.activeThemeName },
                    reducedMotionProvider = { reducedMotion },
                )
            }.also(controllerRef::set)
            // As in the app: effect and transition pickers draw previews with the real renderer.
            dev.sebastiano.ciacola.studio.BindEffectPreviewRenderer(timelineController)
            // As in the app: the inspectors read font axes from the renderer's font resolver.
            dev.sebastiano.ciacola.WireStudioFontAxisCatalog(store, deckSource, elementController, themeController, timelineController)

            val studioWorkspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = timelineController,
                    elementController = elementController,
                    themeController = themeController,
                    lintController = lintController,
                    initialInspectorWidthDp = loadPersistedInspectorWidthDp(storyboardDir),
                ).apply {
                    val resolvedInitialMode = initialMode
                        ?: if (timelineDocked || timelineDetached) StudioMode.Edit else StudioMode.Present
                    if (resolvedInitialMode == StudioMode.Present) {
                        markPresentMode()
                    }
                }
            }.also { ws ->
                ws.updateBindings(
                    newStore = store,
                    newTimelineController = timelineController,
                    newElementController = elementController,
                    newThemeController = themeController,
                    newLintController = lintController,
                    newSyncController = syncController,
                )
                ws.onInspectorWidthPersisted = { widthDp ->
                    persistInspectorWidthDp(storyboardDir, widthDp)
                }
                workspaceRef.set(ws)
            }

            var freeClockMs by remember(activeDeck.id) { mutableLongStateOf(0L) }
            val animateFreeLoops = !studioWorkspace.isStudioOpen
            LaunchedEffect(activeDeck.id, animateFreeLoops) {
                if (!animateFreeLoops) return@LaunchedEffect
                var prevNanos = -1L
                while (true) {
                    withFrameNanos { now ->
                        if (prevNanos >= 0L) {
                            freeClockMs += ((now - prevNanos) / 1_000_000L).coerceAtLeast(0L)
                        }
                        prevNanos = now
                    }
                }
            }

            val presentSession = remember(store) {
                RenderSession.forPresent(
                    store = store,
                    freeClockMillis = { freeClockMs },
                    masterPlayheadMillis = {
                        if (studioWorkspace.isStudioOpen) timelineController.playheadMs.toLong() else null
                    },
                )
            }

            val overlayAnimaticRef = remember { arrayOfNulls<Animatic>(1) }
            val directEditStageDecorator = remember(
                elementController,
                timelineController,
                lintController,
                studioWorkspace,
                reviewStageCoordinator,
            ) {
                qaDirectEditStageDecorator(
                    store = store,
                    elementController = elementController,
                    timelineController = timelineController,
                    lintController = lintController,
                    studioWorkspace = studioWorkspace,
                    reviewStageCoordinator = reviewStageCoordinator,
                    overlayAnimaticRef = overlayAnimaticRef,
                    appScope = appScope,
                )
            }

            val combinedStageDecorator = remember(
                stageInspectionRegistry,
                reviewStageCoordinator,
                directEditStageDecorator,
            ) {
                ContentDecorator { inner ->
                    CompositionLocalProvider(
                        LocalStageInspectionRegistry provides stageInspectionRegistry,
                    ) {
                        (reviewStageCoordinator.stageDecorator + directEditStageDecorator).decorate(inner)
                    }
                }
            }

            val storyboard = rememberDocumentStoryboard(
                session = presentSession,
                config = DocumentRenderConfig(
                    themeName = themeController.activeThemeName,
                    specimens = activeSpecimens,
                    assetsRootDir = resolvedAssetsRootDir,
                    isEditMode = studioWorkspace.isStudioOpen,
                    keyboardController = keyboardController,
                    onNodeClick = { _, nodeId ->
                        if (studioWorkspace.isElementPickingEnabled) {
                            elementController.selectNode(nodeId)
                        }
                    },
                    onNodeDoubleClick = { _, nodeId ->
                        if (studioWorkspace.isElementPickingEnabled) {
                            elementController.startInlineTextEdit(nodeId)
                        }
                    },
                    stageDecorator = combinedStageDecorator,
                ),
            )

            val stillConfig = DocumentRenderConfig(
                themeName = themeController.activeThemeName,
                specimens = activeSpecimens,
                assetsRootDir = resolvedAssetsRootDir,
                isEditMode = false,
                keyboardController = null,
                stageDecorator = ContentDecorator.None,
            )
            var committedOverviewDoc by remember(activeDeck.id) { mutableStateOf(store.document) }
            LaunchedEffect(store.document, store.hasOpenTransaction) {
                if (!store.hasOpenTransaction) {
                    committedOverviewDoc = store.document
                }
            }
            val presenterCurrentSession = remember(store, activeDeck.id) {
                qaPresenterPreviewSession(store, studioWorkspace, timelineController) { freeClockMs }
            }
            val presenterNextSession = remember(store, activeDeck.id) {
                qaPresenterPreviewSession(store, studioWorkspace, timelineController) { freeClockMs }
            }
            val overviewStoryboard = remember(committedOverviewDoc, stillConfig) {
                buildPerThumbnailOverviewStoryboard(
                    frozenDoc = committedOverviewDoc,
                    config = stillConfig,
                )
            }
            val presenterCurrentStoryboard = rememberDocumentStoryboard(
                session = presenterCurrentSession,
                config = stillConfig,
            )
            val presenterNextStoryboard = rememberDocumentStoryboard(
                session = presenterNextSession,
                config = stillConfig,
            )

            val animatic = key(activeDeck.id) {
                rememberAnimatic(
                    initialIndex = Storyboard.Index(0, 0),
                    storyboard = { storyboard },
                )
            }.also {
                animaticRef.set(it)
                overlayAnimaticRef[0] = it
            }

            TimelineAnimaticSyncEffects(
                timelineController = timelineController,
                animatic = animatic,
                appScope = appScope,
                paused = studioWorkspace.isTimelineBackgroundSyncPaused,
                pendingSlideJump = studioWorkspace.pendingSlideJump,
            )

            var studioWindowHolder by remember { mutableStateOf<DocumentTimelineWindow?>(null) }
            var presenterWinHolder by remember { mutableStateOf<PresenterWindow?>(null) }

            fun switchToDeck(target: DeckEntry) {
                if (target.id == activeDeckId) return
                elementController.cancelInlineTextEdit()
                elementController.selectNode(null)
                timelineController.clearSelection()
                reviewStageCoordinator.dismissActivePopups()
                persistActiveDeckId(storyboardDir, target.id)
                activeDeckHolder.set(target)
                activeDeckId = target.id
            }
            deckSwitcherRef.set(::switchToDeck)

            val isAnyTextInputActive = {
                textInputTracker.hasFocusedTextInput ||
                    elementController.textInputHasFocus ||
                    elementController.inlineEditingNodeId != null ||
                    reviewStageCoordinator.pendingSelection != null ||
                    reviewStageCoordinator.selectedPinCommentId != null ||
                    presenterWinHolder?.controller?.jumpDialogOpen == true ||
                    presenterWinHolder?.controller?.isEditingNotes == true
            }
            studioWorkspace.isTextInputActiveProvider = isAnyTextInputActive
            studioWorkspace.onTogglePresenter = {
                presenterWinHolder?.let { it.visible = !it.visible }
            }
            studioWorkspace.onToggleDetachedTimeline = {
                studioWindowHolder?.let { tw ->
                    val next = !tw.detachedWindowVisible
                    if (next) tw.dockedInStoryWindow = false
                    tw.detachedWindowVisible = next
                }
            }
            studioWorkspace.onSelectDeckByIndex = { idx ->
                DeckCatalog.discoverEntries(decksDir).getOrNull(idx)?.let(::switchToDeck)
            }
            studioWorkspace.isStageFocusedProvider = { reviewStageCoordinator.stageHasFocus }
            studioWorkspace.isStageOverlayFocusedProvider = { reviewStageCoordinator.stageOverlayHasFocus }
            // As in the app (wireReviewAndWorkspaceCallbacks): a stage press takes the keyboard back.
            reviewStageCoordinator.claimFocusOnPressProvider = {
                stagePressTakesKeyboard(studioWorkspace, reviewStageCoordinator)
            }
            // As in the app: "Ask Agent…" (stage selection, timeline bar or beat tick) opens the review composer.
            wireAskAgent(studioWorkspace, reviewStageCoordinator, appScope) { animatic }
            studioWorkspace.inlineEditBlockedProvider = {
                studioWorkspace.themeSheetOpen || reviewStageCoordinator.inspectModeEnabled ||
                    reviewStageCoordinator.pendingSelection != null || reviewStageCoordinator.selectedPinCommentId != null
            }

            val activeNonSkipped = remember(store.document) {
                store.document.slides.filterNot { it.skipped }
            }
            val (activeSceneIndex, activeBeatIndex) = animatic.presentedLocation()
            val activeSlideIdForSync = activeNonSkipped.getOrNull(activeSceneIndex)?.id
            val isPresenterVisibleProvider = remember { { presenterWinHolder?.visible == true } }
            studioWorkspace.isPresenterVisibleProvider = isPresenterVisibleProvider
            // As in Main: only a stage in front of an audience hides agent feedback.
            reviewStageCoordinator.isAudiencePresentingProvider = studioWorkspace.stageShownToAudienceProvider
            StudioWorkspaceSyncEffects(
                workspace = studioWorkspace,
                activeSlideId = activeSlideIdForSync,
                activeBeatIndex = activeBeatIndex,
                animatic = animatic,
                activeSceneIndex = activeSceneIndex,
                lintResumeScope = appScope,
            )
            reviewStageCoordinator.offStageNodeIdsProvider = { stageInspectionRegistry.offStageIds }
            reviewStageCoordinator.fallbackNodeIdResolver = { stagePoint, dragRect ->
                stageInspectionRegistry.nodes.values
                    .filter { snap ->
                        snap.elementId !in stageInspectionRegistry.offStageIds &&
                            snap.effectiveAlpha > 0.01f &&
                            snap.stageBounds.width > 0f &&
                            snap.stageBounds.height > 0f &&
                            if (dragRect != null) snap.stageBounds.overlaps(dragRect) else snap.stageBounds.contains(stagePoint)
                    }
                    .minByOrNull { it.stageBounds.width * it.stageBounds.height }
                    ?.elementId
            }
            val resolvedDeckFilePath = remember(deckSource) {
                when (deckSource) {
                    is DeckSource.File -> deckSource.file.toAbsolutePath().normalize().toString()
                    is DeckSource.Resource -> deckSource.resourcePath
                }
            }
            reviewStore.defaultDeckId = activeDeck.id
            reviewStore.defaultDeckFilePath = resolvedDeckFilePath

            val hostTheme = remember(activePreset) { DeckThemes.forPreset(activePreset) }

            fun closeAuthoringChrome() {
                studioWindowHolder?.let {
                    it.dockedInStoryWindow = false
                    it.detachedWindowVisible = false
                }
                elementController.cancelInlineTextEdit()
                elementController.selectNode(null)
                reviewStageCoordinator.inspectModeEnabled = false
                reviewStageCoordinator.dismissActivePopups()
            }

            // As in production (#329): Studio's commands are keymap bindings in each window.
            val studioCommandKeys = remember(studioWorkspace) { Modifier.studioCommandBindings(studioWorkspace) }
            val storyShortcutHost = rememberStudioShortcutHost(studioWorkspace.keymap)
            val timelineShortcutHost = rememberStudioShortcutHost(studioWorkspace.keymap)
            val presenterShortcutHost = rememberStudioShortcutHost(studioWorkspace.keymap)
            val speakerNotesMemo = remember(store) { DocumentSpeakerNotesMemo() }
            val presenterWindow = rememberPresenterWindow(
                animatic = animatic,
                speakerNotesProvider = { speakerNotesMemo.notesFor(store.document) },
                documentProvider = { store.document },
                onSaveSpeakerNote = if (store.isReadOnly) {
                    null
                } else {
                    { slideId, beatIndex, note -> saveSpeakerNote(store, slideId, beatIndex, note) }
                },
                previewStoryboardProvider = { presenterCurrentStoryboard },
                nextPreviewStoryboardProvider = { presenterNextStoryboard },
                currentPresetProvider = { activePreset },
                isStudioOpenProvider = { studioWorkspace.hasExpandedAuthoringTools },
                isStageAuthoringChromeOpenProvider = { studioWorkspace.isAnyAuthoringToolOpen },
                isInspectOpenProvider = { reviewStageCoordinator.inspectModeEnabled },
                // The same keymap-backed labels as the app (Main.kt), never hand-written shortcuts.
                openAuthoringToolsProvider = { studioWorkspace.openAuthoringToolLabels(reviewStageCoordinator.inspectModeEnabled) },
                onEnterCleanShowMode = {
                    closeAuthoringChrome()
                    studioWorkspace.markPresentMode()
                },
                isExternalTextInputActiveProvider = {
                    textInputTracker.hasFocusedTextInput ||
                        elementController.textInputHasFocus ||
                        elementController.inlineEditingNodeId != null ||
                        reviewStageCoordinator.pendingSelection != null ||
                        reviewStageCoordinator.selectedPinCommentId != null
                },
                onRestoreStageFocus = {
                    runCatching { reviewStageCoordinator.stageFocusRequester.requestFocus() }.isSuccess
                },
                commandBindings = studioCommandKeys,
            ).also {
                presenterWinHolder = it
                presenterWindowRef.set(it)
            }

            val latestActivePreset by androidx.compose.runtime.rememberUpdatedState(activePreset)
            val hoistedTrailingPane: @Composable () -> Unit = remember(studioWorkspace, animatic, appScope) {
                {
                    CiacolaJewelTheme(isDark = latestActivePreset == DeckThemePreset.StageDark) {
                        StudioUnifiedInspectorPane(
                            workspace = studioWorkspace,
                            animatic = animatic,
                            scope = appScope,
                        )
                    }
                }
            }
            val showBottomDockTabs = studioWorkspace.issuesDockOpen || studioWindowHolder?.timelineExpanded == true
            val bottomDockTabs: (@Composable () -> Unit)? = if (showBottomDockTabs) {
                {
                    StudioBottomDockTabStrip(
                        issuesActive = studioWorkspace.issuesDockOpen,
                        errorCount = lintController.errorCount,
                        warningCount = lintController.warningCount,
                        onSelectTimeline = {
                            studioWorkspace.issuesDockOpen = false
                            studioWindowHolder?.timelineExpanded = true
                        },
                        onSelectIssues = {
                            studioWorkspace.issuesDockOpen = true
                        },
                    )
                }
            } else {
                null
            }

            val studioWindow = rememberDocumentTimelineWindow(
                controller = timelineController,
                currentPresetProvider = { activePreset },
                suppressShortcutsProvider = isAnyTextInputActive,
                onReturnFocusToStage = {
                    runCatching { reviewStageCoordinator.stageFocusRequester.requestFocus() }
                },
                trailingPane = hoistedTrailingPane,
                leadingToolbarContent = null,
                commandBindings = studioCommandKeys,
                initialDocked = timelineDocked,
                initialExpanded = timelineExpanded,
                bottomDockHeaderLeading = bottomDockTabs,
                bottomDockHeaderTrailing = if (studioWorkspace.issuesDockOpen) {
                    { StudioBottomIssuesDockHeaderTrailing(studioWorkspace) }
                } else {
                    null
                },
                alternateBottomContent = if (studioWorkspace.issuesDockOpen) {
                    {
                        StudioBottomIssuesDockBody(
                            workspace = studioWorkspace,
                            animatic = animatic,
                            scope = appScope,
                            onSendToReview = { issue, editBeforeSending ->
                                dev.sebastiano.ciacola.studio.handleIssueSendToReview(
                                    issue = issue,
                                    editBeforeSending = editBeforeSending,
                                    workspace = studioWorkspace,
                                    animatic = animatic,
                                    reviewStore = reviewStore,
                                    reviewStageCoordinator = reviewStageCoordinator,
                                    specimens = activeSpecimens,
                                    assetsRootDir = resolvedAssetsRootDir,
                                    fontsDir = null,
                                    deckId = activeDeck.id,
                                    deckFilePath = resolvedDeckFilePath,
                                    scope = appScope,
                                )
                            },
                        )
                    }
                } else {
                    null
                },
                showStudioChrome = studioWorkspace.isAppBarActive,
            ).also { tw ->
                if (studioWindowHolder == null) {
                    tw.dockedInStoryWindow = timelineDocked
                    tw.detachedWindowVisible = timelineDetached
                    tw.timelineExpanded = timelineExpanded
                }
                studioWindowHolder = tw
                studioWorkspace.timelineWindow = tw
                timelineWindowRef.set(tw)
                // As the app does: the timeline's focus recovery leaves focused Studio chrome alone.
                tw.suppressFocusRecoveryProvider = { isAnyTextInputActive() || studioWorkspace.chromeHasFocus }
            }

            var reviewWinHolder by remember { mutableStateOf<SlideReviewWindow?>(null) }
            val prevReviewVisible = reviewWinHolder?.visible == true
            val slideReviewWindow = rememberSlideReviewWindow(
                animatic = animatic,
                store = reviewStore,
                stageCoordinator = reviewStageCoordinator,
                currentPresetProvider = { activePreset },
                timelineDockedProvider = { studioWindow.dockedInStoryWindow },
                onToggleTimeline = { studioWorkspace.toggleStudioTimeline() },
                deckIdProvider = { activeDeck.id },
                deckFilePathProvider = { resolvedDeckFilePath },
                slideIdProvider = { idx -> activeNonSkipped.getOrNull(idx)?.id },
            ).also {
                if (reviewWinHolder != null && reviewWinHolder !== it) {
                    it.visible = prevReviewVisible
                }
                reviewWinHolder = it
                reviewWindowRef.set(it)
            }

            val restoreStageFocus: () -> Unit = {
                runCatching { reviewStageCoordinator.stageFocusRequester.requestFocus() }
            }
            studioWorkspace.setReviewInspectMode = { enabled ->
                reviewStageCoordinator.inspectModeEnabled = enabled
                if (enabled) reviewStageCoordinator.showStageBadges = true else reviewStageCoordinator.dismissActivePopups()
            }
            studioWorkspace.onToggleReviewInspect = studioWorkspace::toggleReviewMode
            reviewStageCoordinator.keyboardToggleOverride = studioWorkspace::toggleReviewMode
            studioWorkspace.onOpenReviewPanel = { reviewWinHolder?.visible = true }
            studioWorkspace.onEnterCleanShowMode = ::closeAuthoringChrome
            studioWorkspace.onRestoreStageFocus = restoreStageFocus

            val activeSlide = activeNonSkipped.getOrNull(activeSceneIndex)
            val breadcrumb = formatStudioBreadcrumb(
                sceneIndex = activeSceneIndex,
                sceneCount = activeNonSkipped.size,
                title = activeSlide?.let { DeckDisplayNames.slideName(it, activeSpecimens) },
                beatIndex = activeBeatIndex,
                beatCount = activeSlide?.beats?.size ?: 1,
            )
            val shellWindow = rememberStudioShellWindow(
                workspace = studioWorkspace,
                appBar = {
                    StudioAppBarHost(
                        workspace = studioWorkspace,
                        breadcrumb = breadcrumb,
                        presenterOpen = presenterWindow.visible,
                        onTogglePresenter = { presenterWindow.visible = !presenterWindow.visible },
                        reviewStore = reviewStore,
                        deckSwitcher = {
                            DeckSwitcherDropdown(
                                activeDeck = activeDeck,
                                onSelectDeck = ::switchToDeck,
                                entriesProvider = { DeckCatalog.discoverEntries(decksDir) },
                                onPopupClosed = restoreStageFocus,
                            )
                        },
                    )
                },
                themeSheet = {
                    StudioThemeSheet(
                        workspace = studioWorkspace,
                        onPickDeckFileToCopyThemes = null,
                    )
                },
                insightsSheet = insightsSheet?.let { sheet -> { sheet(studioWorkspace) } },
                issuesDock = if (studioWindow.dockedInStoryWindow) {
                    null
                } else {
                    {
                        StudioIssuesDock(
                            workspace = studioWorkspace,
                            animatic = animatic,
                            scope = appScope,
                            onSendToReview = { issue, editBeforeSending ->
                                dev.sebastiano.ciacola.studio.handleIssueSendToReview(
                                    issue = issue,
                                    editBeforeSending = editBeforeSending,
                                    workspace = studioWorkspace,
                                    animatic = animatic,
                                    reviewStore = reviewStore,
                                    reviewStageCoordinator = reviewStageCoordinator,
                                    specimens = activeSpecimens,
                                    assetsRootDir = resolvedAssetsRootDir,
                                    fontsDir = null,
                                    deckId = activeDeck.id,
                                    deckFilePath = resolvedDeckFilePath,
                                    scope = appScope,
                                )
                            },
                        )
                    }
                },
            )

            if (presentationWarmUp) {
                val warmUpSession = remember(store, activeDeck.id) {
                    RenderSession.forPresent(store = store, freeClockMillis = { freeClockMs })
                }
                val warmUpConfig = stillConfig.copy(clipScrubbing = true)
                val qaWarmUp = rememberPresentationWarmUp(
                    animatic = animatic,
                    enabled = true,
                    presenting = studioWorkspace.mode == StudioMode.Present,
                    contentVersion = store.revision,
                    sceneKey = presentationWarmUpSceneKey(store.document, warmUpConfig.themeName),
                    mode = { studioWorkspace.mode },
                    hasSelection = { elementController.selectedNodeIds.isNotEmpty() },
                    gestureActive = { studioWorkspace.hasAnyActiveGesture },
                    warmStoryboard = { rememberDocumentStoryboard(session = warmUpSession, config = warmUpConfig) },
                )
                warmUpControllerRef.set(qaWarmUp.controller)
                shellWindow.warmUp = qaWarmUp
            }

            val deckMenuWindow = rememberDeckMenuWindow(
                activeDeckProvider = { activeDeck },
                onSelectDeck = ::switchToDeck,
                animaticProvider = { animatic },
                isTextInputActiveProvider = isAnyTextInputActive,
                isStudioOpenProvider = { studioWorkspace.isStudioOpen },
                keyboardController = keyboardController,
                onBeforeNavigate = { presenterWinHolder?.controller?.clearCurtain() },
                shortcutBindings = remember(studioCommandKeys, studioWorkspace, presenterWindow) {
                    studioCommandKeys
                        .studioStageBindings(studioWorkspace)
                        .then(presenterWindow.stageShortcutBindings)
                },
                entries = DeckCatalog.discoverEntries(decksDir),
            )

            val syncGateWindow = rememberDocumentSyncGateWindow(
                syncController = syncController.takeIf { mountSyncGate },
                store = store,
                onAllowClose = {},
                isAudiencePresentingProvider = studioWorkspace.stageShownToAudienceProvider,
            )
            val fullDecorator = remember(deckMenuWindow, syncGateWindow, presenterWindow, shellWindow, studioWindow, slideReviewWindow) {
                deckMenuWindow.decorator +
                    syncGateWindow.decorator +
                    presenterWindow.decorator +
                    shellWindow.decorator +
                    studioWindow.decorator +
                    slideReviewWindow.decorator
            }

            DeckTextRendererProvider(DefaultMagicTextV2Renderer) {
                CompositionLocalProvider(
                    LocalAuthoringTextInputTracker provides textInputTracker,
                    // As in the app: the Story window's focus regions scope the playhead keys.
                    LocalStudioFocusRegionTracker provides studioWorkspace.focusRegions,
                    LocalStageInteractiveRegistry provides stageInteractiveRegistry,
                    // As in the app: every window under the Studio shell (the warm-up window included) sees it.
                    LocalStageInspectionRegistry provides stageInspectionRegistry,
                    LocalStageDragPreview provides stageDragPreview,
                    LocalReviewAgentRequester provides studioWorkspace.reviewAgentRequester,
                    // As in the app: windows turn this into their motion values. The plain test windows
                    // have no window root of their own, so the motion values are provided here too.
                    LocalStudioReducedMotion provides reducedMotion,
                    LocalStudioMotion provides StudioMotion.values(reducedMotion),
                ) {
                    CiacolaJewelTheme(isDark = activePreset == DeckThemePreset.StageDark) {
                        DeckHostTheme(hostTheme) {
                            QaStudioWindows(
                                options = options,
                                refs = refs,
                                animatic = animatic,
                                committedOverviewDoc = { committedOverviewDoc },
                                fullDecorator = fullDecorator,
                                overviewStoryboard = overviewStoryboard,
                                // As in the app: the App Bar button, the menu and the keymap open this one.
                                overviewVisibility = studioWorkspace.overview,
                                studioWindow = studioWindow,
                                slideReviewWindow = slideReviewWindow,
                                presenterWindow = presenterWindow,
                                storyShortcutHost = storyShortcutHost,
                                timelineShortcutHost = timelineShortcutHost,
                                presenterShortcutHost = presenterShortcutHost,
                            )
                        }
                    }
                }
            }
        }
    }
}
