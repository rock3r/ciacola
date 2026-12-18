package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.ui.LocalStudioMotion
import dev.sebastiano.ciacola.ui.prewarmNativePopups
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.shortcut.StudioFocusRegion
import dev.sebastiano.ciacola.ui.shortcut.studioFocusRegion
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.copyAgentSetupPrompt
import dev.sebastiano.ciacola.review.rememberReviewAgentSnapshot
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.shortcutNotation
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuScope
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.easel.EaselWindow
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.bnorm.storyboard.easel.LocalStagePasteboardColor
import dev.bnorm.storyboard.easel.LocalStageViewportHairline
import dev.bnorm.storyboard.easel.LocalStageViewportHairlineColor
import dev.bnorm.storyboard.easel.overview.OverviewChromeStyle
import dev.sebastiano.ciacola.inspector.design.prewarmThemeInspector
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.selectedElementReference
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.inspector.insights.InsightsTrend
import dev.sebastiano.ciacola.inspector.insights.VisualCritiqueRunState
import dev.sebastiano.ciacola.inspector.lint.LintAuditScope
import dev.sebastiano.ciacola.review.LocalAudiencePresenting
import dev.sebastiano.ciacola.review.LocalReviewHudOwnedByAppBar
import dev.sebastiano.ciacola.review.LocalStudioReviewModeActive
import dev.sebastiano.ciacola.studio.warmup.PresentationWarmUp
import dev.sebastiano.ciacola.studio.warmup.PresentationWarmUpNoticeLayer
import dev.sebastiano.ciacola.studio.warmup.PresentationWarmUpStageUnderlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/**
 * Story-window shell decorator hosting the Studio App Bar above the stage and right inspector,
 * the bottom Issues dock, and the Deck Theme ([themeSheet]) and Insights settings ([insightsSheet])
 * dialogs. The two dialogs are modal windows of their own, owned by the Story window.
 *
 * Placed directly outside the timeline decorator in the window list so the App Bar spans the full
 * width above both the stage and the inspector. Every piece of chrome hides while presenting
 * (`Present` mode or fullscreen) and while the Esc Overview is open.
 *
 * Integration hook: once the timeline window exposes `topBarContent` /
 * `bottomAlternateTabContent` / `showChrome`, hand [appBar] and [issuesDock] to those slots and
 * keep this decorator for the Present-mode
 * Esc / hover reveal and the review HUD hand-off.
 */
@Stable
class StudioShellWindow(
    workspace: StudioWorkspaceController,
    appBar: @Composable () -> Unit,
    themeSheet: @Composable () -> Unit,
    insightsSheet: (@Composable () -> Unit)? = null,
    issuesDock: (@Composable () -> Unit)? = null,
) : EaselWindow {
    // Snapshot state, so the decorator recomposes when [rememberStudioShellWindow] swaps a slot after
    // a frame is applied (#228). Slots compare by identity: a lambda has no other equality.
    var workspace: StudioWorkspaceController by mutableStateOf(workspace, referentialEqualityPolicy())
    var appBar: @Composable () -> Unit by mutableStateOf(appBar, referentialEqualityPolicy())
    var themeSheet: @Composable () -> Unit by mutableStateOf(themeSheet, referentialEqualityPolicy())
    var insightsSheet: (@Composable () -> Unit)? by mutableStateOf(insightsSheet, referentialEqualityPolicy())
    var issuesDock: (@Composable () -> Unit)? by mutableStateOf(issuesDock, referentialEqualityPolicy())

    override val name: String = "Studio"
    override var visible: Boolean = false

    /** The presentation warm-up; while its notice is up it replaces the live stage. */
    var warmUp: PresentationWarmUp? by mutableStateOf(null)

    override val decorator: ContentDecorator = ContentDecorator { content ->
        StudioShell(
            workspace = workspace,
            appBar = appBar,
            themeSheet = themeSheet,
            insightsSheet = insightsSheet,
            issuesDock = issuesDock,
            warmUp = warmUp,
            content = content,
        )
    }

    @Composable
    override fun MenuScope.Menu() {
        // Modes, Deck Theme and Issues live in the View menu (StudioMenus) with keymap accelerators.
        InsightsSettingsItem()
        Separator()
        InspectorTabItems()
    }

    /** Opens or closes the Insights settings dialog. */
    @Composable
    fun MenuScope.InsightsSettingsItem() {
        val ws = workspace
        CheckboxItem(text = "Insights Settings…", checked = ws.insightsSettingsOpen) {
            if (ws.insightsSettingsOpen) ws.closeInsightsSettings() else ws.openInsightsSettings()
        }
    }

    /** One radio item per inspector tab; choosing one opens the Studio on that tab. */
    @Composable
    fun MenuScope.InspectorTabItems() {
        val ws = workspace
        for (tab in StudioInspectorTab.entries) {
            RadioButtonItem(
                text = "${tab.label} Inspector",
                selected = ws.isStudioOpen && ws.activeTab == tab,
                enabled = ws.noUsableDeck.allows(StudioActions.Inspector),
                onClick = { ws.selectTabInStudio(tab) },
            )
        }
    }

    @Composable
    override fun Content() = Unit
}

@Composable
fun rememberStudioShellWindow(
    workspace: StudioWorkspaceController,
    appBar: @Composable () -> Unit,
    themeSheet: @Composable () -> Unit,
    insightsSheet: (@Composable () -> Unit)? = null,
    issuesDock: (@Composable () -> Unit)? = null,
): StudioShellWindow {
    val window = remember { StudioShellWindow(workspace, appBar, themeSheet, insightsSheet, issuesDock) }
    // The slots change once the frame is applied, never while composing (#228).
    SideEffect {
        window.workspace = workspace
        window.appBar = appBar
        window.themeSheet = themeSheet
        window.insightsSheet = insightsSheet
        window.issuesDock = issuesDock
    }
    return window
}

/** Whether the App Bar and Studio chrome are shown (pure for tests). */
fun isStudioChromeVisible(mode: StudioMode, overviewOpen: Boolean, presentingFullscreen: Boolean): Boolean =
    mode != StudioMode.Present && !overviewOpen && !presentingFullscreen

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun StudioShell(
    workspace: StudioWorkspaceController,
    appBar: @Composable () -> Unit,
    themeSheet: @Composable () -> Unit,
    insightsSheet: (@Composable () -> Unit)? = null,
    issuesDock: (@Composable () -> Unit)? = null,
    warmUp: PresentationWarmUp? = null,
    content: @Composable () -> Unit,
) {
    StudioShortcutsDialog(workspace)
    SettleStageFocus(workspace)
    val overviewOpen = LocalOverviewOpen.current
    val fullscreen = LocalPresentingFullscreen.current
    SideEffect {
        if (workspace.overviewOpen != overviewOpen) workspace.overviewOpen = overviewOpen
        workspace.syncFullscreenPresenting(fullscreen)
    }
    val chromeVisible = isStudioChromeVisible(workspace.mode, overviewOpen, fullscreen)
    val presenting = workspace.mode == StudioMode.Present
    val escapeLatch = remember { EscapeHoldLatch() }
    var revealBar by remember { mutableStateOf(false) }
    var appBarFocused by remember { mutableStateOf(false) }
    var issuesDockFocused by remember { mutableStateOf(false) }
    var dialogFocused by remember { mutableStateOf(false) }
    val chromeFocused = appBarFocused || issuesDockFocused || dialogFocused
    SideEffect {
        // The timeline's focus recovery must never yank focus off Studio chrome back to the stage.
        if (workspace.chromeHasFocus != chromeFocused) workspace.chromeHasFocus = chromeFocused
    }
    var pointerOverBar by remember { mutableStateOf(false) }

    LaunchedEffect(revealBar, pointerOverBar) {
        if (revealBar && !pointerOverBar) {
            delay(PRESENT_REVEAL_HIDE_DELAY_MS)
            revealBar = false
        }
    }
    LaunchedEffect(presenting) {
        if (!presenting) {
            revealBar = false
            pointerOverBar = false
        }
    }
    LaunchedEffect(Unit) {
        // Off the UI thread, once Studio has settled: the first Deck Theme open no longer loads and
        // runs the Kotlin lexer for its code preview inside a frame (#514), and the first native
        // popup (the Insights options, a menu, a tooltip) no longer starts the runtime API.
        delay(PANEL_PREWARM_DELAY_MS)
        withContext(Dispatchers.Default) {
            prewarmThemeInspector()
            prewarmNativePopups()
        }
    }

    CompositionLocalProvider(
        LocalReviewHudOwnedByAppBar provides (chromeVisible || (presenting && !fullscreen)),
        LocalAudiencePresenting provides (presenting || fullscreen),
        LocalStudioReviewModeActive provides (workspace.mode == StudioMode.Review && chromeVisible),
    ) {
        val chromeBackground = studioChromeBackground()
        Box(
            modifier = Modifier
                .fillMaxSize()
                // Opaque shell paint: the panel colour behind authoring chrome, black behind the stage
                // while presenting, so no light window paint ever bleeds through as a 1px stage edge.
                .background(studioShellBackground(chromeVisible, chromeBackground))
                .onFocusChanged { workspace.shellHasFocus = it.hasFocus }
                .onPreviewKeyEvent { ev ->
                    // Tab moves the keyboard on purpose: Studio must not pull it back to the stage.
                    if (ev.key == Key.Tab && ev.type == KeyEventType.KeyDown) workspace.userFocusMoveCount++
                    if (ev.key != Key.Escape) return@onPreviewKeyEvent false
                    // A held Esc runs one step: its repeats must not close the next surface or clear the selection.
                    if (escapeLatch.isHeldRepeat(ev)) return@onPreviewKeyEvent true
                    // Esc closes the newest temporary surface first (StudioEscapeChain), ahead of nearer bindings.
                    if (ev.type == KeyEventType.KeyDown && workspace.hasTemporarySurfaceToClose &&
                        !workspace.isTextInputActiveProvider()
                    ) {
                        workspace.closeNewestTemporarySurface()
                        escapeLatch.latch()
                        return@onPreviewKeyEvent true
                    }
                    false
                }
                .pointerInput(workspace) {
                    // Initial pass, nothing consumed: only notes that the user clicked something.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        workspace.userFocusMoveCount++
                    }
                }
                .testTag("ciacola-studio-shell")
                .measureShellWidth(workspace),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                if (chromeVisible) {
                    Box(Modifier.onFocusChanged { appBarFocused = it.hasFocus }.studioFocusRegion(StudioFocusRegion.AppBar)) { appBar() }
                }
                if (chromeVisible) StudioNoticeBanner(workspace.notice, onDismiss = workspace::dismissNotice)
                val importError = workspace.imageImportError
                if (chromeVisible && importError != null) {
                    ImageImportErrorBar(
                        message = importError,
                        onDismiss = { workspace.clearImageImportError() },
                    )
                }
                val noUsableDeck = workspace.noUsableDeck
                if (noUsableDeck != null) {
                    // A broken or empty deck: the App Bar stays, so the deck switcher and Open… still work.
                    LaunchedEffect(Unit) { if (workspace.mode != StudioMode.Edit) workspace.switchMode(StudioMode.Edit) }
                    StudioNoUsableDeckPanel(workspace, noUsableDeck, Modifier.weight(1f).fillMaxWidth())
                } else Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    // The panel-coloured pasteboard is an authoring aid for Edit only. The stage hairline shows
                    // in Edit and Review, so the slide edge stays visible when the slide background matches
                    // the canvas around it. Present never draws it, and letterboxes the slide in black,
                    // like a projector, instead of in the deck background.
                    val editing = workspace.mode == StudioMode.Edit
                    val pasteboard = when (workspace.mode) {
                        StudioMode.Present -> Color.Black
                        StudioMode.Edit -> chromeBackground
                        else -> null
                    }
                    // While the stage holds the keyboard, its 1dp hairline takes the focus colour: a quiet cue
                    // that the arrows and Space act on the playhead or the selection, with no layout change.
                    val stageFocusColor = rememberAccessibleFocusRingColor()
                    // The focus region tracker is snapshot state, so the cue follows focus as it moves.
                    val stageFocused = editing && StudioFocusRegion.Stage in workspace.focusRegions.focusedRegions
                    CompositionLocalProvider(
                        LocalStageViewportHairline provides studioStageHairlineVisible(workspace.mode),
                        LocalStageViewportHairlineColor provides stageFocusColor.takeIf { stageFocused },
                        LocalStagePasteboardColor provides pasteboard,
                    ) {
                        if (chromeVisible && warmUp != null) {
                            PresentationWarmUpStageUnderlay(
                                warmUp = warmUp,
                                coverColor = studioShellBackground(chromeVisible, chromeBackground),
                                modifier = Modifier.matchParentSize(),
                            )
                        }
                        content()
                    }
                    if (chromeVisible && warmUp != null && StudioSurface.WarmUpNotice.belongsTo(workspace.mode)) {
                        SideEffect {
                            workspace.dismissWarmUpNotice = {
                                warmUp.controller.dismiss()
                                workspace.restoreStageFocusSettled()
                            }
                        }
                        // A notice that goes away with focus in it must not keep Esc for itself.
                        DisposableEffect(workspace) { onDispose { workspace.warmUpNoticeHasFocus = false } }
                        PresentationWarmUpNoticeLayer(
                            warmUp = warmUp,
                            position = { workspace.warmUpNoticePosition },
                            onPositionChange = { workspace.warmUpNoticePosition = it },
                            onPositionCommit = { workspace.commitWarmUpNoticePosition(it) },
                            onPresentNow = { workspace.switchMode(StudioMode.Present) },
                            modifier = Modifier.matchParentSize(),
                            // Over the stage only, never over the inspector and its Speaker Notes (#508).
                            stageBoundsInWindow = { workspace.timelineWindow?.stageViewportBoundsInWindow },
                            onClose = {
                                workspace.warmUpNoticeHasFocus = false
                                workspace.dismissWarmUpNotice?.invoke()
                            },
                            onFocusChanged = { workspace.warmUpNoticeHasFocus = it },
                        )
                    }
                }
                if (chromeVisible && workspace.issuesDockOpen && issuesDock != null) {
                    Box(Modifier.onFocusChanged { issuesDockFocused = it.hasFocus }.studioFocusRegion(StudioFocusRegion.SidePanel)) { issuesDock() }
                }
            }

            // The Deck Theme and Insights settings dialogs are modal windows of their own (#193, #217).
            // Where no window can own them (a UI test), they draw centred over the shell instead, and
            // count as Studio chrome while they hold the keyboard.
            // The font sheets (#39) open over the Deck Theme dialog or the stage, in the same way.
            if (chromeVisible && (workspace.themeSheetOpen || workspace.insightsSettingsOpen || workspace.fontSheets.isOpen)) {
                Box(Modifier.matchParentSize().onFocusChanged { dialogFocused = it.hasFocus }) {
                    if (workspace.themeSheetOpen) themeSheet()
                    if (workspace.insightsSettingsOpen) insightsSheet?.invoke()
                    StudioFontSheetHost(workspace.fontSheets)
                }
            }

            if (presenting && !overviewOpen && !fullscreen) {
                // Hover the top edge to reveal the App Bar while presenting (Esc also returns to Edit).
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(PRESENT_REVEAL_ZONE_HEIGHT)
                        .onPointerEvent(PointerEventType.Enter) { revealBar = true }
                        .testTag("ciacola-present-reveal-zone"),
                )
                // The bar only fades (StudioMotion.Quick); with Reduce motion on it appears and goes at once.
                val motion = LocalStudioMotion.current
                AnimatedVisibility(
                    visible = revealBar,
                    enter = fadeIn(motion.quick),
                    exit = fadeOut(motion.quick),
                    modifier = Modifier.align(Alignment.TopCenter),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onPointerEvent(PointerEventType.Enter) { pointerOverBar = true }
                            .onPointerEvent(PointerEventType.Exit) { pointerOverBar = false }
                            .testTag("ciacola-present-revealed-app-bar"),
                    ) {
                        appBar()
                    }
                }
            }
        }
    }
}

/**
 * Writes the shell's incoming max width to [StudioWorkspaceController.shellWidthDp] in the layout
 * pass (#236), instead of a `BoxWithConstraints` subcomposition. A window resize does not recompose
 * the shell. The readers of the inspector's width rules see the new width one frame later, as before.
 */
private fun Modifier.measureShellWidth(workspace: StudioWorkspaceController): Modifier = layout { measurable, constraints ->
    val widthDp = if (constraints.hasBoundedWidth) constraints.maxWidth.toDp().value else Float.POSITIVE_INFINITY
    // Compare without a read, so this write does not schedule a second measure of the shell.
    if (Snapshot.withoutReadObservation { workspace.shellWidthDp } != widthDp) workspace.shellWidthDp = widthDp
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/**
 * Whether the stage draws its 1dp hairline in [mode]: in Edit and Review, never in Present. Both modes use
 * the same hairline colour, so the slide edge reads the same in both.
 */
fun studioStageHairlineVisible(mode: StudioMode): Boolean = mode != StudioMode.Present

/** Shell background: the chrome panel colour while authoring, black while presenting. */
fun studioShellBackground(chromeVisible: Boolean, panelBackground: Color): Color =
    if (chromeVisible) panelBackground else Color.Black

@Composable
private fun ImageImportErrorBar(
    message: String,
    onDismiss: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(JewelTheme.globalColors.panelBackground)
            .testTag("ciacola-image-import-error-banner"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                key = AllIconsKeys.General.Error,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = message,
                style = JewelTheme.defaultTextStyle,
                color = JewelTheme.globalColors.text.normal,
                modifier = Modifier.weight(1f),
            )
            Link(
                text = "Dismiss",
                onClick = onDismiss,
                modifier = Modifier.testTag("ciacola-image-import-error-dismiss"),
            )
        }
        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
    }
}

private val PRESENT_REVEAL_ZONE_HEIGHT = 6.dp
private const val PRESENT_REVEAL_HIDE_DELAY_MS = 600L
private const val PANEL_PREWARM_DELAY_MS = 2_000L

/** [StudioAppBarHost] fed from the same [StudioMenuActions] as the File, Edit and View menus. */
@Composable
fun StudioAppBarHost(
    workspace: StudioWorkspaceController,
    breadcrumb: String,
    presenterOpen: Boolean,
    onTogglePresenter: () -> Unit,
    commands: StudioMenuActions,
    insightsScope: kotlinx.coroutines.CoroutineScope = rememberCoroutineScope(),
    reviewStore: ReviewCommentStore? = null,
    onOpenReviewPanel: (() -> Unit)? = null,
    hotReloadStatus: (@Composable () -> Unit)? = null,
    deckSwitcher: @Composable () -> Unit,
) {
    StudioAppBarHost(
        workspace = workspace,
        breadcrumb = breadcrumb,
        presenterOpen = presenterOpen,
        onTogglePresenter = onTogglePresenter,
        reducedMotion = commands.reducedMotion,
        ambientLoopsPaused = commands.ambientLoopsPaused,
        isExporting = commands.isExporting,
        onExportPdf = commands.onExportPdf,
        onExportVideo = commands.onExportVideo,
        onToggleReducedMotion = commands.onToggleReducedMotion,
        onToggleAmbientLoopsPaused = commands.onToggleAmbientLoopsPaused,
        onOpenQuickJump = commands.onOpenQuickJump,
        insightsScope = insightsScope,
        reviewStore = reviewStore,
        onOpenReviewPanel = onOpenReviewPanel,
        hotReloadStatus = hotReloadStatus,
        deckSwitcher = deckSwitcher,
    )
}

/** Binds [StudioAppBar] to the live [StudioWorkspaceController] state. */
@Composable
fun StudioAppBarHost(
    workspace: StudioWorkspaceController,
    breadcrumb: String,
    presenterOpen: Boolean,
    onTogglePresenter: () -> Unit,
    reducedMotion: Boolean = false,
    ambientLoopsPaused: Boolean = false,
    isExporting: Boolean = false,
    onExportPdf: (() -> Unit)? = null,
    onExportVideo: (() -> Unit)? = null,
    onToggleReducedMotion: (() -> Unit)? = null,
    onToggleAmbientLoopsPaused: (() -> Unit)? = null,
    onOpenQuickJump: (() -> Unit)? = null,
    insightsScope: kotlinx.coroutines.CoroutineScope = rememberCoroutineScope(),
    reviewStore: ReviewCommentStore? = null,
    onOpenReviewPanel: (() -> Unit)? = null,
    hotReloadStatus: (@Composable () -> Unit)? = null,
    deckSwitcher: @Composable () -> Unit,
) {
    val store = workspace.store
    // Polled only while the App Bar is composed, so presenting reads nothing.
    val agent = reviewStore?.let { rememberReviewAgentSnapshot(it) }
    val insights = workspace.insightsController
    val hasActiveGesture = workspace.timelineController.hasActiveGesture ||
        workspace.elementController.hasActiveTransaction ||
        workspace.themeController.hasActiveTransaction ||
        store.hasOpenTransaction
    val model = StudioAppBarModel(
        breadcrumb = breadcrumb,
        mode = workspace.mode,
        canUndo = store.canUndo || hasActiveGesture,
        canRedo = store.canRedo,
        undoLabel = store.undoLabel,
        redoLabel = store.redoLabel,
        saveState = workspace.saveState,
        themeOpen = workspace.themeSheetOpen,
        issuesOpen = workspace.issuesDockOpen,
        timelineOpen = workspace.isTimelineTracksOpen,
        presenterOpen = presenterOpen,
        errorCount = workspace.lintController.errorCount,
        warningCount = workspace.lintController.warningCount,
        inspectorVisible = workspace.isInspectorVisible,
        reducedMotion = reducedMotion,
        ambientLoopsPaused = ambientLoopsPaused,
        isExporting = isExporting,
        issuesAudited = workspace.lintController.auditScope != LintAuditScope.None,
        insightsLevel = insights?.level ?: if (workspace.lintController.includeStructuralInsights) {
            InsightsLevel.Structure
        } else {
            InsightsLevel.Off
        },
        insightCount = workspace.lintController.insightCount,
        insightsModelConfigured = insights?.isModelConfigured == true,
        insightsSettingsOpen = workspace.insightsSettingsOpen,
        isCheckingInsights = workspace.lintController.isAuditing || (insights?.isRunningCopyInsights == true),
        copyInsightsError = insights?.copyInsightsError,
        visualCritiqueState = insights?.visualCritique?.state ?: VisualCritiqueRunState.Idle,
        visualCritiqueAvailable = insights?.visualCritique?.canRun == true,
        insightsTrendSummary = insights?.takeIf { it.level != InsightsLevel.Off }
            ?.lastTrendDelta
            ?.let(InsightsTrend::summary),
        styleGuidePicker = insights?.takeIf { it.level == InsightsLevel.All }
            ?.styleGuides
            ?.let(StyleGuidePickerModel::from),
        agent = agent,
        noUsableDeck = workspace.noUsableDeck,
    )
    val actions = remember(
        workspace,
        insights,
        insightsScope,
        onTogglePresenter,
        onExportPdf,
        onExportVideo,
        onToggleReducedMotion,
        onToggleAmbientLoopsPaused,
        reviewStore,
        onOpenReviewPanel,
    ) {
        StudioAppBarActions(
            onSelectMode = { workspace.switchMode(it) },
            onUndo = { workspace.undo() },
            onRedo = { workspace.redo() },
            onToggleTheme = { workspace.toggleDesignSystemEditor() },
            onToggleIssues = { workspace.toggleDeckLinter() },
            onToggleTimeline = { workspace.toggleStudioTimeline() },
            onToggleOverview = workspace::toggleOverview,
            onOpenQuickJump = onOpenQuickJump,
            onTogglePresenter = onTogglePresenter,
            onRestoreStageFocus = { workspace.onRestoreStageFocus?.invoke() },
            onToggleInspector = { workspace.toggleInspector() },
            onExportPdf = onExportPdf,
            onExportVideo = onExportVideo,
            onToggleReducedMotion = onToggleReducedMotion,
            onToggleAmbientLoopsPaused = onToggleAmbientLoopsPaused,
            onSelectInsightsLevel = { nextLevel ->
                val themeNames = workspace.store.document.themes.keys.toList()
                val slideIndex = workspace.currentSlideIndexProvider()
                val activeInsights = insights
                if (activeInsights != null) {
                    activeInsights.selectLevel(
                        nextLevel = nextLevel,
                        scope = insightsScope,
                        currentSlideIndex = slideIndex,
                        themeNames = themeNames,
                    )
                } else {
                    workspace.lintController.updateIncludeStructuralInsights(nextLevel != InsightsLevel.Off)
                }
            },
            onCheckDeckInsights = {
                val themeNames = workspace.store.document.themes.keys.toList()
                val activeInsights = insights
                if (activeInsights != null) {
                    activeInsights.checkDeck(scope = insightsScope, themeNames = themeNames)
                } else {
                    workspace.lintController.startFullDeckAudit(scope = insightsScope, themeNames = themeNames)
                }
            },
            onCheckSlideInsights = {
                val themeNames = workspace.store.document.themes.keys.toList()
                val slideIndex = workspace.currentSlideIndexProvider()
                val activeInsights = insights
                if (activeInsights != null) {
                    activeInsights.checkSlide(
                        scope = insightsScope,
                        slideIndex = slideIndex,
                        themeNames = themeNames,
                    )
                } else {
                    workspace.lintController.let { lc ->
                        if (!lc.isPaused) {
                            insightsScope.launch {
                                lc.lintSlideNow(slideIndex = slideIndex, themeNames = themeNames)
                            }
                        }
                    }
                }
            },
            onShowInsightsInIssues = { workspace.showIssuesDock() },
            onOpenInsightsSettings = { workspace.openInsightsSettings() },
            onStartVisualCritique = { insights?.visualCritique?.start(insightsScope) },
            onCancelVisualCritique = { insights?.visualCritique?.cancel() },
            styleGuideActions = insights?.let { styleGuidePickerActions(it.styleGuides) },
            onInsertElement = { workspace.insertElement(it) },
            onInsertSlide = { workspace.insertSlide() },
            agentActions = AgentStatusActions(
                onAskAgent = { workspace.askAgentAbout() },
                onCopySetupPrompt = reviewStore?.let { review -> { review.copyAgentSetupPrompt() } },
                onOpenReviewPanel = onOpenReviewPanel,
            ),
            developerActions = StudioDeveloperActions(elementReference = { workspace.elementController.selectedElementReference() }),
        )
    }
    StudioAppBar(model = model, actions = actions, deckSwitcher = deckSwitcher, hotReloadStatus = hotReloadStatus)
}

/** Overview chrome palette and typeface taken from the Studio's Jewel theme. */
@Composable
fun rememberStudioOverviewChromeStyle(): OverviewChromeStyle {
    val colors = JewelTheme.globalColors
    val fontFamily = JewelTheme.defaultTextStyle.fontFamily ?: FontFamily.Default
    val isDark = JewelTheme.isDark
    // A live theme switch gives Jewel a new instance id even when these values compare equal.
    return remember(JewelTheme.instanceUuid, colors, fontFamily, isDark) {
        val neutral = if (isDark) OverviewChromeStyle.NeutralDark else OverviewChromeStyle.NeutralLight
        neutral.copy(
            surface = colors.panelBackground,
            onSurface = colors.text.normal,
            mutedOnSurface = colors.text.info,
            accent = colors.outlines.focused,
            border = colors.borders.normal,
            fontFamily = fontFamily,
            quickJumpShortcutLabel = quickJumpShortcutLabel(),
        )
    }
}

/**
 * The Overview's Jump to Slide hint (`⌘K` on macOS, `Ctrl+K` elsewhere): the [StudioActions.JumpToSlide]
 * binding on `K`, the key the Easel overview handles itself, in the keymap's notation.
 */
@OptIn(org.jetbrains.jewel.foundation.ExperimentalJewelApi::class)
fun quickJumpShortcutLabel(osName: String = System.getProperty("os.name").orEmpty()): String {
    val isMac = osName.lowercase().contains("mac")
    val stroke = StudioKeymap(isMac).keymap.shortcutsFor(StudioActions.JumpToSlide.id).first { it.first.key == Key.K }
    return shortcutNotation(stroke, isMac)
}
