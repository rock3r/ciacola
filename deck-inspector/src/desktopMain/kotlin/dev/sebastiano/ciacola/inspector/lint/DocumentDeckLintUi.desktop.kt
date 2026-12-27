package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.ui.DisclosureGroupHeader
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.rememberInspectorRowSegmentedStyle
import dev.sebastiano.ciacola.ui.InspectorChoiceControl
import dev.sebastiano.ciacola.ui.StudioVerticalScrollbar
import dev.sebastiano.ciacola.ui.StudioScrollGutter
import dev.sebastiano.ciacola.ui.studioTrackFill
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuScope
import androidx.compose.ui.window.PopupProperties
import dev.bnorm.storyboard.easel.EaselWindow
import dev.sebastiano.ciacola.inspector.design.humanizeTokenKey
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreUpdateResult
import dev.sebastiano.ciacola.ui.CiacolaContextMenuArea
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.InspectorTooltip
import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.ciacola.ui.inspectorAccent
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.ToggleableIconActionButton
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.theme.outlinedButtonStyle
import org.jetbrains.jewel.ui.component.styling.ButtonStyle
import org.jetbrains.jewel.ui.component.styling.ButtonMetrics
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.PaddingValues

/** Human-readable severity filter label (never raw enum names like `ErrorsOnly`). */
fun humanLintFilterLabel(
    filter: LintSeverityFilter,
    totalCount: Int,
    errorCount: Int,
    warningCount: Int,
    insightCount: Int = 0,
): String = when (filter) {
    LintSeverityFilter.All -> "All ($totalCount)"
    LintSeverityFilter.ErrorsOnly -> "Errors Only ($errorCount)"
    LintSeverityFilter.WarningsOnly -> "Warnings Only ($warningCount)"
    LintSeverityFilter.InsightsOnly -> "Insights Only ($insightCount)"
}

/** Human-readable diagnostic source badge label. */
fun humanLintSourceLabel(source: DocumentLintSource): String = when (source) {
    DocumentLintSource.StaticValidation -> "Static"
    DocumentLintSource.StaticContrast -> "Contrast"
    DocumentLintSource.PixelContrast480x270 -> "Pixel Contrast"
    DocumentLintSource.Layout -> "Layout"
    DocumentLintSource.CrossSlide -> "Cross-Slide"
    DocumentLintSource.Provenance -> "External Edit"
    DocumentLintSource.TodoVideo -> "Video TODO"
    DocumentLintSource.StructuralInsight -> "Insight"
    DocumentLintSource.CopyInsight -> "Copy Insight"
    DocumentLintSource.PlaybackPerformance -> "Playback"
    DocumentLintSource.VisualInsight -> "Visual Insight"
}

/** Compact filter label for the Issues segmented control (`All 5`, `Errors 2`, `Warnings 3`, `Insights 4`). */
fun compactLintFilterLabel(
    filter: LintSeverityFilter,
    totalCount: Int,
    errorCount: Int,
    warningCount: Int,
    insightCount: Int = 0,
): String = when (filter) {
    LintSeverityFilter.All -> "All $totalCount"
    LintSeverityFilter.ErrorsOnly -> "Errors $errorCount"
    LintSeverityFilter.WarningsOnly -> "Warnings $warningCount"
    LintSeverityFilter.InsightsOnly -> "Insights $insightCount"
}

/**
 * Grouped **Issues** panel bound to [DocumentDeckLintController].
 *
 * Neutral rows with a 3dp severity stripe + icon, grouped by slide under collapsible
 * `Slide N · "Title" · K issues` headers, one plain sentence per issue, a plain theme label, hover/focus/selection-revealed
 * `Show`, `Fix` and `⋯` / right-click actions (`Send to Review`, `Hide`). `Hide` moves an Insight out of the list;
 * the toolbar's `Show Hidden` toggle brings hidden Insights back as dimmed rows with an `Unhide` action.
 *
 * `Check deck` and `Check slide` run in the [controller]'s own scope, so a check keeps running when this
 * panel leaves composition.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun DocumentDeckLintPanel(
    controller: DocumentDeckLintController,
    modifier: Modifier = Modifier,
    currentSlideIndex: Int = 0,
    themeNamesProvider: () -> List<String> = { controller.store.document.themes.keys.toList() },
    onJumpToIssue: ((DocumentLintIssue) -> Unit)? = null,
    autoAuditCurrentSlide: Boolean = true,
    compactHorizontal: Boolean = true,
    onExternalCheckDeck: (() -> Unit)? = null,
    onExternalCheckSlide: ((Int) -> Unit)? = null,
    onExternalCancelChecks: (() -> Unit)? = null,
    isCheckingCopyInsights: Boolean = false,
    copyInsightsError: String? = null,
    onOpenInsightsSettings: (() -> Unit)? = null,
    onSendToReview: ((DocumentLintIssue, editBeforeSending: Boolean) -> Unit)? = null,
    onRestoreStageFocus: (() -> Unit)? = null,
) {
    // The body lives in a function without default values, so it skips when the host recomposes with
    // equal arguments: a host that reads the document must not recompose the Issues root (#229).
    IssuesPanelRoot(
        controller = controller,
        currentSlideIndex = currentSlideIndex,
        themeNamesProvider = themeNamesProvider,
        onJumpToIssue = onJumpToIssue,
        autoAuditCurrentSlide = autoAuditCurrentSlide,
        modifier = modifier,
        compactHorizontal = compactHorizontal,
        onExternalCheckDeck = onExternalCheckDeck,
        onExternalCheckSlide = onExternalCheckSlide,
        onExternalCancelChecks = onExternalCancelChecks,
        isCheckingCopyInsights = isCheckingCopyInsights,
        copyInsightsError = copyInsightsError,
        onOpenInsightsSettings = onOpenInsightsSettings,
        onSendToReview = onSendToReview,
        onRestoreStageFocus = onRestoreStageFocus,
    )
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
private fun IssuesPanelRoot(
    controller: DocumentDeckLintController,
    currentSlideIndex: Int,
    themeNamesProvider: () -> List<String>,
    onJumpToIssue: ((DocumentLintIssue) -> Unit)?,
    autoAuditCurrentSlide: Boolean,
    modifier: Modifier,
    compactHorizontal: Boolean,
    onExternalCheckDeck: (() -> Unit)?,
    onExternalCheckSlide: ((Int) -> Unit)?,
    onExternalCancelChecks: (() -> Unit)?,
    isCheckingCopyInsights: Boolean,
    copyInsightsError: String?,
    onOpenInsightsSettings: (() -> Unit)?,
    onSendToReview: ((DocumentLintIssue, editBeforeSending: Boolean) -> Unit)?,
    onRestoreStageFocus: (() -> Unit)?,
) {
    StudioCompositionProbe.composed(StudioCompositionProbe.IssuesPanelRoot)
    val colors = JewelTheme.globalColors
    val listState = rememberLazyListState()
    val collapsed = remember { mutableStateMapOf<String, Boolean>() }
    var showHidden by remember(controller) { mutableStateOf(false) }
    var hideError by remember(controller) { mutableStateOf<String?>(null) }
    var altModifierHeld by remember { mutableStateOf(false) }
    val currentThemeNamesProvider by rememberUpdatedState(themeNamesProvider)
    // The root reads only what it shows: an edit that leaves the listed issues, their sentences and the
    // hidden count equal does not recompose it (#229). Every input below is snapshot state.
    val model by remember(controller) {
        derivedStateOf(structuralEqualityPolicy()) { controller.issuesPanelModel(showHidden) }
    }

    // Each edit, pause change or specimens change checks the current slide again, off the UI thread and
    // only once the edits settle. The controller follows those values itself, so the root does not read
    // them (#229).
    LaunchedEffect(controller, autoAuditCurrentSlide, currentSlideIndex) {
        controller.followSlide(currentSlideIndex, enabled = autoAuditCurrentSlide) { currentThemeNamesProvider() }
    }

    fun checkDeck() {
        when {
            controller.isAuditing || controller.hasPausedAudit || isCheckingCopyInsights -> {
                if (onExternalCancelChecks != null) {
                    onExternalCancelChecks()
                } else {
                    controller.cancelAudit()
                }
            }
            onExternalCheckDeck != null && !controller.isPaused -> onExternalCheckDeck()
            !controller.isPaused -> controller.checkDeck(themeNames = themeNamesProvider())
        }
    }

    // Loads the deck's hide rules when the panel opens and whenever they change.
    LaunchedEffect(controller) {
        snapshotFlow { controller.ignoreRevision }.collect { controller.reloadHideRules() }
    }

    fun hide(issue: DocumentLintIssue) {
        hideError = when (val res = controller.hideInsight(issue)) {
            is InsightsIgnoreUpdateResult.Updated -> null
            is InsightsIgnoreUpdateResult.ReadOnly -> "This deck is read-only, so this insight cannot be hidden."
            is InsightsIgnoreUpdateResult.LoadFailed -> res.reason
            is InsightsIgnoreUpdateResult.Rejected -> res.reason
            is InsightsIgnoreUpdateResult.SaveFailed -> res.message
        }
        if (hideError == null && !showHidden) {
            // The row leaves the list, so focus returns to the stage instead of vanishing with it.
            if (controller.selectedIssueId == issue.id) controller.selectedIssueId = null
            onRestoreStageFocus?.invoke()
        }
    }

    fun unhide(issue: DocumentLintIssue) {
        hideError = if (controller.unhideInsight(issue)) null else "Could not unhide this insight."
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.panelBackground)
            // Left by hand: it only watches whether Alt is held (Alt-click sends an insight to edit), consumes
            // nothing, and the keymap never sees a lone modifier key.
            .onPreviewKeyEvent { ev ->
                altModifierHeld = ev.isAltPressed
                false
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        altModifierHeld = event.keyboardModifiers.isAltPressed
                    }
                }
            }
            .testTag("ciacola-doc-lint-panel"),
    ) {
        LintToolbar(
            controller = controller,
            compactHorizontal = compactHorizontal,
            isCheckingCopyInsights = isCheckingCopyInsights,
            hiddenCount = model.hiddenCount,
            showingHidden = showHidden,
            onToggleHidden = { showHidden = !showHidden },
            onCheckDeck = ::checkDeck,
            onCheckSlide = {
                if (!controller.isPaused) {
                    if (onExternalCheckSlide != null) {
                        onExternalCheckSlide(currentSlideIndex)
                    } else {
                        controller.checkSlide(slideIndex = currentSlideIndex, themeNames = themeNamesProvider())
                    }
                }
            },
        )
        LintStatusRows(
            controller = controller,
            isCheckingCopyInsights = isCheckingCopyInsights,
            hideError = hideError ?: controller.hideRulesNotice,
            copyInsightsError = copyInsightsError,
            onOpenInsightsSettings = onOpenInsightsSettings,
        )
        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())

        val groups = model.groups
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (groups.isEmpty()) {
                LintEmptyState(
                    controller = controller,
                    hasCopyInsightsError = copyInsightsError != null,
                    hiddenCount = model.hiddenCount,
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(end = StudioScrollGutter.ContentEnd).testTag("ciacola-doc-lint-list"),
                ) {
                    for (groupModel in groups) {
                        val group = groupModel.group
                        val isCollapsed = collapsed[group.slideId] == true
                        item(key = "group-${group.slideId}", contentType = "lint-group-header") {
                            LintGroupHeader(group, isCollapsed) { collapsed[group.slideId] = !isCollapsed }
                        }
                        if (!isCollapsed) {
                            // Rows arrive with their sentence, fix and hidden state worked out: nothing is
                            // filtered or looked up per row here (#235).
                            items(groupModel.rows, key = { it.issue.id }, contentType = { "lint-issue" }) { row ->
                                val issue = row.issue
                                LintIssueRow(
                                    issue = issue,
                                    sentence = row.sentence,
                                    selected = controller.selectedIssueId == issue.id,
                                    compactHorizontal = compactHorizontal,
                                    altModifierHeldProvider = { altModifierHeld },
                                    onShow = {
                                        controller.selectedIssueId = issue.id
                                        onJumpToIssue?.invoke(issue)
                                    },
                                    fixDescription = row.fixDescription,
                                    fixes = row.fixes,
                                    onFix = { fixId -> controller.fixIssue(issue, fixId) },
                                    onSendToReview = onSendToReview?.let { handler ->
                                        { editBeforeSending ->
                                            controller.selectedIssueId = issue.id
                                            handler(issue, editBeforeSending)
                                        }
                                    },
                                    hidden = row.hidden,
                                    onHide = { hide(issue) },
                                    onUnhide = { unhide(issue) },
                                )
                            }
                        }
                    }
                }
                StudioVerticalScrollbar(listState)
            }
        }
    }
}

/** What the Issues root shows: the grouped rows and how many Insights are hidden. */
@Immutable
private data class IssuesPanelModel(val groups: List<LintGroupModel>, val hiddenCount: Int)

private fun DocumentDeckLintController.issuesPanelModel(showHidden: Boolean): IssuesPanelModel {
    val hidden = hiddenIssues
    // The toolbar shows no filter when every finding is hidden, so an old choice must not hide them again.
    val filter = if (issues.isEmpty()) LintSeverityFilter.All else severityFilter
    val shownHidden = if (showHidden) hidden.filter { filter.accepts(it.severity) } else emptyList()
    val filtered = filteredIssues
    val listed = if (shownHidden.isEmpty()) filtered else (filtered + shownHidden).sortedWith(LintIssueOrder)
    return IssuesPanelModel(
        groups = lintGroupModels(listed, store.document, fixBasis, canEdit = !store.isReadOnly) { showHidden && isHidden(it) },
        hiddenCount = hidden.size,
    )
}

/** Paused, error and progress rows under the toolbar; audit progress recomposes only these. */
@Composable
private fun LintStatusRows(
    controller: DocumentDeckLintController,
    isCheckingCopyInsights: Boolean,
    hideError: String?,
    copyInsightsError: String?,
    onOpenInsightsSettings: (() -> Unit)?,
) {
    val colors = JewelTheme.globalColors
    if (controller.isAuditing || isCheckingCopyInsights) {
        val fraction = if (controller.isAuditing) controller.progress.coerceIn(0.02f, 1f) else 0.9f
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(studioTrackFill())
                .testTag("ciacola-doc-lint-progress-bar"),
        ) {
            Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(inspectorAccent()))
        }
    }
    if (controller.isPaused) {
        val pausedMessage = if (controller.hasPausedAudit) {
            "Deck check paused while presenting — resumes automatically on exit."
        } else {
            "Deck checks paused while presenting."
        }
        Text(
            pausedMessage,
            style = inspectorBodyStyle(),
            color = colors.text.info,
            modifier = Modifier
                .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 4.dp)
                .testTag("ciacola-doc-lint-paused-banner"),
        )
    }
    hideError?.let { err ->
        Text(
            err,
            style = inspectorBodyStyle(),
            color = colors.outlines.error,
            modifier = Modifier
                .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 4.dp)
                .testTag("ciacola-doc-lint-hide-error"),
        )
    }
    controller.lastError?.let { err ->
        Text(
            "The check stopped: $err",
            style = inspectorBodyStyle(),
            color = colors.outlines.error,
            modifier = Modifier.padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 4.dp),
        )
    }
    if (!controller.isPaused && copyInsightsError != null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 4.dp)
                .testTag("ciacola-doc-lint-copy-error"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Copy check failed: $copyInsightsError",
                style = inspectorBodyStyle(),
                color = colors.outlines.error,
                modifier = Modifier.weight(1f),
            )
            onOpenInsightsSettings?.let { openSettings ->
                LintRowButton(
                    label = "Configure…",
                    testTag = "ciacola-doc-lint-copy-error-configure",
                    onClick = openSettings,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LintToolbar(
    controller: DocumentDeckLintController,
    compactHorizontal: Boolean,
    isCheckingCopyInsights: Boolean = false,
    hiddenCount: Int = 0,
    showingHidden: Boolean = false,
    onToggleHidden: () -> Unit = {},
    onCheckDeck: () -> Unit,
    onCheckSlide: () -> Unit,
) {
    // With no issues at all the filter would only read `All 0, Errors 0, Warnings 0, Insights 0`,
    // so it appears with the first issue.
    val filters: @Composable () -> Unit = filters@{
        if (controller.issues.isEmpty()) return@filters
        InspectorChoiceControl(
            options = LintSeverityFilter.entries,
            selected = controller.severityFilter,
            label = {
                compactLintFilterLabel(
                    filter = it,
                    totalCount = controller.issues.size,
                    errorCount = controller.errorCount,
                    warningCount = controller.warningCount,
                    insightCount = controller.insightCount,
                )
            },
            onSelect = { chosen -> controller.severityFilter = chosen },
            fillWidth = false,
            controlTag = "ciacola-doc-lint-filter",
            tag = { "ciacola-doc-lint-filter-${it.name.lowercase()}" },
            textStyle = inspectorBodyStyle(),
            segmentedButtonStyle = rememberInspectorRowSegmentedStyle(),
            tagSegmentsForWindowTests = true,
        )
    }
    val buttons: @Composable () -> Unit = {
        val deckLabel = when {
            controller.isAuditing -> {
                val total = controller.totalSlidesToAudit.coerceAtLeast(1)
                "Cancel (${controller.auditedSlides}/$total)"
            }
            isCheckingCopyInsights -> "Cancel copy check"
            controller.isPaused && controller.hasPausedAudit -> "Cancel paused"
            else -> "Check deck"
        }
        // Fixed order, always mounted: `Check deck` (primary) then `Check slide` (secondary), so
        // neither button moves under the pointer after the first check.
        DefaultButton(
            onClick = onCheckDeck,
            modifier = Modifier.testTag("ciacola-doc-lint-audit-all"),
            enabled = !controller.isPaused || controller.isAuditing || controller.hasPausedAudit || isCheckingCopyInsights,
            textStyle = inspectorBodyStyle(),
        ) {
            Text(deckLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        OutlinedButton(
            onClick = onCheckSlide,
            enabled = !controller.isAuditing && !controller.isPaused,
            modifier = Modifier.testTag("ciacola-doc-lint-audit-slide"),
        ) { Text("Check slide", style = inspectorBodyStyle()) }
    }
    // A view toggle like `Show Ignored` in the IntelliJ Problems view: hidden Insights come back dimmed.
    val hiddenToggle: (@Composable () -> Unit)? = if (hiddenCount > 0 || showingHidden) {
        {
            val label = "Show Hidden ($hiddenCount)"
            ToggleableIconActionButton(
                key = AllIconsKeys.Actions.ToggleVisibility,
                contentDescription = label,
                value = showingHidden,
                onValueChange = { onToggleHidden() },
                modifier = Modifier.testTag("ciacola-doc-lint-show-hidden").clipDisabledFilter(),
                tooltip = { Text(label) },
            )
        }
    } else {
        null
    }
    // Counts live in the filter pills only; the toolbar carries no second summary.
    if (compactHorizontal) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            buttons()
            filters()
            Box(Modifier.weight(1f))
            hiddenToggle?.invoke()
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                buttons()
                Box(Modifier.weight(1f))
                hiddenToggle?.invoke()
            }
            filters()
        }
    }
}

@Composable
private fun LintEmptyState(
    controller: DocumentDeckLintController,
    hasCopyInsightsError: Boolean = false,
    hiddenCount: Int = 0,
) {
    val colors = JewelTheme.globalColors
    val (title, detail) = when {
        controller.isAuditing -> "Checking slide ${controller.auditedSlides} of ${controller.totalSlidesToAudit.coerceAtLeast(1)}…" to null
        controller.isPaused && controller.hasPausedAudit ->
            "Deck check paused" to "Will resume automatically when you leave Present mode."
        controller.isPaused ->
            "Checks paused while presenting" to "Leave Present mode to run slide or deck checks."
        controller.issues.isNotEmpty() -> when (controller.severityFilter) {
            LintSeverityFilter.ErrorsOnly -> {
                val other = when {
                    controller.warningCount > 0 && controller.insightCount > 0 -> "Only warnings and insights remain."
                    controller.warningCount > 0 -> "Only warnings remain."
                    controller.insightCount > 0 -> "Only insights remain."
                    else -> null
                }
                "No errors" to other
            }
            LintSeverityFilter.WarningsOnly -> {
                val other = when {
                    controller.errorCount > 0 && controller.insightCount > 0 -> "Only errors and insights remain."
                    controller.errorCount > 0 -> "Only errors remain."
                    controller.insightCount > 0 -> "Only insights remain."
                    else -> null
                }
                "No warnings" to other
            }
            LintSeverityFilter.InsightsOnly -> {
                val other = when {
                    controller.errorCount > 0 && controller.warningCount > 0 -> "Only errors and warnings remain."
                    controller.errorCount > 0 -> "Only errors remain."
                    controller.warningCount > 0 -> "Only warnings remain."
                    hiddenCount > 0 -> "$hiddenCount ${if (hiddenCount == 1) "insight is" else "insights are"} hidden."
                    else -> null
                }
                "No insights" to other
            }
            LintSeverityFilter.All -> "No issues" to null
        }
        controller.auditScope == LintAuditScope.None -> "Not checked yet" to "Use Check deck to look for contrast, overflow, and layout problems."
        hasCopyInsightsError -> when (controller.auditScope) {
            LintAuditScope.Slide ->
                "Copy check did not complete" to "Slide layout and structure checks ran, but copy checks failed above."
            LintAuditScope.Deck ->
                "Copy check did not complete" to "Deck layout and structure checks ran, but copy checks failed above."
            LintAuditScope.None -> "Copy check did not complete" to null
        }
        // The slide was checked cleanly; only the deck is still unchecked (`Not checked yet` is
        // reserved for when nothing has run).
        controller.auditScope == LintAuditScope.Slide -> "No issues on this slide" to "Check the whole deck to find problems on other slides."
        else -> {
            val hiddenNote = if (hiddenCount > 0) {
                "$hiddenCount hidden ${if (hiddenCount == 1) "insight is" else "insights are"} not listed."
            } else {
                "Every slide passed contrast, overflow, and layout checks."
            }
            "No issues found" to hiddenNote
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(InspectorTokens.SectionHorizontalPadding, 16.dp).testTag("ciacola-doc-lint-empty"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, style = inspectorBodyStyle().copy(fontSize = InspectorTokens.Title), fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("ciacola-doc-lint-empty-title"))
        detail?.let { Text(it, style = inspectorBodyStyle(), color = colors.text.info) }
    }
}

/** A slide's group of issues: a stock Jewel group header with a disclosure chevron (#152). */
@Composable
private fun LintGroupHeader(group: LintSlideGroup, collapsed: Boolean, onToggle: () -> Unit) {
    DisclosureGroupHeader(
        title = group.headerText,
        expanded = !collapsed,
        onToggle = onToggle,
        modifier = Modifier
            .fillMaxWidth()
            .height(28.dp)
            .testTag("ciacola-doc-lint-group-${group.slideId}"),
        textStyle = inspectorBodyStyle().copy(fontWeight = FontWeight.SemiBold),
        contentPadding = PaddingValues(horizontal = 4.dp),
        chevronTestTag = "ciacola-doc-lint-group-chevron-${group.slideId}",
    )
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
private fun LintIssueRow(
    issue: DocumentLintIssue,
    sentence: String,
    selected: Boolean,
    compactHorizontal: Boolean,
    altModifierHeldProvider: () -> Boolean,
    onShow: () -> Unit,
    fixDescription: String?,
    fixes: List<LintFixOption>,
    onFix: (fixId: String) -> Unit,
    onSendToReview: ((editBeforeSending: Boolean) -> Unit)?,
    hidden: Boolean = false,
    onHide: () -> Unit,
    onUnhide: () -> Unit,
) {
    val colors = JewelTheme.globalColors
    val isError = issue.severity == LintSeverity.Error
    val isInsight = issue.severity == LintSeverity.Insight
    val severityColor = when (issue.severity) {
        LintSeverity.Error -> colors.outlines.error
        LintSeverity.Warning -> colors.outlines.warning
        LintSeverity.Insight -> colors.text.info
    }
    val accent = inspectorAccent()
    // Hidden rows read as dimmed: theme disabled text, and a faded stripe and icon.
    val dimAlpha = if (hidden) HiddenRowAlpha else 1f
    val sentenceColor = if (hidden) colors.text.disabled else Color.Unspecified
    val rowInteraction = remember { MutableInteractionSource() }
    val rowHovered by rowInteraction.collectIsHoveredAsState()
    val rowFocused by rowInteraction.collectIsFocusedAsState()
    var actionChildFocused by remember { mutableStateOf(false) }
    var menuExpanded by remember(issue.id) { mutableStateOf(false) }
    var menuAltHeld by remember(issue.id) { mutableStateOf(false) }
    var fixMenuExpanded by remember(issue.id) { mutableStateOf(false) }
    val moreInteraction = remember { MutableInteractionSource() }
    val moreFocused by moreInteraction.collectIsFocusedAsState()
    // Row actions (`Show`, `Fix`, `⋯`) appear only for the hovered, selected or focused row.
    val revealOptionalActions = rowHovered || selected || rowFocused || actionChildFocused || moreFocused || menuExpanded || fixMenuExpanded

    val contextItems: () -> List<ContextMenuItem> = {
        buildList {
            if (onSendToReview != null) {
                add(
                    ContextMenuItem("Send to Review") {
                        onSendToReview(altModifierHeldProvider())
                    },
                )
            }
            if (hidden) {
                add(ContextMenuItem("Unhide") { onUnhide() })
            } else if (isInsight) {
                add(ContextMenuItem("Hide") { onHide() })
            }
            // One fix reads `Fix`; several are listed by name.
            if (fixes.size == 1) {
                add(ContextMenuItem("Fix") { onFix(fixes.single().id) })
            } else {
                fixes.forEach { fix -> add(ContextMenuItem(fix.label) { onFix(fix.id) }) }
            }
            add(ContextMenuItem("Show on slide") { onShow() })
        }
    }

    val actions: @Composable () -> Unit = {
        if (!isInsight) {
            issue.themeName?.let { theme ->
                val themeLabel = humanizeTokenKey(theme)
                InspectorTooltip("Found in the $themeLabel theme") {
                    Text(
                        "$themeLabel theme",
                        style = inspectorCaptionStyle(),
                        color = colors.text.info,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("ciacola-doc-lint-theme-${issue.id}"),
                    )
                }
            }
            if (revealOptionalActions) {
                LintRowButton(
                    label = "Show",
                    testTag = "ciacola-doc-lint-show-${issue.id}",
                    onFocusedChanged = { actionChildFocused = it },
                    onClick = onShow,
                )
            }
        }
        if (fixDescription != null && fixes.isNotEmpty() && revealOptionalActions) {
            Box {
                InspectorTooltip(fixDescription) {
                    LintRowButton(
                        label = "Fix",
                        testTag = "ciacola-doc-lint-fix-${issue.id}",
                        onFocusedChanged = { actionChildFocused = it },
                        onClick = { if (fixes.size == 1) onFix(fixes.single().id) else fixMenuExpanded = !fixMenuExpanded },
                    )
                }
                if (fixMenuExpanded) {
                    LintFixMenu(issue.id, fixes, onDismiss = { fixMenuExpanded = false }, onFix = onFix)
                }
            }
        }
        if (hidden) {
            // Always shown on hidden rows, so Unhide is one click (or Tab and Enter) away.
            LintRowButton(
                label = "Unhide",
                testTag = "ciacola-doc-lint-unhide-${issue.id}",
                onFocusedChanged = { actionChildFocused = it },
                onClick = onUnhide,
            )
        }
        val hasMenuActions = onSendToReview != null || (isInsight && !hidden)
        if (hasMenuActions) {
            Box(contentAlignment = Alignment.CenterEnd) {
                if (revealOptionalActions) {
                    IconActionButton(
                        key = AllIconsKeys.Actions.MoreHorizontal,
                        contentDescription = "More actions for issue",
                        onClick = { menuExpanded = !menuExpanded },
                        interactionSource = moreInteraction,
                        modifier = Modifier.testTag("ciacola-doc-lint-more-${issue.id}").clipDisabledFilter(),
                        tooltip = { Text("Actions") },
                    )
                }
                if (menuExpanded) {
                    PopupMenu(
                        onDismissRequest = {
                            menuExpanded = false
                            true
                        },
                        horizontalAlignment = Alignment.End,
                        popupProperties = PopupProperties(focusable = true),
                        modifier = Modifier
                            .widthIn(min = 190.dp)
                            // Left by hand: watches whether Alt is held and consumes nothing (see the panel's).
                            .onPreviewKeyEvent { ev ->
                                menuAltHeld = ev.isAltPressed
                                false
                            }
                            .pointerInput(issue.id) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        menuAltHeld = event.keyboardModifiers.isAltPressed
                                    }
                                }
                            }
                            .testTag("ciacola-doc-lint-menu-${issue.id}"),
                    ) {
                        if (onSendToReview != null) {
                            selectableItem(
                                selected = false,
                                onClick = {
                                    val edit = menuAltHeld || altModifierHeldProvider()
                                    menuExpanded = false
                                    onSendToReview(edit)
                                },
                            ) {
                                Text(
                                    text = "Send to Review",
                                    style = JewelTheme.typography.regular,
                                    modifier = Modifier.testTag("ciacola-doc-lint-action-review-${issue.id}"),
                                )
                            }
                        }
                        if (isInsight && !hidden) {
                            selectableItem(
                                selected = false,
                                onClick = {
                                    menuExpanded = false
                                    onHide()
                                },
                            ) {
                                Text(
                                    text = "Hide",
                                    style = JewelTheme.typography.regular,
                                    modifier = Modifier.testTag("ciacola-doc-lint-action-hide-${issue.id}"),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    CiacolaContextMenuArea(items = contextItems) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, top = 1.dp, bottom = 1.dp)
                .clip(RoundedCornerShape(InspectorTokens.Corner))
                .hoverable(rowInteraction)
                .background(
                    when {
                        selected -> accent.copy(alpha = 0.12f)
                        rowHovered -> accent.copy(alpha = 0.06f)
                        else -> Color.Transparent
                    },
                )
                .clickable(
                    interactionSource = rowInteraction,
                    indication = null,
                    role = Role.Button,
                    onClick = onShow,
                )
                .then(if (compactHorizontal) Modifier.height(LintRowHeight) else Modifier.height(IntrinsicSize.Min))
                .then(if (hidden) Modifier.semantics { stateDescription = "Hidden" } else Modifier)
                .testTag("ciacola-doc-lint-issue-${issue.id}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(3.dp).fillMaxHeight().alpha(dimAlpha).background(severityColor).testTag("ciacola-doc-lint-stripe-${issue.id}"))
            Row(
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp, vertical = if (compactHorizontal) 0.dp else 4.dp),
                verticalAlignment = if (compactHorizontal) Alignment.CenterVertically else Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    when {
                        isError -> AllIconsKeys.General.Error
                        isInsight -> AllIconsKeys.General.ShowWarning
                        else -> AllIconsKeys.General.Warning
                    },
                    contentDescription = when (issue.severity) {
                        LintSeverity.Error -> "Error"
                        LintSeverity.Warning -> "Warning"
                        LintSeverity.Insight -> "Insight"
                    },
                    modifier = Modifier.size(13.dp).alpha(dimAlpha),
                )
                if (compactHorizontal) {
                    Text(
                        sentence,
                        style = inspectorBodyStyle(),
                        color = sentenceColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).testTag("ciacola-doc-lint-sentence-${issue.id}"),
                    )
                    actions()
                } else {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(sentence, style = inspectorBodyStyle(), color = sentenceColor, modifier = Modifier.testTag("ciacola-doc-lint-sentence-${issue.id}"))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { actions() }
                    }
                }
            }
        }
    }
}

/** The `Fix` menu of an issue with more than one fix: each fix by name, as in IntelliJ's quick-fix list. */
@Composable
private fun LintFixMenu(issueId: String, fixes: List<LintFixOption>, onDismiss: () -> Unit, onFix: (String) -> Unit) {
    PopupMenu(
        onDismissRequest = {
            onDismiss()
            true
        },
        horizontalAlignment = Alignment.Start,
        popupProperties = PopupProperties(focusable = true),
        modifier = Modifier.widthIn(min = 190.dp).testTag("ciacola-doc-lint-fix-menu-$issueId"),
    ) {
        fixes.forEach { fix ->
            selectableItem(
                selected = false,
                onClick = {
                    onDismiss()
                    onFix(fix.id)
                },
            ) {
                Text(
                    text = fix.label,
                    style = JewelTheme.typography.regular,
                    modifier = Modifier.testTag("ciacola-doc-lint-fix-option-${fix.id}-$issueId"),
                )
            }
        }
    }
}

private val LintRowHeight = 30.dp
private const val HiddenRowAlpha = 0.5f
private val LintRowButtonHeight = 24.dp
private val LintFixSlotWidth = 40.dp

/**
 * Compact 24dp row action (`Show`, `Fix`): a Jewel [OutlinedButton] with less padding, so it fits
 * an Issues row (#152). Jewel draws its border, focus ring and pressed state.
 */
@Composable
private fun LintRowButton(
    label: String,
    testTag: String,
    onFocusedChanged: (Boolean) -> Unit = {},
    onClick: () -> Unit,
) {
    val base = JewelTheme.outlinedButtonStyle
    val style = remember(base) {
        ButtonStyle(
            colors = base.colors,
            metrics = ButtonMetrics(
                cornerSize = base.metrics.cornerSize,
                padding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                minSize = DpSize(LintFixSlotWidth, LintRowButtonHeight),
                borderWidth = base.metrics.borderWidth,
                focusOutlineExpand = base.metrics.focusOutlineExpand,
            ),
            focusOutlineAlignment = base.focusOutlineAlignment,
        )
    }
    OutlinedButton(
        onClick = onClick,
        style = style,
        textStyle = inspectorBodyStyle(),
        modifier = Modifier
            .height(LintRowButtonHeight)
            .onFocusChanged { onFocusedChanged(it.isFocused) }
            .testTag(testTag),
    ) {
        Text(label, maxLines = 1)
    }
}
