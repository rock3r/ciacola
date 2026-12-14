package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.ui.studioDividerColor
import dev.sebastiano.ciacola.ui.studioHoverFill
import dev.sebastiano.ciacola.ui.STUDIO_SPLITTER_KEY_STEP_DP
import dev.sebastiano.ciacola.ui.StudioSplitterKeyCue
import dev.sebastiano.ciacola.ui.isLit
import dev.sebastiano.ciacola.ui.splitterDpText
import dev.sebastiano.ciacola.ui.studioSplitterSemantics
import dev.sebastiano.ciacola.ui.shortcut.resizePanelKeys
import androidx.compose.ui.input.key.Key
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltip
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioFocusRegion
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.studioFocusRegion
import dev.sebastiano.ciacola.ui.shortcut.plainShortcutText
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorUi
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintPanel
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.timeline.DocumentTransportIconButton
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import java.awt.Cursor
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography

private const val THEME_SHEET_WIDTH_DP = 380
internal const val DEFAULT_ISSUES_DOCK_HEIGHT_DP = 260f
internal const val MIN_ISSUES_DOCK_HEIGHT_DP = 140f
internal const val MAX_ISSUES_DOCK_HEIGHT_DP = 560f

/**
 * Deck-level Theme sheet (`F7`): a right-aligned side panel over the workspace with the
 * `Colors / Typography / Motion defaults / Palettes` editor. It never replaces the selection-scoped
 * `Design | Animate` inspector tabs. Close with `×`, `Esc`, or `F7`. It takes the keyboard when it
 * opens, so `Esc` and `Tab` work in it at once (#513).
 */
@Composable
fun StudioThemeSheet(
    workspace: StudioWorkspaceController,
    onPickDeckFileToCopyThemes: (() -> Path?)?,
    onPickCodeSchemeFile: (() -> Path?)? = null,
    modifier: Modifier = Modifier,
) {
    val focus = rememberPanelFocusRequester(workspace, StudioPanel.DeckTheme, always = true)
    StudioSideSheetFrame(
        width = THEME_SHEET_WIDTH_DP.dp,
        modifier = modifier
            .panelFocusContainer(focus)
            .testTag("ciacola-theme-sheet"),
    ) {
        PanelHeader(
            title = "Deck Theme",
            subtitle = "Applies to every slide",
            closeTooltip = "Close deck theme",
            closeShortcut = listOfNotNull(
                plainShortcutText(Key.Escape),
                StudioKeymap.Default.shortcutText(StudioActions.DeckTheme),
            ).joinToString(" / "),
            closeTestTag = "ciacola-theme-sheet-close",
            onClose = { workspace.themeSheetOpen = false },
        )
        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            DocumentThemeInspectorUi(
                controller = workspace.themeController,
                onPickDeckFileToCopyThemes = onPickDeckFileToCopyThemes,
                onPickCodeSchemeFile = onPickCodeSchemeFile,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * The frame of the Deck Theme and Insights side sheets. The sheet is a docked panel, as in IntelliJ:
 * it fills the workspace height with no inset, and one Jewel [Divider] separates it from the stage.
 * It has no drop shadow and no rounded corners, so it never looks like a floating popup (#217).
 */
@Composable
internal fun StudioSideSheetFrame(
    width: Dp,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .width(width)
            .fillMaxHeight()
            .background(JewelTheme.globalColors.panelBackground),
    ) {
        Divider(Orientation.Vertical, Modifier.fillMaxHeight())
        Column(modifier = Modifier.weight(1f).fillMaxHeight(), content = content)
    }
}

/**
 * Compact `Timeline | Issues` tab switcher rendered in the leading slot of the docked bottom split
 * (`DocumentTimelineWindow.bottomDockHeaderLeading`) so Timeline tracks and Issues share one split
 * pane instead of stacking two bottom panels.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StudioBottomDockTabStrip(
    issuesActive: Boolean,
    errorCount: Int,
    warningCount: Int,
    onSelectTimeline: () -> Unit,
    onSelectIssues: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusRingColor = rememberAccessibleFocusRingColor()
    // Counts live in the App Bar badge and the Issues filter pills; the tab is just `Issues`.
    val issuesLabel = "Issues"
    Row(
        modifier = modifier
            .selectableGroup()
            .testTag("ciacola-bottom-dock-tabs"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BottomDockTabChip(
            label = "Timeline",
            tooltip = if (issuesActive) "Show the timeline" else "Showing the timeline",
            shortcut = StudioKeymap.Default.shortcutText(StudioActions.Timeline),
            selected = !issuesActive,
            focusRingColor = focusRingColor,
            testTag = "ciacola-bottom-dock-tab-timeline",
            onClick = onSelectTimeline,
        )
        BottomDockTabChip(
            label = issuesLabel,
            tooltip = if (issuesActive) "Showing issues" else "Show issues",
            shortcut = StudioKeymap.Default.shortcutText(StudioActions.Issues),
            selected = issuesActive,
            focusRingColor = focusRingColor,
            testTag = "ciacola-bottom-dock-tab-issues",
            onClick = onSelectIssues,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BottomDockTabChip(
    label: String,
    tooltip: String,
    shortcut: String?,
    selected: Boolean,
    focusRingColor: Color,
    testTag: String,
    onClick: () -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(4.dp)
    val bg = when {
        selected -> globalColors.outlines.focused.copy(alpha = 0.16f)
        hovered -> studioHoverFill()
        else -> Color.Transparent
    }
    val border = if (selected) globalColors.outlines.focused else globalColors.borders.normal
    ShortcutTooltip(tooltip, shortcut) {
        Box(
            modifier = Modifier
                .height(24.dp)
                .clip(shape)
                .background(bg, shape)
                .border(1.dp, border, shape)
                .accessibleFocusRing(focused, focusRingColor, cornerRadius = 4.dp)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Tab,
                    onClick = onClick,
                )
                .semantics { this.selected = selected }
                .padding(horizontal = 8.dp)
                .testTag(testTag),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = JewelTheme.typography.regular.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    fontFeatureSettings = "tnum",
                ),
                color = if (selected) globalColors.text.normal else globalColors.text.info,
                maxLines = 1,
            )
        }
    }
}

/**
 * The control at the right of the docked bottom header when Issues is active. It is the Timeline
 * tab's own collapse control (same icon, same place): it closes Issues and collapses the dock to
 * the header band, as the Timeline tab's control does for the timeline.
 */
@Composable
fun StudioBottomIssuesDockHeaderTrailing(
    workspace: StudioWorkspaceController,
) {
    // Counts live in the Issues filter only (no duplicate header summary).
    DocumentTransportIconButton(
        icon = AllIconsKeys.General.CollapseComponent,
        contentDescription = "Collapse issues",
        shortcut = StudioKeymap.Default.shortcutText(StudioActions.Issues),
        testTag = "ciacola-issues-dock-close",
        onClick = { workspace.collapseIssuesDock() },
    )
}

/** Closes the docked Issues tab and collapses the bottom dock to the header band. */
internal fun StudioWorkspaceController.collapseIssuesDock() {
    issuesDockOpen = false
    timelineWindow?.timelineExpanded = false
}

internal fun rawSlideIndexForPresented(
    workspace: StudioWorkspaceController,
    animatic: Animatic,
): Int {
    val slides = workspace.store.document.slides
    val sceneIdx = animatic.presentedLocation().first
    val activeSlideId = slides.filterNot { it.skipped }.getOrNull(sceneIdx)?.id ?: return sceneIdx
    return slides.indexOfFirst { it.id == activeSlideId }.takeIf { it >= 0 } ?: sceneIdx
}

internal fun nonSkippedSceneIndexForIssue(
    workspace: StudioWorkspaceController,
    issue: DocumentLintIssue,
): Int? {
    val nonSkipped = workspace.store.document.slides.filterNot { it.skipped }
    val idx = nonSkipped.indexOfFirst { it.id == issue.slideId }
    return idx.takeIf { it >= 0 }
}

/** Issues panel body hosted inside `DocumentTimelineWindow.alternateBottomContent`. */
@Composable
fun StudioBottomIssuesDockBody(
    workspace: StudioWorkspaceController,
    animatic: Animatic,
    scope: CoroutineScope,
    modifier: Modifier = Modifier,
    onSendToReview: ((DocumentLintIssue, editBeforeSending: Boolean) -> Unit)? = null,
    onRestoreStageFocus: (() -> Unit)? = workspace.onRestoreStageFocus,
) {
    val focus = rememberPanelFocusRequester(workspace, StudioPanel.Issues)
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(JewelTheme.globalColors.panelBackground)
            // The timeline window tracks this dock's focus around its header too (onAlternateBottomFocusChanged).
            .issuesDockFocus(workspace, focus, trackFocus = false)
            .testTag("ciacola-issues-dock"),
    ) {
        DocumentDeckLintPanel(
            controller = workspace.lintController,
            currentSlideIndex = rawSlideIndexForPresented(workspace, animatic),
            onJumpToIssue = { issue: DocumentLintIssue ->
                workspace.openNodeInElementInspector(
                    nodeId = issue.nodeId,
                    animatic = animatic,
                    scope = scope,
                    sceneIndex = nonSkippedSceneIndexForIssue(workspace, issue),
                    beatIndex = issue.beatIndex,
                )
            },
            compactHorizontal = true,
            auditScope = scope,
            onExternalCheckDeck = workspace.insightsController?.let { ic -> { ic.checkDeck(scope) } },
            onExternalCheckSlide = workspace.insightsController?.let { ic -> { slideIdx -> ic.checkSlide(scope, slideIdx) } },
            onExternalCancelChecks = workspace.insightsController?.let { ic -> { ic.cancelActiveChecks() } },
            isCheckingCopyInsights = workspace.insightsController?.isRunningCopyInsights == true,
            copyInsightsError = workspace.insightsController?.copyInsightsError,
            onOpenInsightsSettings = workspace.insightsController?.let { { workspace.openInsightsSettings() } },
            onSendToReview = onSendToReview,
            onRestoreStageFocus = onRestoreStageFocus,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * Standalone bottom Issues panel (`F8` / App Bar Issues badge) used when the timeline is not docked
 * in the Story window (e.g. Review mode or detached F6 timeline).
 */
@Composable
fun StudioIssuesDock(
    workspace: StudioWorkspaceController,
    animatic: Animatic,
    scope: CoroutineScope,
    modifier: Modifier = Modifier,
    onSendToReview: ((DocumentLintIssue, editBeforeSending: Boolean) -> Unit)? = null,
    onRestoreStageFocus: (() -> Unit)? = workspace.onRestoreStageFocus,
) {
    var heightDp by rememberSaveable { mutableFloatStateOf(DEFAULT_ISSUES_DOCK_HEIGHT_DP) }
    val globalColors = JewelTheme.globalColors
    val focus = rememberPanelFocusRequester(workspace, StudioPanel.Issues)
    val splitterCue = remember { StudioSplitterKeyCue() }
    fun setHeight(valueDp: Float) {
        heightDp = valueDp.coerceIn(MIN_ISSUES_DOCK_HEIGHT_DP, MAX_ISSUES_DOCK_HEIGHT_DP)
    }
    fun keyResize(valueDp: Float) {
        splitterCue.pulse()
        setHeight(valueDp)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(heightDp.dp)
            .background(globalColors.panelBackground)
            .issuesDockFocus(workspace, focus)
            // The divider never takes focus, as in IntelliJ: the Resize Panel keys move it (#200).
            .resizePanelKeys(
                enabled = !workspace.isAudiencePresenting,
                onUp = { keyResize(heightDp + STUDIO_SPLITTER_KEY_STEP_DP) },
                onDown = { keyResize(heightDp - STUDIO_SPLITTER_KEY_STEP_DP) },
                onMinimum = { keyResize(MIN_ISSUES_DOCK_HEIGHT_DP) },
                onMaximum = { keyResize(MAX_ISSUES_DOCK_HEIGHT_DP) },
            )
            .testTag("ciacola-issues-dock"),
    ) {
        IssuesDockSplitter(
            heightDp = { heightDp },
            cue = splitterCue,
            onDrag = { deltaDp -> setHeight(heightDp - deltaDp) },
            onSetHeight = ::setHeight,
        )
        PanelHeader(
            title = "Issues",
            closeTooltip = "Close issues",
            closeShortcut = StudioKeymap.Default.shortcutText(StudioActions.Issues),
            closeTestTag = "ciacola-issues-dock-close",
            onClose = {
                workspace.issuesDockOpen = false
                workspace.restoreStageFocusSettled()
            },
        )
        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            DocumentDeckLintPanel(
                controller = workspace.lintController,
                currentSlideIndex = rawSlideIndexForPresented(workspace, animatic),
                onJumpToIssue = { issue: DocumentLintIssue ->
                    workspace.openNodeInElementInspector(
                        nodeId = issue.nodeId,
                        animatic = animatic,
                        scope = scope,
                        sceneIndex = nonSkippedSceneIndexForIssue(workspace, issue),
                        beatIndex = issue.beatIndex,
                    )
                },
                auditScope = scope,
                onExternalCheckDeck = workspace.insightsController?.let { ic -> { ic.checkDeck(scope) } },
                onExternalCheckSlide = workspace.insightsController?.let { ic -> { slideIdx -> ic.checkSlide(scope, slideIdx) } },
                onExternalCancelChecks = workspace.insightsController?.let { ic -> { ic.cancelActiveChecks() } },
                isCheckingCopyInsights = workspace.insightsController?.isRunningCopyInsights == true,
                copyInsightsError = workspace.insightsController?.copyInsightsError,
                onOpenInsightsSettings = workspace.insightsController?.let { { workspace.openInsightsSettings() } },
                onSendToReview = onSendToReview,
                onRestoreStageFocus = onRestoreStageFocus,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun IssuesDockSplitter(
    heightDp: () -> Float,
    cue: StudioSplitterKeyCue,
    onDrag: (Float) -> Unit,
    onSetHeight: (Float) -> Unit,
) {
    val density = LocalDensity.current
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val lit = cue.isLit()
    val globalColors = JewelTheme.globalColors
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(5.dp)
            .background(if (hovered || lit) globalColors.outlines.focused else studioDividerColor())
            .hoverable(hover)
            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.N_RESIZE_CURSOR)))
            .pointerInput(density) {
                detectVerticalDragGestures { change, dragAmount ->
                    change.consume()
                    onDrag(with(density) { dragAmount.toDp().value })
                }
            }
            .studioSplitterSemantics(
                name = "Issues height",
                value = heightDp,
                range = MIN_ISSUES_DOCK_HEIGHT_DP..MAX_ISSUES_DOCK_HEIGHT_DP,
                valueText = ::splitterDpText,
                onSetValue = onSetHeight,
            )
            .testTag("ciacola-issues-dock-splitter"),
    )
}

@Composable
internal fun PanelHeader(
    title: String,
    closeTooltip: String,
    closeShortcut: String? = null,
    subtitle: String? = null,
    closeTestTag: String,
    onClose: () -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    Row(
        modifier = Modifier.fillMaxWidth().height(34.dp).padding(start = 12.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = JewelTheme.typography.regular.copy(fontWeight = FontWeight.SemiBold),
            color = globalColors.text.normal,
            maxLines = 1,
            modifier = if (subtitle == null) Modifier.weight(1f) else Modifier,
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = JewelTheme.typography.regular.copy(fontFeatureSettings = "tnum"),
                color = globalColors.text.info,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
        }
        AppBarButton(
            icon = AllIconsKeys.Actions.Close,
            label = null,
            tooltip = closeTooltip,
            shortcut = closeShortcut,
            testTag = closeTestTag,
            onClick = onClose,
        )
    }
}

/**
 * The Issues dock's focus: [StudioWorkspaceController.issuesDockHasFocus] follows it, so `Esc` closes
 * the dock while it has focus ([closeNewestTemporarySurface]), and [focus] focuses it when a
 * keyboard toggle opens it.
 */
private fun Modifier.issuesDockFocus(
    workspace: StudioWorkspaceController,
    focus: PanelFocus,
    trackFocus: Boolean = true,
): Modifier =
    (if (trackFocus) onFocusChanged { workspace.issuesDockHasFocus = it.hasFocus } else this)
        .studioFocusRegion(StudioFocusRegion.SidePanel)
        .panelFocusContainer(focus)
