package dev.sebastiano.ciacola.studio

import dev.bnorm.storyboard.easel.isEnterKey
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.ToggleableIconActionButton
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ColorFilter
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.inspector.insights.VisualCritiqueRunState
import dev.sebastiano.ciacola.review.ReviewAgentSnapshot
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltip
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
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
)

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
     * activation (Tab → Space/Enter) keeps focus on the button.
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
)

/**
 * Plain-language location breadcrumb: `Slide 3 of 136 · "Title" · Build 1 of 2`.
 *
 * Blank titles fall back to omitting the title segment (the slide number already reads
 * `Slide N`), and single-build slides omit the build segment.
 */
fun formatStudioBreadcrumb(
    sceneIndex: Int,
    sceneCount: Int,
    title: String?,
    beatIndex: Int,
    beatCount: Int,
): String {
    val count = sceneCount.coerceAtLeast(1)
    val slide = "Slide ${(sceneIndex + 1).coerceIn(1, count)} of $count"
    val cleanTitle = title?.trim()?.trim(*BreadcrumbQuoteChars)?.trim()?.takeIf { it.isNotEmpty() }
    val builds = beatCount.coerceAtLeast(1)
    return buildString {
        append(slide)
        if (cleanTitle != null) append(" · \u201C").append(cleanTitle).append('\u201D')
        if (builds > 1) append(" · Build ${(beatIndex + 1).coerceIn(1, builds)} of $builds")
    }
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
 * - **Right:** save state, Undo / Redo, Theme (`F7`), Hector, Issues badge (`F8`), Timeline (`F9`),
 *   Presenter View (`F2`), the inspector toggle and a pinned `⋯`. [AppBarOverflowRow] measures them:
 *   labels go first, then actions move into `⋯` in [AppBarSlot.collapseRank] order, so nothing clips.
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
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(StudioAppBarHeight)
            // `toolwindowBackground` is Unspecified in standalone Jewel, which left the bar transparent
            // (light window paint showing through under dark-theme text). Always paint the panel colour.
            .background(studioChromeBackground())
            .testTag("ciacola-studio-app-bar"),
    ) {
        val narrow = maxWidth < NarrowAppBarWidth
        val showBreadcrumb = maxWidth >= BreadcrumbMinWidth
        val overflowState = remember { AppBarOverflowState() }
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
                modifier = Modifier.weight(1f).padding(end = ModeSwitchGap - modePadding).testTag("ciacola-app-bar-left"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(modifier = Modifier.widthIn(max = if (narrow) 180.dp else 240.dp)) {
                    deckSwitcher()
                }
                actions.onToggleOverview?.let { onToggleOverview ->
                    IconActionButton(
                        key = AllIconsKeys.Graph.Grid,
                        contentDescription = "Show overview",
                        onClick = onToggleOverview,
                        modifier = Modifier.testTag("ciacola-app-bar-overview"),
                        tooltip = {
                            ShortcutTooltipContent("Show overview", StudioKeymap.Default.shortcutText(StudioActions.Overview))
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
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }

            StudioModeSegmentedControl(
                mode = model.mode,
                onSelectMode = actions.onSelectMode,
                segmentWidth = if (narrow) 54.dp else 64.dp,
                modifier = Modifier.padding(horizontal = modePadding),
            )

            val hasInsertAction = actions.onInsertElement != null || actions.onInsertSlide != null
            val slots = remember(hasInsertAction) {
                if (hasInsertAction) AppBarSlot.entries else AppBarSlot.entries.filter { it != AppBarSlot.Insert }
            }
            AppBarOverflowRow(
                state = overflowState,
                slots = slots,
                spacing = if (narrow) 2.dp else 4.dp,
                // Anything but "Saved" needs attention, so it stays on the bar as an icon. "Saved" is the
                // quiet default and gives up its room first, like before.
                isPinned = { it == AppBarSlot.Agent || (it == AppBarSlot.SaveState && model.saveState != StudioSaveState.Saved) },
                hasLabel = {
                    it == AppBarSlot.SaveState ||
                        it == AppBarSlot.Theme ||
                        it == AppBarSlot.Insert ||
                        it == AppBarSlot.Timeline ||
                        it == AppBarSlot.Presenter
                },
                modifier = Modifier.weight(1f).testTag("ciacola-app-bar-right"),
                slotContent = { slot, labelled, visible ->
                    AppBarSlotContent(slot, model, actions, labelled, visible, narrow)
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
        Divider(
            Orientation.Horizontal,
            Modifier.fillMaxWidth().align(Alignment.BottomCenter),
        )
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
) {
    val keymap = StudioKeymap.Default
    // Labelled slots compose both expanded and icon-only forms; tag only the visible one so unmerged queries stay unique.
    fun slotTag(tag: String): String = if (visible) tag else ""
    when (slot) {
        // Save state sits left of Undo/Redo so its width changes never shift the buttons.
        // Short on room, it turns into an icon with the same tooltip instead of moving into `⋯`.
        AppBarSlot.SaveState -> SaveStateIndicator(model.saveState, iconOnly = !labelled, testTag = slotTag("ciacola-app-bar-save-state"))
        AppBarSlot.Undo -> AppBarButton(
            icon = AllIconsKeys.Actions.Undo,
            label = null,
            tooltip = "Undo",
            shortcut = keymap.shortcutText(StudioActions.Undo),
            disabledReason = undoDisabledReason(model, "undo"),
            enabled = model.canUndo,
            testTag = "ciacola-app-bar-undo",
            onRestoreStageFocus = actions.onRestoreStageFocus,
            onClick = actions.onUndo,
        )
        AppBarSlot.Redo -> {
            AppBarButton(
                icon = AllIconsKeys.Actions.Redo,
                label = null,
                tooltip = "Redo",
                shortcut = keymap.shortcutText(StudioActions.Redo),
                disabledReason = undoDisabledReason(model, "redo"),
                enabled = model.canRedo,
                testTag = "ciacola-app-bar-redo",
                onRestoreStageFocus = actions.onRestoreStageFocus,
                onClick = actions.onRedo,
            )
            AppBarDivider()
        }
        AppBarSlot.Theme -> AppBarButton(
            icon = AllIconsKeys.Actions.Colors,
            label = if (labelled) "Theme" else null,
            tooltip = if (model.themeOpen) "Hide deck theme" else "Show deck theme",
            shortcut = keymap.shortcutText(StudioActions.DeckTheme),
            toggled = model.themeOpen,
            showTooltip = !model.themeOpen,
            testTag = slotTag("ciacola-app-bar-theme"),
            onRestoreStageFocus = actions.onRestoreStageFocus,
            onClick = actions.onToggleTheme,
        )
        AppBarSlot.Insert -> {
            var insertExpanded by remember { mutableStateOf(false) }
            val canInsert = canInsertFromAppBar(model, actions)
            LaunchedEffect(visible, canInsert) {
                if (!visible || !canInsert) insertExpanded = false
            }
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
        AppBarSlot.Hector -> HectorAppBarButton(
            model = model,
            actions = actions,
            onRestoreStageFocus = actions.onRestoreStageFocus,
        )
        AppBarSlot.Issues -> IssuesBadgeButton(
            errorCount = model.errorCount,
            warningCount = model.warningCount,
            insightCount = if (model.issuesAudited && model.insightsLevel != InsightsLevel.Off) model.insightCount else null,
            audited = model.issuesAudited,
            copyInsightsError = if (model.insightsLevel == InsightsLevel.All) model.copyInsightsError else null,
            toggled = model.issuesOpen,
            compact = narrow,
            onRestoreStageFocus = actions.onRestoreStageFocus,
            onClick = actions.onToggleIssues,
        )
        AppBarSlot.Timeline -> AppBarButton(
            icon = AllIconsKeys.General.Layout,
            // F9 (StudioActions.Timeline) expands and collapses the tracks; the collapsed bar stays on
            // screen either way.
            label = if (labelled) "Tracks" else null,
            tooltip = if (model.timelineOpen) "Collapse timeline tracks" else "Expand timeline tracks",
            shortcut = keymap.shortcutText(StudioActions.Timeline),
            toggled = model.timelineOpen,
            testTag = slotTag("ciacola-app-bar-timeline"),
            onRestoreStageFocus = actions.onRestoreStageFocus,
            onClick = actions.onToggleTimeline,
        )
        AppBarSlot.Presenter -> AppBarButton(
            icon = AllIconsKeys.Actions.Preview,
            label = if (labelled) "Presenter" else null,
            tooltip = if (model.presenterOpen) "Close Presenter View" else "Open Presenter View",
            shortcut = keymap.shortcutText(StudioActions.PresenterView),
            toggled = model.presenterOpen,
            testTag = slotTag("ciacola-app-bar-presenter"),
            onRestoreStageFocus = actions.onRestoreStageFocus,
            // Opening: leave the button before the Presenter OS window takes over.
            restoreFocusBeforeClick = !model.presenterOpen,
            onClick = actions.onTogglePresenter,
        )
        AppBarSlot.Agent -> model.agent?.let { agent ->
            AgentStatusAppBarButton(agent, model.mode, slotTag("ciacola-app-bar-agent"), actions.agentActions)
        }
        AppBarSlot.Inspector -> {
            val description = if (model.inspectorVisible) "Hide inspector" else "Show inspector"
            ToggleableIconActionButton(
                key = AllIconsKeys.Actions.Properties,
                contentDescription = description,
                value = model.inspectorVisible,
                onValueChange = { actions.onToggleInspector() },
                modifier = Modifier.testTag("ciacola-app-bar-inspector"),
                tooltip = { ShortcutTooltipContent(description, keymap.shortcutText(StudioActions.Inspector)) },
            )
        }
    }
}

private fun canInsertFromAppBar(
    model: StudioAppBarModel,
    actions: StudioAppBarActions,
): Boolean = model.mode == StudioMode.Edit &&
    model.saveState != StudioSaveState.ReadOnly &&
    (actions.onInsertElement != null || actions.onInsertSlide != null)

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
            toggled = expanded,
            showTooltip = !expanded,
            testTag = testTag,
            onRestoreStageFocus = actions.onRestoreStageFocus,
            restoreFocusBeforeClick = true,
            onClick = { onExpandedChange(!expanded) },
        )
        if (expanded && canInsert) {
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
                    enabled = actions.onInsertElement != null,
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
                    enabled = actions.onInsertElement != null,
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
                    enabled = actions.onInsertElement != null,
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
            toggled = expanded,
            showTooltip = !expanded,
            testTag = "ciacola-app-bar-overflow",
            onRestoreStageFocus = actions.onRestoreStageFocus,
            restoreFocusBeforeClick = true,
            onClick = { expanded = !expanded },
        )
        if (expanded) {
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
                    enabled = !model.isExporting && actions.onExportPdf != null,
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
                    enabled = !model.isExporting && actions.onExportVideo != null,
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
            }
        }
    }
}

/** `Edit | Review | Present` segmented control. Selection is a tint plus an accent border. */
@Composable
fun StudioModeSegmentedControl(
    mode: StudioMode,
    onSelectMode: (StudioMode) -> Unit,
    modifier: Modifier = Modifier,
    segmentWidth: Dp = 64.dp,
) {
    val globalColors = JewelTheme.globalColors
    val shape = RoundedCornerShape(6.dp)
    Row(
        modifier = modifier
            .height(26.dp)
            .clip(shape)
            .border(1.dp, globalColors.borders.normal, shape)
            .padding(2.dp)
            .selectableGroup()
            .focusGroup()
            .testTag("ciacola-app-bar-mode"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (entry in StudioMode.entries) {
            ModeSegment(
                mode = entry,
                selected = entry == mode,
                segmentWidth = segmentWidth,
                onClick = { onSelectMode(entry) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ModeSegment(
    mode: StudioMode,
    selected: Boolean,
    segmentWidth: Dp,
    onClick: () -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val focusRingColor = rememberAccessibleFocusRingColor()
    val shape = RoundedCornerShape(4.dp)
    val bg = when {
        selected -> globalColors.outlines.focused.copy(alpha = 0.18f)
        hovered -> globalColors.borders.normal.copy(alpha = 0.35f)
        else -> Color.Transparent
    }
    ShortcutTooltip(mode.tooltip, StudioKeymap.Default.shortcutText(StudioActions.Modes[mode.ordinal])) {
        Box(
            modifier = Modifier
                .width(segmentWidth)
                .fillMaxHeight()
                .clip(shape)
                .background(bg, shape)
                .border(
                    1.dp,
                    if (selected) globalColors.outlines.focused.copy(alpha = 0.45f) else Color.Transparent,
                    shape,
                )
                .accessibleFocusRing(focused, focusRingColor, cornerRadius = 4.dp)
                .clickable(interactionSource = interaction, indication = null, role = Role.Tab, onClick = onClick)
                .semantics {
                    this.selected = selected
                    contentDescription = "${mode.label} mode — ${mode.tooltip}"
                }
                .testTag("ciacola-app-bar-mode-${mode.name.lowercase()}"),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = mode.label,
                style = JewelTheme.typography.regular.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = if (selected) globalColors.text.normal else globalColors.text.info,
                maxLines = 1,
            )
        }
    }
}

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
    toggled: Boolean = false,
    showTooltip: Boolean = true,
    onRestoreStageFocus: () -> Unit = {},
    restoreFocusBeforeClick: Boolean = false,
    onClick: () -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val activation = rememberPointerActivationTracker(onRestoreStageFocus)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val focusRingColor = rememberAccessibleFocusRingColor()
    val shape = RoundedCornerShape(4.dp)
    val bg = when {
        toggled -> globalColors.outlines.focused.copy(alpha = 0.16f)
        hovered && enabled -> globalColors.borders.normal.copy(alpha = 0.35f)
        else -> Color.Transparent
    }
    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .height(26.dp)
                .clip(shape)
                .background(bg, shape)
                .accessibleFocusRing(focused, focusRingColor, cornerRadius = 4.dp)
                .trackPointerActivation(activation)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = { activation.run(onClick, onRestoreStageFocus, restoreFocusBeforeClick) },
                )
                .semantics {
                    contentDescription = tooltip
                    if (toggled) stateDescription = "On"
                }
                .padding(horizontal = if (label == null) 5.dp else 7.dp)
                .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (icon != null) {
                Icon(
                    key = icon,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    colorFilter = if (enabled) null else DisabledIconColorFilter,
                )
            }
            if (label != null) {
                Text(
                    text = label,
                    style = JewelTheme.typography.regular,
                    color = if (enabled) globalColors.text.normal else globalColors.text.disabled,
                    maxLines = 1,
                )
            }
        }
    }
    ShortcutTooltip(tooltip, shortcut, detail = disabledReason.takeUnless { enabled }, enabled = showTooltip) { content() }
}

/** Why Undo or Redo ([verb]) is disabled: a read-only deck has no history, otherwise there is nothing to step. */
internal fun undoDisabledReason(model: StudioAppBarModel, verb: String): String =
    if (model.saveState == StudioSaveState.ReadOnly) "This deck is read-only" else "Nothing to $verb"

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
                Icon(key = saveStateIcon(state), contentDescription = null)
            }
        } else {
            Text(
                text = state.label,
                style = JewelTheme.typography.regular,
                color = tint,
                maxLines = 1,
                textAlign = TextAlign.End,
                modifier = Modifier
                    .widthIn(min = 64.dp)
                    .padding(horizontal = 4.dp)
                    .semantics { contentDescription = description }
                    .then(if (testTag.isEmpty()) Modifier else Modifier.testTag(testTag)),
            )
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
}

/** The compact save-state icon, used when the App Bar has no room for the text label. */
internal fun saveStateIcon(state: StudioSaveState): IconKey = when (state) {
    StudioSaveState.Saved -> AllIconsKeys.General.GreenCheckmark
    StudioSaveState.Saving -> AllIconsKeys.Actions.Refresh
    StudioSaveState.ReadOnly -> AllIconsKeys.General.Information
    StudioSaveState.Conflict -> AllIconsKeys.General.Warning
    StudioSaveState.Failed, StudioSaveState.Invalid -> AllIconsKeys.General.Error
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun IssuesBadgeButton(
    errorCount: Int,
    warningCount: Int,
    insightCount: Int?,
    audited: Boolean,
    copyInsightsError: String? = null,
    toggled: Boolean,
    compact: Boolean = false,
    onRestoreStageFocus: () -> Unit,
    onClick: () -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val activation = rememberPointerActivationTracker(onRestoreStageFocus)
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val focusRingColor = rememberAccessibleFocusRingColor()
    val shape = RoundedCornerShape(4.dp)
    val bg = when {
        toggled -> globalColors.outlines.focused.copy(alpha = 0.16f)
        hovered -> globalColors.borders.normal.copy(alpha = 0.35f)
        else -> Color.Transparent
    }
    val hasCopyError = copyInsightsError != null
    val description = if (audited) {
        if (insightCount != null) {
            if (hasCopyError) {
                "$errorCount errors, $warningCount warnings, $insightCount insights — copy check failed: $copyInsightsError"
            } else {
                "$errorCount errors, $warningCount warnings, $insightCount insights"
            }
        } else {
            "$errorCount errors, $warningCount warnings"
        }
    } else {
        "Not yet checked — open Issues and click Check deck"
    }
    val tooltipText = "Issues: $description"
    ShortcutTooltip(
        description = if (toggled) "Hide issues" else "Show issues",
        shortcut = StudioKeymap.Default.shortcutText(StudioActions.Issues),
        detail = tooltipText,
    ) {
        Row(
            modifier = Modifier
                .height(26.dp)
                .clip(shape)
                .background(bg, shape)
                .accessibleFocusRing(focused, focusRingColor, cornerRadius = 4.dp)
                .trackPointerActivation(activation)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = { activation.run(onClick, onRestoreStageFocus, restoreBefore = false) },
                )
                .semantics {
                    contentDescription = tooltipText
                    stateDescription = if (toggled) "Open" else "Closed"
                }
                .padding(horizontal = if (compact) 5.dp else 7.dp)
                .testTag("ciacola-app-bar-issues"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 4.dp),
        ) {
            if (audited) {
                Icon(key = AllIconsKeys.General.Error, contentDescription = null, modifier = Modifier.size(14.dp))
                Text(
                    text = errorCount.toString(),
                    style = JewelTheme.typography.regular.copy(fontFeatureSettings = "tnum"),
                    color = globalColors.text.normal,
                    modifier = Modifier.testTag("ciacola-app-bar-issues-errors"),
                )
                Text(text = "·", style = JewelTheme.typography.regular, color = globalColors.text.info)
                Icon(key = AllIconsKeys.General.Warning, contentDescription = null, modifier = Modifier.size(14.dp))
                Text(
                    text = warningCount.toString(),
                    style = JewelTheme.typography.regular.copy(fontFeatureSettings = "tnum"),
                    color = globalColors.text.normal,
                    modifier = Modifier.testTag("ciacola-app-bar-issues-warnings"),
                )
                if (insightCount != null) {
                    val isDark = JewelTheme.isDark
                    val insightErrorColor = if (isDark) Color(0xFFF28B82) else Color(0xFFC62828)
                    Text(text = "·", style = JewelTheme.typography.regular, color = globalColors.text.info)
                    Icon(
                        key = AllIconsKeys.General.ShowInfos,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp).testTag("ciacola-app-bar-issues-insights-icon"),
                    )
                    Text(
                        text = if (hasCopyError) "$insightCount!" else insightCount.toString(),
                        style = JewelTheme.typography.regular.copy(fontFeatureSettings = "tnum"),
                        color = if (hasCopyError) insightErrorColor else globalColors.text.normal,
                        modifier = Modifier.testTag("ciacola-app-bar-issues-insights"),
                    )
                }
            } else {
                Icon(key = AllIconsKeys.General.InspectionsEye, contentDescription = null, modifier = Modifier.size(14.dp))
                Text(
                    text = "Check",
                    style = JewelTheme.typography.regular,
                    color = globalColors.text.normal,
                    modifier = Modifier.testTag("ciacola-app-bar-issues-unchecked"),
                )
            }
        }
    }
}

/**
 * Remembers whether the next App Bar button activation came from a pointer (mouse/trackpad) or the
 * keyboard, so pointer clicks hand focus back to the stage while keyboard activation keeps it.
 */
private class PointerActivationTracker {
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
private fun rememberPointerActivationTracker(onRestoreStageFocus: () -> Unit): PointerActivationTracker {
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
private fun Modifier.trackPointerActivation(tracker: PointerActivationTracker): Modifier =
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

/**
 * Greys out a disabled icon the way IntelliJ draws disabled icons: no colour, half opacity. Unlike a
 * flat tint, it keeps the shading inside multi-colour Int UI icons (#219).
 */
internal fun disabledIconColorMatrix(): ColorMatrix = ColorMatrix().apply {
    setToSaturation(0f)
    this[3, 3] = 0.5f
}

private val DisabledIconColorFilter by lazy { ColorFilter.colorMatrix(disabledIconColorMatrix()) }
