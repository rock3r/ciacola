package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.DeckDisplayNames
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.ui.automationHandle
import dev.bnorm.storyboard.easel.isEnterKey
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.ToggleableIconActionButton
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.document.HistoryActionNames
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.inspector.insights.VisualCritiqueRunState
import dev.sebastiano.ciacola.review.ReviewAgentSnapshot
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.ciacola.ui.WindowRelativeWidth
import dev.sebastiano.ciacola.ui.measureWindowInset
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltip
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.keepsPlayheadArrows
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.ActionButton
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.SegmentedControl
import org.jetbrains.jewel.ui.component.SegmentedControlButtonData
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.ToggleableIconButton
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.component.separator
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.theme.colorPalette
import org.jetbrains.jewel.ui.typography

/** Height of the single full-width Studio application bar. */
val StudioAppBarHeight: Dp = 36.dp

/** Below this bar width the bar tightens its spacing and mode segments (which actions show is measured). */
private val NarrowAppBarWidth: Dp = 840.dp

/** Space kept between the breadcrumb and the `Edit | Review | Present` switch. */
internal val ModeSwitchGap: Dp = 12.dp

/** Minimum bar width that keeps the breadcrumb beside the deck switcher. */
private val BreadcrumbMinWidth: Dp = 760.dp

/** Immutable snapshot of everything the App Bar displays. */
@Immutable
data class StudioAppBarModel(
    val breadcrumb: String,
    val mode: StudioMode,
    val canUndo: Boolean,
    val canRedo: Boolean,
    val saveState: StudioSaveState,
    val themeOpen: Boolean,
    val issuesOpen: Boolean,
    val timelineOpen: Boolean,
    val presenterOpen: Boolean,
    val errorCount: Int,
    val warningCount: Int,
    val inspectorVisible: Boolean = true,
    val reducedMotion: Boolean = false,
    val ambientLoopsPaused: Boolean = false,
    val isExporting: Boolean = false,
    val issuesAudited: Boolean = true,
    val insightsLevel: InsightsLevel = InsightsLevel.Off,
    val insightCount: Int = 0,
    val insightsModelConfigured: Boolean = false,
    val insightsSettingsOpen: Boolean = false,
    val isCheckingInsights: Boolean = false,
    val copyInsightsError: String? = null,
    val visualCritiqueState: VisualCritiqueRunState = VisualCritiqueRunState.Idle,
    val visualCritiqueAvailable: Boolean = false,
    /** Quiet "since last check" trend line for the Insights popup, or `null` when there is none. */
    val insightsTrendSummary: String? = null,
    /** Style guide picker for the visual critique, shown at `All`; `null` hides it. */
    val styleGuidePicker: StyleGuidePickerModel? = null,
    /** Whether the author's coding agent is listening; `null` hides the agent status. */
    val agent: ReviewAgentSnapshot? = null,
    /** History label of the change Undo would undo (`DeckDocumentStore.undoLabel`), or `null`. */
    val undoLabel: String? = null,
    /** History label of the change Redo would redo (`DeckDocumentStore.redoLabel`), or `null`. */
    val redoLabel: String? = null,
    /** Why the deck has nothing to show, or `null` when it has a slide. Disables what needs one (see [allows]). */
    val noUsableDeck: StudioNoUsableDeck? = null,
) {
    /** `Undo Move slide`, or plain `Undo` when there is nothing to undo. */
    val undoTitle: String
        get() = HistoryActionNames.undoTitle(undoLabel.takeIf { canUndo })

    /** `Redo Delete slide`, or plain `Redo` when there is nothing to redo. */
    val redoTitle: String
        get() = HistoryActionNames.redoTitle(redoLabel.takeIf { canRedo })
}

/** Callbacks invoked by the App Bar controls. */
class StudioAppBarActions(
    val onSelectMode: (StudioMode) -> Unit,
    val onUndo: () -> Unit,
    val onRedo: () -> Unit,
    val onToggleTheme: () -> Unit,
    val onToggleIssues: () -> Unit,
    val onToggleTimeline: () -> Unit,
    val onTogglePresenter: () -> Unit,
    /**
     * Returns keyboard focus to the stage. Invoked after a pointer click on a right-hand App Bar
     * button so Space/Enter/arrows keep driving the deck instead of re-firing the button; keyboard
     * activation (Tab, then Space or Enter on the highlighted control) keeps focus on the App Bar.
     */
    val onRestoreStageFocus: () -> Unit = {},
    val onToggleInspector: () -> Unit = {},
    val onExportPdf: (() -> Unit)? = null,
    val onExportVideo: (() -> Unit)? = null,
    val onToggleReducedMotion: (() -> Unit)? = null,
    val onToggleAmbientLoopsPaused: (() -> Unit)? = null,
    val onSelectInsightsLevel: ((InsightsLevel) -> Unit)? = null,
    val onCheckDeckInsights: (() -> Unit)? = null,
    val onCheckSlideInsights: (() -> Unit)? = null,
    val onShowInsightsInIssues: (() -> Unit)? = null,
    val onOpenInsightsSettings: (() -> Unit)? = null,
    val onStartVisualCritique: (() -> Unit)? = null,
    val onCancelVisualCritique: (() -> Unit)? = null,
    val styleGuideActions: StyleGuidePickerActions? = null,
    /** Opens the Overview grid; `null` hides the App Bar's Overview button. */
    val onToggleOverview: (() -> Unit)? = null,
    /** Opens Quick Jump from the breadcrumb; `null` leaves the breadcrumb as plain text. */
    val onOpenQuickJump: (() -> Unit)? = null,
    val onInsertElement: ((InsertElementKind) -> Unit)? = null,
    val onInsertSlide: (() -> Unit)? = null,
    /** The agent status menu's actions; see [AgentStatusAppBarButton]. */
    val agentActions: AgentStatusActions = AgentStatusActions(),
    /** The `⋯ ▸ Developer` submenu; `null` hides it. */
    val developerActions: StudioDeveloperActions? = null,
)

/**
 * Plain-language location breadcrumb: `Slide 3 of 136 · "Title" · Build 1 of 2`.
 *
 * Blank titles fall back to omitting the title segment (the slide number already reads
 * `Slide N`), and single-build slides omit the build segment. A deck with no slides reads `No slides`.
 */
fun formatStudioBreadcrumb(
    sceneIndex: Int,
    sceneCount: Int,
    title: String?,
    beatIndex: Int,
    beatCount: Int,
): String {
    if (sceneCount <= 0) return "No slides"
    val count = sceneCount
    val slide = "Slide ${(sceneIndex + 1).coerceIn(1, count)} of $count"
    val cleanTitle = title?.trim()?.trim(*BreadcrumbQuoteChars)?.trim()?.takeIf { it.isNotEmpty() }
    val builds = beatCount.coerceAtLeast(1)
    return buildString {
        append(slide)
        if (cleanTitle != null) append(" · \u201C").append(cleanTitle).append('\u201D')
        if (builds > 1) append(" · Build ${(beatIndex + 1).coerceIn(1, builds)} of $builds")
    }
}

/** The breadcrumb for [document] with the slide that plays at [sceneIndex] on stage, at step [beatIndex]. */
fun formatStudioBreadcrumb(document: DeckDocument, sceneIndex: Int, beatIndex: Int, specimens: DeckSpecimenRegistry): String {
    val slides = ZoomNavigation.playedSlides(document)
    val slide = slides.getOrNull(sceneIndex)
    return formatStudioBreadcrumb(
        sceneIndex = sceneIndex,
        sceneCount = slides.size,
        title = slide?.let { DeckDisplayNames.slideName(it, specimens) },
        beatIndex = beatIndex,
        beatCount = slide?.beats?.size ?: 1,
    )
}

/** Quote characters stripped from slide titles before the breadcrumb wraps them in its own quotes. */
private val BreadcrumbQuoteChars = charArrayOf('"', '\u201C', '\u201D', '\u201E')

/** Background painted behind the App Bar (and the Studio shell): opaque, theme-aware panel colour. */
@Composable
fun studioChromeBackground(): Color = JewelTheme.globalColors.panelBackground

/**
 * `52 · 270` issues badge copy (or `52 · 270 · 4` when Insights is active and checked).
 */
fun formatIssuesBadge(
    errorCount: Int,
    warningCount: Int,
    insightCount: Int? = null,
): String = if (insightCount != null) {
    "$errorCount · $warningCount · $insightCount"
} else {
    "$errorCount · $warningCount"
}

/**
 * Single 36dp full-width Studio application bar:
 * - **Left:** deck switcher, Overview button and the breadcrumb (a Quick Jump button).
 * - **Center:** `Edit | Review | Present` segmented mode control (truly centered, 12dp clear each side).
 * - **Right:** save state, Undo / Redo, Theme (`F7`), the Issues entry (`F8`, with its Insights options), Timeline (`F9`),
 *   Presenter View (`F2`), the inspector toggle and a pinned `⋯`. [AppBarOverflowRow] measures them:
 *   labels go first, then actions move into `⋯` in [AppBarSlot.collapseRank] order, so nothing clips.
 *
 * Each of the three parts is one Tab stop, like IntelliJ's main toolbar (#240). The left and right
 * parts are roving focus groups ([AppBarRoving]): the arrow keys, `Home` and `End` move a highlight
 * between their controls, skipping disabled ones, and `Enter` or `Space` runs the highlighted control.
 * The mode switch is a Jewel segmented control and keeps its own arrows.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StudioAppBar(
    model: StudioAppBarModel,
    actions: StudioAppBarActions,
    deckSwitcher: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    hotReloadStatus: (@Composable () -> Unit)? = null,
) {
    val globalColors = JewelTheme.globalColors
    // The bar spans the window in Studio, so its inset starts at 0.
    val barWidth = remember { WindowRelativeWidth(initialInsetPx = 0) }
    val widthClass by rememberAppBarWidthClass(barWidth, NarrowAppBarWidth, BreadcrumbMinWidth)
    // The Issues entry and Insert compose in two forms (see AppBarOverflowRow). Each keeps one open
    // state for both forms here, so a form switch never closes its popup. The Insights popup itself
    // is shown once, by InsightsOptionsPopupHost below.
    val insightsPopup = remember { mutableStateOf(false) }
    val insightsAnchor = remember { InsightsOptionsAnchor() }
    val insertMenu = remember { mutableStateOf(false) }
    // While any of the bar's popups is open or a button is down on the bar, the bar keeps its layout (see
    // AppBarLayoutHold), and the Issues entry keeps the counts it showed, which are its label.
    val layoutHold = remember { AppBarLayoutHold() }
    val issuesBadgeModel = remember { HeldWhileOpen(model) }.pick(model, layoutHold.held)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(StudioAppBarHeight)
            // `toolwindowBackground` is Unspecified in standalone Jewel, which left the bar transparent
            // (light window paint showing through under dark-theme text). Always paint the panel colour.
            .background(studioChromeBackground())
            .testTag("ciacola-studio-app-bar")
            .measureWindowInset(barWidth, LocalWindowInfo.current)
            .holdAppBarLayoutWhilePressed(layoutHold)
            .onPlaced { insightsAnchor.bar = it },
    ) {
        val narrow = widthClass.narrow
        val showBreadcrumb = widthClass.showBreadcrumb
        val overflowState = remember { AppBarOverflowState() }
        val hasInsertAction = actions.onInsertElement != null || actions.onInsertSlide != null
        val slots = remember(hasInsertAction) {
            if (hasInsertAction) AppBarSlot.entries else AppBarSlot.entries.filter { it != AppBarSlot.Insert }
        }
        // The left and right parts are one Tab stop each, like IntelliJ's main toolbar (#240).
        val roving = remember { AppBarRoving() }
        val leftItems = appBarLeftItems(hasDeckSwitcher = true, actions.onToggleOverview != null, showBreadcrumb && actions.onOpenQuickJump != null)
        val rightItems = appBarRightItems(slots, overflowState.hidden, hasAgent = model.agent != null)
        if (roving.leftItems != leftItems) roving.leftItems = leftItems
        if (roving.rightItems != rightItems) roving.rightItems = rightItems
        val canInsert = canInsertFromAppBar(model, actions)
        val insertShown = AppBarSlot.Insert in slots && AppBarSlot.Insert !in overflowState.hidden
        LaunchedEffect(canInsert, insertShown) {
            if (!canInsert || !insertShown) insertMenu.value = false
        }
        val issuesShown = AppBarSlot.Issues !in overflowState.hidden
        LaunchedEffect(issuesShown) {
            // In `⋯` the entry has no chevron to open under; `⋯` lists the Insights options instead.
            if (!issuesShown) insightsPopup.value = false
        }
        CompositionLocalProvider(LocalAppBarRoving provides roving, LocalAppBarLayoutHold provides layoutHold) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .padding(horizontal = if (narrow) 6.dp else 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val modePadding = if (narrow) 4.dp else 12.dp
                Row(
                    // The breadcrumb keeps ModeSwitchGap clear of the switch; the rest of the gap is the
                    // left group's own end padding, so both groups keep equal weight and the switch stays centered.
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = ModeSwitchGap - modePadding)
                        .appBarGroup(roving.left, leftItems, "Deck navigation", isEnabled = { appBarItemEnabled(it, model, actions) }) {
                            roving.activate(it, model, actions)
                        }
                        .testTag("ciacola-app-bar-left"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(modifier = Modifier.widthIn(max = if (narrow) 180.dp else 240.dp)) {
                        deckSwitcher()
                    }
                    actions.onToggleOverview?.let { onToggleOverview ->
                        IconActionButton(
                            key = AllIconsKeys.Graph.Grid,
                            contentDescription = "Show Overview",
                            enabled = model.noUsableDeck.allows(StudioActions.Overview),
                            focusable = appBarItemFocusable(AppBarItem.Overview),
                            onClick = {
                                roving.highlight(AppBarItem.Overview)
                                onToggleOverview()
                            },
                            modifier = Modifier.appBarItem(AppBarItem.Overview).testTag("ciacola-app-bar-overview").clipDisabledFilter(),
                            tooltip = {
                                ShortcutTooltipContent(
                                    "Show Overview",
                                    StudioKeymap.Default.shortcutText(StudioActions.Overview),
                                    model.noUsableDeck.unavailableReason(StudioActions.Overview),
                                )
                            },
                        )
                    }
                    // Only hot-reload runs pass a status; normal runs keep the bar exactly as before.
                    hotReloadStatus?.invoke()
                    if (showBreadcrumb) {
                        Divider(Orientation.Vertical, Modifier.height(16.dp))
                        AppBarBreadcrumb(
                            text = model.breadcrumb,
                            onOpenQuickJump = actions.onOpenQuickJump,
                            disabledReason = model.noUsableDeck.unavailableReason(StudioActions.JumpToSlide),
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }

                StudioModeSegmentedControl(
                    mode = model.mode,
                    onSelectMode = actions.onSelectMode,
                    noUsableDeck = model.noUsableDeck,
                    segmentWidth = if (narrow) 54.dp else 64.dp,
                    modifier = Modifier.padding(horizontal = modePadding),
                )

                AppBarOverflowRow(
                    state = overflowState,
                    slots = slots,
                    spacing = if (narrow) 2.dp else 4.dp,
                    // The save state and the agent status never leave the bar. Each keeps one width in
                    // every state, so a save warning or an agent change never moves the bar.
                    isPinned = { it == AppBarSlot.SaveState || it == AppBarSlot.Agent },
                    // The Issues entry's counts are its label. Short of room, it shows one icon before any
                    // action moves into `⋯`, so a deck check never pushes an action off the bar.
                    lateLabels = setOf(AppBarSlot.Issues),
                    held = { layoutHold.held },
                    hasLabel = {
                        it == AppBarSlot.Issues ||
                            it == AppBarSlot.SaveState ||
                            it == AppBarSlot.Theme ||
                            it == AppBarSlot.Insert ||
                            it == AppBarSlot.Timeline ||
                            it == AppBarSlot.Presenter
                    },
                    modifier = Modifier
                        .weight(1f)
                        .appBarGroup(roving.right, rightItems, "App Bar actions", isEnabled = { appBarItemEnabled(it, model, actions) }) {
                            roving.activate(it, model, actions)
                        }
                        .testTag("ciacola-app-bar-right"),
                    slotContent = { slot, labelled, visible ->
                        AppBarSlotContent(slot, model, actions, labelled, visible, narrow, insightsPopup, insightsAnchor, insertMenu, issuesBadgeModel)
                    },
                    overflow = {
                        AppBarOverflowMenuButton(
                            model = model,
                            actions = actions,
                            hidden = overflowState.hidden,
                        )
                    },
                )
            }
        }
        Divider(
            Orientation.Horizontal,
            Modifier.fillMaxWidth().align(Alignment.BottomCenter),
        )
        CompositionLocalProvider(LocalAppBarRoving provides roving, LocalAppBarLayoutHold provides layoutHold) {
            InsightsOptionsPopupHost(
                model = model,
                actions = actions,
                popupState = insightsPopup,
                anchor = insightsAnchor,
                shown = issuesShown,
                labelled = { AppBarSlot.Issues !in overflowState.unlabelled },
                onRestoreStageFocus = actions.onRestoreStageFocus,
            )
        }
    }
}

/** One right-hand App Bar action; `⋯` lists the same actions when [AppBarOverflowRow] has no room for them. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppBarSlotContent(
    slot: AppBarSlot,
    model: StudioAppBarModel,
    actions: StudioAppBarActions,
    labelled: Boolean,
    visible: Boolean,
    narrow: Boolean,
    insightsPopup: MutableState<Boolean>,
    insightsAnchor: InsightsOptionsAnchor,
    insertMenu: MutableState<Boolean>,
    /** The model the Issues entry takes its counts from: [model], or the one it showed when the layout became held. */
    issuesBadgeModel: StudioAppBarModel,
) {
    val keymap = StudioKeymap.Default
    val roving = LocalAppBarRoving.current
    // Labelled slots compose both expanded and icon-only forms; tag only the visible one so unmerged queries stay unique.
    fun slotTag(tag: String): String = if (visible) tag else ""
    when (slot) {
        // Save state sits left of Undo/Redo so its width changes never shift the buttons.
        // Short on room, it turns into an icon with the same tooltip instead of moving into `⋯`.
        AppBarSlot.SaveState -> SaveStateIndicator(model.saveState, iconOnly = !labelled, testTag = slotTag("ciacola-app-bar-save-state"))
        AppBarSlot.Undo -> AppBarButton(
            icon = AllIconsKeys.Actions.Undo,
            label = null,
            tooltip = model.undoTitle,
            shortcut = keymap.shortcutText(StudioActions.Undo),
            disabledReason = undoDisabledReason(model, "undo"),
            enabled = appBarItemEnabled(AppBarItem.Undo, model, actions),
            testTag = "ciacola-app-bar-undo",
            item = AppBarItem.Undo,
            onRestoreStageFocus = actions.onRestoreStageFocus,
            onClick = actions.onUndo,
        )
        AppBarSlot.Redo -> {
            AppBarButton(
                icon = AllIconsKeys.Actions.Redo,
                label = null,
                tooltip = model.redoTitle,
                shortcut = keymap.shortcutText(StudioActions.Redo),
                disabledReason = undoDisabledReason(model, "redo"),
                enabled = appBarItemEnabled(AppBarItem.Redo, model, actions),
                testTag = "ciacola-app-bar-redo",
                item = AppBarItem.Redo,
                onRestoreStageFocus = actions.onRestoreStageFocus,
                onClick = actions.onRedo,
            )
            AppBarDivider()
        }
        AppBarSlot.Theme -> AppBarButton(
            icon = AllIconsKeys.Toolwindows.ToolWindowPalette,
            label = if (labelled) "Theme" else null,
            tooltip = if (model.themeOpen) "Hide Deck Theme" else "Show Deck Theme",
            shortcut = keymap.shortcutText(StudioActions.DeckTheme),
            toggled = model.themeOpen,
            disabledReason = model.noUsableDeck.unavailableReason(StudioActions.DeckTheme),
            enabled = model.noUsableDeck.allows(StudioActions.DeckTheme),
            showTooltip = !model.themeOpen,
            testTag = slotTag("ciacola-app-bar-theme"),
            item = AppBarItem.Theme,
            onRestoreStageFocus = actions.onRestoreStageFocus,
            onClick = actions.onToggleTheme,
        )
        AppBarSlot.Insert -> {
            // One open state for both forms (see StudioAppBar), which also closes it when Insert
            // moves into `⋯` or cannot insert.
            var insertExpanded by insertMenu
            val canInsert = canInsertFromAppBar(model, actions)
            AppBarOpenRequests(AppBarItem.Insert) { if (visible && canInsert) insertExpanded = true }
            InsertAppBarButton(
                model = model,
                actions = actions,
                canInsert = canInsert,
                showLabel = labelled,
                expanded = visible && insertExpanded,
                testTag = slotTag("ciacola-app-bar-insert"),
                onExpandedChange = { insertExpanded = it },
            )
        }
        AppBarSlot.Issues -> IssuesAppBarEntry(
            model = model,
            badgeModel = issuesBadgeModel,
            actions = actions,
            compact = narrow,
            onRestoreStageFocus = actions.onRestoreStageFocus,
            labelled = labelled,
            visible = visible,
            popupState = insightsPopup,
            anchor = insightsAnchor,
        )
        AppBarSlot.Timeline -> AppBarButton(
            icon = AllIconsKeys.General.Layout,
            // F9 (StudioActions.Timeline) expands and collapses the tracks; the collapsed bar stays on
            // screen either way.
            label = if (labelled) "Tracks" else null,
            tooltip = if (model.timelineOpen) "Collapse Timeline Tracks" else "Expand Timeline Tracks",
            shortcut = keymap.shortcutText(StudioActions.Timeline),
            toggled = model.timelineOpen,
            disabledReason = model.noUsableDeck.unavailableReason(StudioActions.Timeline),
            enabled = model.noUsableDeck.allows(StudioActions.Timeline),
            testTag = slotTag("ciacola-app-bar-timeline"),
            item = AppBarItem.Timeline,
            onRestoreStageFocus = actions.onRestoreStageFocus,
            onClick = actions.onToggleTimeline,
        )
        AppBarSlot.Presenter -> AppBarButton(
            icon = AllIconsKeys.Actions.Preview,
            label = if (labelled) "Presenter" else null,
            tooltip = if (model.presenterOpen) "Close Presenter View" else "Open Presenter View",
            shortcut = keymap.shortcutText(StudioActions.PresenterView),
            toggled = model.presenterOpen,
            disabledReason = model.noUsableDeck.unavailableReason(StudioActions.PresenterView),
            enabled = model.noUsableDeck.allows(StudioActions.PresenterView),
            testTag = slotTag("ciacola-app-bar-presenter"),
            item = AppBarItem.Presenter,
            onRestoreStageFocus = actions.onRestoreStageFocus,
            // Opening: leave the button before the Presenter OS window takes over.
            restoreFocusBeforeClick = !model.presenterOpen,
            onClick = actions.onTogglePresenter,
        )
        AppBarSlot.Agent -> model.agent?.let { agent ->
            AgentStatusAppBarButton(agent, model.mode, slotTag("ciacola-app-bar-agent"), actions.agentActions)
        }
        AppBarSlot.Inspector -> {
            val description = if (model.inspectorVisible) "Hide Inspector" else "Show Inspector"
            ToggleableIconActionButton(
                key = AllIconsKeys.Actions.Properties,
                contentDescription = description,
                value = model.inspectorVisible,
                enabled = model.noUsableDeck.allows(StudioActions.Inspector),
                focusable = appBarItemFocusable(AppBarItem.Inspector),
                onValueChange = {
                    roving?.highlight(AppBarItem.Inspector)
                    actions.onToggleInspector()
                },
                modifier = Modifier.appBarItem(AppBarItem.Inspector).testTag("ciacola-app-bar-inspector").clipDisabledFilter(),
                tooltip = {
                    ShortcutTooltipContent(description, keymap.shortcutText(StudioActions.Inspector), model.noUsableDeck.unavailableReason(StudioActions.Inspector))
                },
            )
        }
    }
}

internal fun canInsertFromAppBar(
    model: StudioAppBarModel,
    actions: StudioAppBarActions,
): Boolean = model.mode == StudioMode.Edit &&
    model.saveState != StudioSaveState.ReadOnly &&
    model.noUsableDeck.allows(StudioActions.InsertSlide) &&
    (actions.onInsertElement != null || actions.onInsertSlide != null)

/** Whether Insert ▸ Text, Shape and Image can run: [canInsertFromAppBar] and a slide to put them on. */
internal fun canInsertContentFromAppBar(model: StudioAppBarModel, actions: StudioAppBarActions): Boolean =
    canInsertFromAppBar(model, actions) && model.noUsableDeck.allowsSlideContent && actions.onInsertElement != null

@Composable
private fun InsertAppBarButton(
    model: StudioAppBarModel,
    actions: StudioAppBarActions,
    canInsert: Boolean,
    showLabel: Boolean,
    expanded: Boolean,
    testTag: String = "ciacola-app-bar-insert",
    onExpandedChange: (Boolean) -> Unit,
) {
    val disabledReason = when {
        model.noUsableDeck?.allows(StudioActions.InsertSlide) == false -> model.noUsableDeck.reason
        model.saveState == StudioSaveState.ReadOnly -> "This deck is read-only"
        model.mode != StudioMode.Edit -> "Switch to Edit mode to insert elements or slides"
        else -> "Insert is unavailable"
    }
    Box {
        AppBarButton(
            icon = AllIconsKeys.General.Add,
            label = if (showLabel) "Insert" else null,
            tooltip = "Insert text, shape, image, or slide",
            disabledReason = disabledReason,
            enabled = canInsert,
            testTag = testTag,
            item = AppBarItem.Insert,
            onRestoreStageFocus = actions.onRestoreStageFocus,
            restoreFocusBeforeClick = true,
            onClick = { onExpandedChange(!expanded) },
        )
        if (expanded && canInsert) {
            HoldAppBarLayout()
            PopupMenu(
                onDismissRequest = {
                    onExpandedChange(false)
                    true
                },
                horizontalAlignment = Alignment.Start,
                popupProperties = PopupProperties(focusable = true),
                modifier = Modifier
                    .widthIn(min = 160.dp)
                    .testTag("ciacola-app-bar-insert-menu"),
            ) {
                selectableItem(
                    selected = false,
                    enabled = canInsertContentFromAppBar(model, actions),
                    onClick = {
                        onExpandedChange(false)
                        actions.onInsertElement?.invoke(InsertElementKind.Text)
                    },
                ) {
                    Text(
                        text = "Text",
                        style = JewelTheme.typography.regular,
                        modifier = Modifier.testTag("ciacola-insert-menu-text"),
                    )
                }
                selectableItem(
                    selected = false,
                    enabled = canInsertContentFromAppBar(model, actions),
                    onClick = {
                        onExpandedChange(false)
                        actions.onInsertElement?.invoke(InsertElementKind.Shape)
                    },
                ) {
                    Text(
                        text = "Shape",
                        style = JewelTheme.typography.regular,
                        modifier = Modifier.testTag("ciacola-insert-menu-shape"),
                    )
                }
                selectableItem(
                    selected = false,
                    enabled = canInsertContentFromAppBar(model, actions),
                    onClick = {
                        onExpandedChange(false)
                        actions.onInsertElement?.invoke(InsertElementKind.Image)
                    },
                ) {
                    Text(
                        text = "Image\u2026",
                        style = JewelTheme.typography.regular,
                        modifier = Modifier.testTag("ciacola-insert-menu-image"),
                    )
                }
                separator()
                selectableItem(
                    selected = false,
                    enabled = actions.onInsertSlide != null,
                    keybinding = StudioKeymap.Default.shortcutText(StudioActions.InsertSlide)?.let { setOf(it) },
                    onClick = {
                        onExpandedChange(false)
                        actions.onInsertSlide?.invoke()
                    },
                ) {
                    Text(
                        text = "Slide",
                        style = JewelTheme.typography.regular,
                        modifier = Modifier.testTag("ciacola-insert-menu-slide"),
                    )
                }
            }
        }
    }
}

@Composable
private fun AppBarOverflowMenuButton(
    model: StudioAppBarModel,
    actions: StudioAppBarActions,
    hidden: Set<AppBarSlot>,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        AppBarButton(
            icon = AllIconsKeys.General.Ellipsis,
            label = null,
            tooltip = "More actions, export & motion",
            testTag = "ciacola-app-bar-overflow",
            item = AppBarItem.More,
            onRestoreStageFocus = actions.onRestoreStageFocus,
            restoreFocusBeforeClick = true,
            onClick = { expanded = !expanded },
        )
        AppBarOpenRequests(AppBarItem.More) { expanded = true }
        if (expanded) {
            // Keeps the `⋯` entries the same while the menu is open.
            HoldAppBarLayout()
            PopupMenu(
                onDismissRequest = {
                    expanded = false
                    true
                },
                horizontalAlignment = Alignment.End,
                popupProperties = PopupProperties(focusable = true),
                modifier = Modifier
                    .widthIn(min = 210.dp, max = 280.dp)
                    .testTag("ciacola-app-bar-overflow-menu"),
            ) {
                hiddenSlotItems(hidden, model, actions, onDone = { expanded = false })
                // A plain command: the label already says what it does, so the row is never drawn
                // selected (Jewel's `selected` is a highlight, not a check mark).
                selectableItem(
                    selected = false,
                    enabled = model.noUsableDeck.allows(StudioActions.Inspector),
                    keybinding = StudioKeymap.Default.shortcutText(StudioActions.Inspector)?.let { setOf(it) },
                    onClick = {
                        expanded = false
                        actions.onToggleInspector()
                    },
                ) {
                    Text(
                        text = if (model.inspectorVisible) "Hide Inspector" else "Show Inspector",
                        style = JewelTheme.typography.regular,
                        modifier = Modifier.testTag("ciacola-overflow-toggle-inspector"),
                    )
                }
                separator()
                selectableItem(
                    selected = false,
                    enabled = !model.isExporting && actions.onExportPdf != null && model.noUsableDeck.allows(StudioActions.ExportPdf),
                    onClick = {
                        expanded = false
                        actions.onExportPdf?.invoke()
                    },
                ) {
                    Text(
                        text = "Export PDF…",
                        style = JewelTheme.typography.regular,
                        modifier = Modifier.testTag("ciacola-overflow-export-pdf"),
                    )
                }
                selectableItem(
                    selected = false,
                    enabled = !model.isExporting && actions.onExportVideo != null && model.noUsableDeck.allows(StudioActions.ExportVideo),
                    onClick = {
                        expanded = false
                        actions.onExportVideo?.invoke()
                    },
                ) {
                    Text(
                        text = "Export Video (MP4)…",
                        style = JewelTheme.typography.regular,
                        modifier = Modifier.testTag("ciacola-overflow-export-video"),
                    )
                }
                separator()
                selectableItem(
                    selected = model.reducedMotion,
                    enabled = actions.onToggleReducedMotion != null,
                    onClick = {
                        expanded = false
                        actions.onToggleReducedMotion?.invoke()
                    },
                ) {
                    Text(
                        text = "Reduced Motion",
                        style = JewelTheme.typography.regular,
                        modifier = Modifier.testTag("ciacola-overflow-reduced-motion"),
                    )
                }
                selectableItem(
                    selected = model.ambientLoopsPaused,
                    enabled = actions.onToggleAmbientLoopsPaused != null,
                    onClick = {
                        expanded = false
                        actions.onToggleAmbientLoopsPaused?.invoke()
                    },
                ) {
                    Text(
                        text = "Pause Ambient Loops",
                        style = JewelTheme.typography.regular,
                        modifier = Modifier.testTag("ciacola-overflow-pause-loops"),
                    )
                }
                actions.developerActions?.let { developer ->
                    separator()
                    developerSubmenu(developer, onDone = { expanded = false })
                }
            }
        }
    }
}

/**
 * `Edit | Review | Present`: Jewel's stock [SegmentedControl] (#152). It is one Tab stop, and `←` / `→`
 * switch the mode. Each segment's name is its mode; the current mode is in its semantics. Jewel
 * reacts to the arrows on key-up, so the key-down is consumed here and never reaches the stage's
 * slide keys.
 */
@Composable
fun StudioModeSegmentedControl(
    mode: StudioMode,
    onSelectMode: (StudioMode) -> Unit,
    modifier: Modifier = Modifier,
    segmentWidth: Dp = 64.dp,
    /** A deck with nothing to show stays in Edit: the switch is disabled, and Review and Present say why. */
    noUsableDeck: StudioNoUsableDeck? = null,
) {
    val keymap = StudioKeymap.Default
    val latestOnSelectMode by rememberUpdatedState(onSelectMode)
    // Built once for each mode and deck state: an App Bar recomposition (each move of a drag) passes
    // the same list, so Jewel skips the segments.
    val buttons = remember(mode, noUsableDeck, segmentWidth) { StudioMode.entries.map { entry ->
        val action = StudioActions.Modes[entry.ordinal]
        SegmentedControlButtonData(
            selected = entry == mode,
            content = {
                StudioCompositionProbe.composed(StudioCompositionProbe.AppBarModeSegment, entry.name)
                ShortcutTooltip(entry.tooltip, keymap.shortcutText(action), detail = noUsableDeck.unavailableReason(action)) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = entry.label,
                            maxLines = 1,
                            softWrap = false,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.widthIn(min = segmentWidth - ModeSegmentHorizontalPadding),
                        )
                        Box(Modifier.matchParentSize().automationHandle("ciacola-app-bar-mode-${entry.name.lowercase()}", entry == mode))
                    }
                }
            },
            onSelect = { if (entry != mode) latestOnSelectMode(entry) },
        )
    } }
    // The wrapper keeps ← / → from the window's playhead binding, so the arrows change the mode.
    Box(modifier.keepsPlayheadArrows(), propagateMinConstraints = true) {
        SegmentedControl(
            buttons = buttons,
            enabled = StudioActions.Modes.all { noUsableDeck.allows(it) },
            modifier = Modifier
                .onKeyEvent { event ->
                    event.type == KeyEventType.KeyDown && (event.key == Key.DirectionLeft || event.key == Key.DirectionRight)
                }
                .semantics { contentDescription = "Studio mode" }
                .testTag("ciacola-app-bar-mode"),
        )
    }
}

/** Jewel's own horizontal padding inside a segment, taken off [StudioModeSegmentedControl]'s segment width. */
private val ModeSegmentHorizontalPadding: Dp = 24.dp

/**
 * One App Bar action on stock Jewel toolbar buttons (#152): a Jewel action button, or a Jewel toggle
 * button when [toggled] is set, so Jewel draws hover, press, focus and the on state, and the state is
 * in the semantics. A pointer click hands the keyboard back to the stage; Space or Enter keeps it.
 * With an [item], the button is a control of the App Bar's roving groups: not a Tab stop of its own,
 * ringed while its group highlights it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AppBarButton(
    icon: IconKey?,
    label: String?,
    tooltip: String,
    testTag: String,
    shortcut: String? = null,
    disabledReason: String? = null,
    enabled: Boolean = true,
    toggled: Boolean? = null,
    showTooltip: Boolean = true,
    item: AppBarItem? = null,
    onRestoreStageFocus: () -> Unit = {},
    restoreFocusBeforeClick: Boolean = false,
    onClick: () -> Unit,
) {
    val activation = rememberPointerActivationTracker(onRestoreStageFocus)
    val roving = LocalAppBarRoving.current
    val focusable = appBarItemFocusable(item)
    val modifier = Modifier
        .appBarItem(item)
        .trackPointerActivation(activation)
        .height(AppBarButtonHeight)
        .semantics { contentDescription = tooltip }
        .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier)
    val activate = {
        if (item != null) roving?.highlight(item)
        activation.run(onClick, onRestoreStageFocus, restoreFocusBeforeClick)
    }
    ShortcutTooltip(tooltip, shortcut, detail = disabledReason.takeUnless { enabled }, enabled = showTooltip) {
        if (toggled != null) {
            ToggleableIconButton(value = toggled, onValueChange = { activate() }, modifier = modifier.clipDisabledFilter(), enabled = enabled, focusable = focusable) {
                AppBarButtonContent(icon, label)
            }
        } else {
            ActionButton(onClick = activate, modifier = modifier.clipDisabledFilter(), enabled = enabled, focusable = focusable, contentPadding = PaddingValues()) {
                AppBarButtonContent(icon, label)
            }
        }
    }
}

/** The App Bar buttons' height: a 16dp icon with Jewel's toolbar padding. */
internal val AppBarButtonHeight: Dp = 26.dp

/** An App Bar button's icon and optional label. Jewel greys both out when the button is disabled. */
@Composable
internal fun AppBarButtonContent(icon: IconKey?, label: String?) {
    Row(
        modifier = Modifier.padding(horizontal = if (label == null) 1.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (icon != null) Icon(key = icon, contentDescription = null, modifier = Modifier.size(16.dp))
        if (label != null) Text(text = label, style = JewelTheme.typography.regular, maxLines = 1)
    }
}

/** Why Undo or Redo ([verb]) is disabled: a read-only deck has no history, otherwise there is nothing to step. */
internal fun undoDisabledReason(model: StudioAppBarModel, verb: String): String =
    model.noUsableDeck.unavailableReason(StudioActions.Undo)
        ?: if (model.saveState == StudioSaveState.ReadOnly) "This deck is read-only" else "Nothing to $verb"

@Composable
private fun AppBarDivider() {
    Divider(Orientation.Vertical, Modifier.padding(horizontal = 4.dp).height(16.dp))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SaveStateIndicator(state: StudioSaveState, iconOnly: Boolean, testTag: String) {
    val globalColors = JewelTheme.globalColors
    val palette = JewelTheme.colorPalette
    val isDark = JewelTheme.isDark
    val tint = when (state) {
        StudioSaveState.Saved -> globalColors.text.info
        StudioSaveState.Saving -> globalColors.text.info
        StudioSaveState.ReadOnly -> globalColors.text.info
        StudioSaveState.NotLoaded -> globalColors.text.info
        StudioSaveState.Conflict, StudioSaveState.Failed, StudioSaveState.Invalid ->
            palette.redOrNull(if (isDark) 7 else 4) ?: globalColors.text.error
    }
    val tooltip = saveStateTooltip(state)
    val description = "Save state: ${state.label}"
    Tooltip(tooltip = { Text(if (iconOnly) "${state.label}: $tooltip" else tooltip) }) {
        if (iconOnly) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .semantics { contentDescription = description }
                    .then(if (testTag.isEmpty()) Modifier else Modifier.testTag(testTag)),
                contentAlignment = Alignment.Center,
            ) {
                saveStateIcon(state)?.let { Icon(key = it, contentDescription = null) }
            }
        } else {
            // Every state takes the width of the widest label, so a save state change never moves
            // the bar. The other labels are measured for their width, but not placed.
            Layout(
                content = {
                    for (each in StudioSaveState.entries) {
                        Text(
                            text = each.label,
                            style = JewelTheme.typography.regular,
                            color = tint,
                            maxLines = 1,
                            textAlign = TextAlign.End,
                            modifier = if (each == state) Modifier else Modifier.clearAndSetSemantics {},
                        )
                    }
                },
                modifier = Modifier
                    .widthIn(min = 64.dp)
                    .padding(horizontal = 4.dp)
                    .semantics { contentDescription = description }
                    .then(if (testTag.isEmpty()) Modifier else Modifier.testTag(testTag)),
            ) { measurables, constraints ->
                val loose = constraints.copy(minWidth = 0, minHeight = 0)
                val labels = measurables.map { it.measure(loose) }
                val width = maxOf(constraints.minWidth, labels.maxOf { it.width })
                val height = maxOf(constraints.minHeight, labels.maxOf { it.height })
                val shown = labels[state.ordinal]
                layout(width, height) {
                    // End-aligned, like the label was before.
                    shown.placeRelative(width - shown.width, (height - shown.height) / 2)
                }
            }
        }
    }
}

private fun saveStateTooltip(state: StudioSaveState): String = when (state) {
    StudioSaveState.Saved -> "All edits are saved to the .deck.json file"
    StudioSaveState.Saving -> "Edits are being written to the .deck.json file"
    StudioSaveState.ReadOnly -> "This deck is bundled read-only; edits are disabled"
    StudioSaveState.Conflict -> "The file changed on disk; resolve the conflict in the sync banner"
    StudioSaveState.Failed -> "The last save failed; see the sync banner for details"
    StudioSaveState.Invalid -> "The file on disk is not valid JSON; see the sync banner"
    StudioSaveState.NotLoaded -> "The deck file is not loaded, so there is nothing to save"
}

/**
 * The compact save-state icon, used when the App Bar has no room for the text label. A deck that did
 * not load shows no icon at all: a check, an info mark or a warning would each claim something about
 * a file Studio never read, and the panel below already explains the problem.
 */
internal fun saveStateIcon(state: StudioSaveState): IconKey? = when (state) {
    StudioSaveState.NotLoaded -> null
    StudioSaveState.Saved -> AllIconsKeys.General.GreenCheckmark
    StudioSaveState.Saving -> AllIconsKeys.Actions.Refresh
    StudioSaveState.ReadOnly -> AllIconsKeys.General.Information
    StudioSaveState.Conflict -> AllIconsKeys.General.Warning
    StudioSaveState.Failed, StudioSaveState.Invalid -> AllIconsKeys.General.Error
}

/**
 * Remembers whether the next App Bar button activation came from a pointer (mouse/trackpad) or the
 * keyboard, so pointer clicks hand focus back to the stage while keyboard activation keeps it.
 */
internal class PointerActivationTracker {
    var fromPointer: Boolean = false

    /** Bumped per pointer activation so the stage focus is re-asserted once the click's UI settles. */
    var settledRestoreRequests by mutableIntStateOf(0)

    fun run(onClick: () -> Unit, onRestoreStageFocus: () -> Unit, restoreBefore: Boolean) {
        val pointer = fromPointer
        fromPointer = false
        if (pointer && restoreBefore) onRestoreStageFocus()
        onClick()
        if (pointer && !restoreBefore) onRestoreStageFocus()
        // Never re-touch focus after an action that opened another OS window (Presenter).
        if (pointer && !restoreBefore) settledRestoreRequests++
    }
}

/**
 * The action may reshape the window (e.g. expanding the docked Timeline re-lays out the stage),
 * which can drop the focus restored synchronously; re-assert it after the next frame.
 */
@Composable
internal fun rememberPointerActivationTracker(onRestoreStageFocus: () -> Unit): PointerActivationTracker {
    val tracker = remember { PointerActivationTracker() }
    val restore by rememberUpdatedState(onRestoreStageFocus)
    LaunchedEffect(tracker.settledRestoreRequests) {
        if (tracker.settledRestoreRequests == 0) return@LaunchedEffect
        withFrameNanos {}
        restore()
    }
    return tracker
}

/**
 * Flags pointer presses (observed on the initial pass, so it works even when the click itself
 * disables the button) and clears the flag on Space/Enter key-down or when focus leaves.
 * Must be placed before `clickable` so it wraps the button's focus target.
 */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.trackPointerActivation(tracker: PointerActivationTracker): Modifier =
    this
        .onFocusChanged { if (!it.isFocused) tracker.fromPointer = false }
        .onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown &&
                (event.key == Key.Spacebar || event.key.isEnterKey())
            ) {
                tracker.fromPointer = false
            }
            false
        }
        .onPointerEvent(PointerEventType.Press, PointerEventPass.Initial) { tracker.fromPointer = true }
