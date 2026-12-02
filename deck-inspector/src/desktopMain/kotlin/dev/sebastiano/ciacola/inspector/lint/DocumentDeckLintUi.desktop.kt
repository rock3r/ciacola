package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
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
import dev.sebastiano.ciacola.inspector.design.InspectorSegmented
import dev.sebastiano.ciacola.inspector.design.designActivatableFocus
import dev.sebastiano.ciacola.inspector.design.humanizeTokenKey
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreDecodeResult
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreUpdateResult
import dev.sebastiano.ciacola.ui.CiacolaContextMenuArea
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.CiacolaPrimaryButton
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.InspectorTooltip
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import dev.sebastiano.ciacola.ui.inspectorAccent
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.VerticalScrollbar
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography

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
 * `Slide N · "Title" · K issues` headers, one plain sentence per issue, hover-revealed `Fix` and
 * `⋯` / right-click actions (`Send to Review`, `Suppress…`), and a flat `Suppressed` list with
 * `Restore`.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun DocumentDeckLintPanel(
    controller: DocumentDeckLintController,
    currentSlideIndex: Int = 0,
    themeNamesProvider: () -> List<String> = { controller.store.document.themes.keys.toList() },
    onJumpToIssue: ((DocumentLintIssue) -> Unit)? = null,
    autoAuditCurrentSlide: Boolean = true,
    modifier: Modifier = Modifier,
    compactHorizontal: Boolean = true,
    auditScope: CoroutineScope = rememberCoroutineScope(),
    onExternalCheckDeck: (() -> Unit)? = null,
    onExternalCheckSlide: ((Int) -> Unit)? = null,
    onExternalCancelChecks: (() -> Unit)? = null,
    isCheckingCopyInsights: Boolean = false,
    copyInsightsError: String? = null,
    onOpenInsightsSettings: (() -> Unit)? = null,
    onSendToReview: ((DocumentLintIssue, editBeforeSending: Boolean) -> Unit)? = null,
    onRestoreStageFocus: (() -> Unit)? = null,
) {
    val storeRev = controller.store.revision
    val ignoreRev = controller.ignoreRevision
    val currentSpecimensEpoch = controller.specimensEpoch
    val colors = JewelTheme.globalColors
    val listState = rememberLazyListState()
    val collapsed = remember { mutableStateMapOf<String, Boolean>() }
    var lastObservedSpecimensEpoch by remember(controller) { mutableLongStateOf(currentSpecimensEpoch) }
    var showSuppressed by remember(controller) { mutableStateOf(false) }
    var suppressDialogIssue by remember(controller) { mutableStateOf<DocumentLintIssue?>(null) }
    var suppressError by remember(controller) { mutableStateOf<String?>(null) }
    var restoreError by remember(controller) { mutableStateOf<String?>(null) }
    var altModifierHeld by remember { mutableStateOf(false) }

    LaunchedEffect(autoAuditCurrentSlide, currentSlideIndex, storeRev, controller.isPaused, currentSpecimensEpoch) {
        val epochChanged = currentSpecimensEpoch != lastObservedSpecimensEpoch
        lastObservedSpecimensEpoch = currentSpecimensEpoch
        if (autoAuditCurrentSlide && !controller.isPaused && !controller.isAuditing) {
            if (!epochChanged || controller.shouldAutoAuditOnSpecimensEpoch(currentSpecimensEpoch)) {
                controller.lintSlideNow(slideIndex = currentSlideIndex, themeNames = themeNamesProvider())
            }
        }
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
            !controller.isPaused -> controller.startFullDeckAudit(scope = auditScope, themeNames = themeNamesProvider())
        }
    }

    val ignoreStore = remember(controller, ignoreRev) { controller.effectiveIgnoreStore() }
    val decodeResult = remember(controller, ignoreRev, showSuppressed) { controller.loadSuppressedIgnores() }
    val suppressedEntries = when (decodeResult) {
        is InsightsIgnoreDecodeResult.Loaded -> decodeResult.document.ignores
        is InsightsIgnoreDecodeResult.FallbackEmpty -> emptyList()
    }
    val suppressedLoadError = (decodeResult as? InsightsIgnoreDecodeResult.FallbackEmpty)?.reason
    val ignoreReadOnly = ignoreStore == null || ignoreStore.isReadOnly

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
            suppressedCount = suppressedEntries.size,
            showingSuppressed = showSuppressed,
            onToggleSuppressed = {
                restoreError = null
                showSuppressed = !showSuppressed
            },
            onCheckDeck = ::checkDeck,
            onCheckSlide = {
                if (!controller.isPaused) {
                    if (onExternalCheckSlide != null) {
                        onExternalCheckSlide(currentSlideIndex)
                    } else {
                        auditScope.launch {
                            controller.lintSlideNow(slideIndex = currentSlideIndex, themeNames = themeNamesProvider())
                        }
                    }
                }
            },
        )
        if (controller.isAuditing || isCheckingCopyInsights) {
            val fraction = if (controller.isAuditing) controller.progress.coerceIn(0.02f, 1f) else 0.9f
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(colors.borders.normal.copy(alpha = 0.45f))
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
        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())

        val document = controller.store.document
        if (showSuppressed) {
            InsightsSuppressedListContent(
                entries = suppressedEntries,
                document = document,
                isReadOnly = ignoreReadOnly,
                loadError = suppressedLoadError,
                restoreError = restoreError,
                useLazyList = true,
                onRestore = { entry ->
                    val ok = controller.restoreSuppressedIgnore(
                        entry = entry,
                        refreshScope = auditScope,
                        currentSlideIndex = currentSlideIndex,
                        themeNames = themeNamesProvider(),
                        onExternalRefreshDeck = onExternalCheckDeck,
                        onExternalRefreshSlide = onExternalCheckSlide,
                    )
                    restoreError = if (ok) {
                        null
                    } else {
                        "Could not restore this suppressed insight."
                    }
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        } else {
            val filtered = controller.filteredIssues
            val groups = remember(filtered, storeRev) { groupLintIssuesBySlide(filtered, document) }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (groups.isEmpty()) {
                    LintEmptyState(
                        controller = controller,
                        onCheckDeck = ::checkDeck,
                        hasCopyInsightsError = copyInsightsError != null,
                        suppressedCount = suppressedEntries.size,
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(end = 10.dp).testTag("ciacola-doc-lint-list"),
                    ) {
                        for (group in groups) {
                            val isCollapsed = collapsed[group.slideId] == true
                            item(key = "group-${group.slideId}") {
                                LintGroupHeader(group, isCollapsed) { collapsed[group.slideId] = !isCollapsed }
                            }
                            if (!isCollapsed) {
                                items(group.issues, key = { it.id }) { issue ->
                                    LintIssueRow(
                                        issue = issue,
                                        sentence = plainLintSentence(issue, document),
                                        selected = controller.selectedIssueId == issue.id,
                                        compactHorizontal = compactHorizontal,
                                        altModifierHeldProvider = { altModifierHeld },
                                        onShow = {
                                            controller.selectedIssueId = issue.id
                                            onJumpToIssue?.invoke(issue)
                                        },
                                        onFix = lintFixDescription(issue)?.let { desc -> desc to { controller.fixIssue(issue); Unit } },
                                        onSendToReview = onSendToReview?.let { handler ->
                                            { editBeforeSending ->
                                                controller.selectedIssueId = issue.id
                                                handler(issue, editBeforeSending)
                                            }
                                        },
                                        onSuppress = {
                                            suppressError = null
                                            suppressDialogIssue = issue
                                        },
                                        suppressAnchorContent = {
                                            if (suppressDialogIssue?.id == issue.id) {
                                                SuppressInsightPopup(
                                                    issue = issue,
                                                    document = document,
                                                    isReadOnly = ignoreReadOnly,
                                                    errorMessage = suppressError,
                                                    onSuppress = { scopeChoice, note ->
                                                        when (val res = controller.suppressInsight(issue, scopeChoice, note)) {
                                                            is InsightsIgnoreUpdateResult.Updated -> {
                                                                suppressError = null
                                                                suppressDialogIssue = null
                                                                onRestoreStageFocus?.invoke()
                                                            }
                                                            is InsightsIgnoreUpdateResult.ReadOnly -> {
                                                                suppressError = res.reason
                                                            }
                                                            is InsightsIgnoreUpdateResult.LoadFailed -> {
                                                                suppressError = res.reason
                                                            }
                                                            is InsightsIgnoreUpdateResult.Rejected -> {
                                                                suppressError = res.reason
                                                            }
                                                            is InsightsIgnoreUpdateResult.SaveFailed -> {
                                                                suppressError = res.message
                                                            }
                                                        }
                                                    },
                                                    onDismiss = { fromEsc ->
                                                        suppressError = null
                                                        suppressDialogIssue = null
                                                        if (fromEsc) onRestoreStageFocus?.invoke()
                                                    },
                                                )
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                    VerticalScrollbar(
                        scrollState = listState,
                        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                    )
                }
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
    suppressedCount: Int = 0,
    showingSuppressed: Boolean = false,
    onToggleSuppressed: () -> Unit = {},
    onCheckDeck: () -> Unit,
    onCheckSlide: () -> Unit,
) {
    val colors = JewelTheme.globalColors
    val filters: @Composable () -> Unit = {
        InspectorSegmented(
            options = LintSeverityFilter.entries,
            selected = if (showingSuppressed) null else controller.severityFilter,
            label = {
                compactLintFilterLabel(
                    filter = it,
                    totalCount = controller.issues.size,
                    errorCount = controller.errorCount,
                    warningCount = controller.warningCount,
                    insightCount = controller.insightCount,
                )
            },
            testTag = { "ciacola-doc-lint-filter-${it.name.lowercase()}" },
            onSelect = { chosen ->
                if (showingSuppressed) onToggleSuppressed()
                controller.severityFilter = chosen
            },
            equalWidths = false,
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
        // The empty state carries the one `Check deck` call to action until the deck is checked.
        if (!lintEmptyStateOwnsCheckDeck(controller) || isCheckingCopyInsights) {
            OutlinedButton(
                onClick = onCheckDeck,
                enabled = !controller.isPaused || controller.isAuditing || controller.hasPausedAudit || isCheckingCopyInsights,
                modifier = Modifier.testTag("ciacola-doc-lint-audit-all"),
            ) { Text(deckLabel, style = inspectorBodyStyle()) }
        }
        OutlinedButton(
            onClick = onCheckSlide,
            enabled = !controller.isAuditing && !controller.isPaused,
            modifier = Modifier.testTag("ciacola-doc-lint-audit-slide"),
        ) { Text("Check slide", style = inspectorBodyStyle()) }
    }
    val suppressedToggle: (@Composable () -> Unit)? = if (suppressedCount > 0 || showingSuppressed) {
        {
            LintTogglePillButton(
                label = "Suppressed $suppressedCount",
                selected = showingSuppressed,
                tooltip = if (showingSuppressed) "Back to Issues" else "Show suppressed insights ($suppressedCount)",
                testTag = "ciacola-doc-lint-suppressed-toggle",
                onClick = onToggleSuppressed,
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
            suppressedToggle?.invoke()
        }
    } else {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                buttons()
                Box(Modifier.weight(1f))
                suppressedToggle?.invoke()
            }
            filters()
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LintTogglePillButton(
    label: String,
    selected: Boolean,
    tooltip: String,
    testTag: String,
    onClick: () -> Unit,
) {
    val colors = JewelTheme.globalColors
    val accent = inspectorAccent()
    val focusRingColor = rememberAccessibleFocusRingColor()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(InspectorTokens.Corner)
    val bg = when {
        selected -> accent.copy(alpha = 0.16f)
        hovered -> colors.borders.normal.copy(alpha = 0.25f)
        else -> Color.Transparent
    }
    val border = if (selected) accent else colors.borders.normal
    InspectorTooltip(tooltip) {
        Box(
            modifier = Modifier
                .height(LintRowButtonHeight)
                .clip(shape)
                .background(bg, shape)
                .border(1.dp, border, shape)
                .accessibleFocusRing(focused, focusRingColor, cornerRadius = InspectorTokens.Corner)
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                )
                .semantics {
                    this.selected = selected
                    this.stateDescription = if (selected) "Selected" else "Not selected"
                }
                .padding(horizontal = 8.dp)
                .testTag(testTag),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = inspectorBodyStyle().copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = colors.text.normal,
                maxLines = 1,
            )
        }
    }
}

/** `true` while the empty state shows its own `Check deck` button (the toolbar then hides its copy). */
fun lintEmptyStateOwnsCheckDeck(controller: DocumentDeckLintController): Boolean =
    !controller.isAuditing && !controller.isPaused && controller.auditScope != LintAuditScope.Deck && controller.issues.isEmpty()

@Composable
private fun LintEmptyState(
    controller: DocumentDeckLintController,
    onCheckDeck: () -> Unit,
    hasCopyInsightsError: Boolean = false,
    suppressedCount: Int = 0,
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
                    suppressedCount > 0 -> "$suppressedCount ${if (suppressedCount == 1) "insight is" else "insights are"} suppressed."
                    else -> null
                }
                "No insights" to other
            }
            LintSeverityFilter.All -> "No issues" to null
        }
        controller.auditScope == LintAuditScope.None -> "Not checked yet" to "Check the deck for contrast, overflow, and layout problems."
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
            val suppressedNote = if (suppressedCount > 0) {
                "$suppressedCount suppressed ${if (suppressedCount == 1) "insight stays" else "insights stay"} hidden."
            } else {
                "Every slide passed contrast, overflow, and layout checks."
            }
            "No issues found" to suppressedNote
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(InspectorTokens.SectionHorizontalPadding, 16.dp).testTag("ciacola-doc-lint-empty"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(title, style = inspectorBodyStyle().copy(fontSize = InspectorTokens.Title), fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("ciacola-doc-lint-empty-title"))
        detail?.let { Text(it, style = inspectorBodyStyle(), color = colors.text.info) }
        if (lintEmptyStateOwnsCheckDeck(controller)) {
            CiacolaPrimaryButton(
                text = "Check deck",
                onClick = onCheckDeck,
                modifier = Modifier.testTag("ciacola-doc-lint-check-deck"),
            )
        }
    }
}

@Composable
private fun LintGroupHeader(group: LintSlideGroup, collapsed: Boolean, onToggle: () -> Unit) {
    val colors = JewelTheme.globalColors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(28.dp)
            .clickable(onClick = onToggle)
            .semantics { role = Role.Button; stateDescription = if (collapsed) "Collapsed" else "Expanded" }
            .padding(horizontal = 8.dp)
            .testTag("ciacola-doc-lint-group-${group.slideId}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(if (collapsed) AllIconsKeys.General.ChevronRight else AllIconsKeys.General.ChevronDown, contentDescription = null, modifier = Modifier.size(12.dp))
        Text(
            group.headerText,
            style = inspectorBodyStyle(),
            fontWeight = FontWeight.SemiBold,
            color = colors.text.normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("ciacola-doc-lint-group-title-${group.slideId}"),
        )
    }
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
    onFix: Pair<String, () -> Unit>?,
    onSendToReview: ((editBeforeSending: Boolean) -> Unit)?,
    onSuppress: () -> Unit,
    suppressAnchorContent: @Composable () -> Unit,
) {
    val colors = JewelTheme.globalColors
    val focusRingColor = rememberAccessibleFocusRingColor()
    val isError = issue.severity == LintSeverity.Error
    val isInsight = issue.severity == LintSeverity.Insight
    val severityColor = when (issue.severity) {
        LintSeverity.Error -> colors.outlines.error
        LintSeverity.Warning -> colors.outlines.warning
        LintSeverity.Insight -> colors.borders.normal
    }
    val accent = inspectorAccent()
    val rowInteraction = remember { MutableInteractionSource() }
    val rowHovered by rowInteraction.collectIsHoveredAsState()
    val rowFocused by rowInteraction.collectIsFocusedAsState()
    var actionChildFocused by remember { mutableStateOf(false) }
    var menuExpanded by remember(issue.id) { mutableStateOf(false) }
    var menuAltHeld by remember(issue.id) { mutableStateOf(false) }
    val revealOptionalActions = rowHovered || selected || rowFocused || actionChildFocused || menuExpanded

    val contextItems: () -> List<ContextMenuItem> = {
        buildList {
            if (onSendToReview != null) {
                add(
                    ContextMenuItem("Send to Review") {
                        onSendToReview(altModifierHeldProvider())
                    },
                )
            }
            if (isInsight) {
                add(ContextMenuItem("Suppress…") { onSuppress() })
            }
            if (onFix != null) {
                add(ContextMenuItem("Fix") { onFix.second() })
            }
            add(ContextMenuItem("Show on slide") { onShow() })
        }
    }

    val actions: @Composable () -> Unit = {
        if (!isInsight) {
            Box(Modifier.width(LintThemeTagWidth), contentAlignment = Alignment.CenterEnd) {
                issue.themeName?.let { theme ->
                    Text(
                        humanizeTokenKey(theme),
                        style = inspectorCaptionStyle(),
                        color = colors.text.info,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clip(RoundedCornerShape(InspectorTokens.Corner))
                            .border(1.dp, colors.borders.normal, RoundedCornerShape(InspectorTokens.Corner))
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                            .testTag("ciacola-doc-lint-theme-${issue.id}"),
                    )
                }
            }
            LintRowButton("Show", "ciacola-doc-lint-show-${issue.id}", onClick = onShow)
        }
        if (onFix != null) {
            Box(Modifier.width(LintFixSlotWidth)) {
                if (revealOptionalActions || !isInsight) {
                    InspectorTooltip(onFix.first) {
                        LintRowButton(
                            label = "Fix",
                            testTag = "ciacola-doc-lint-fix-${issue.id}",
                            onFocusedChanged = { actionChildFocused = it },
                            onClick = onFix.second,
                        )
                    }
                }
            }
        } else if (!isInsight) {
            Box(Modifier.width(LintFixSlotWidth))
        }
        val hasMenuActions = onSendToReview != null || isInsight
        if (hasMenuActions) {
            Box(
                modifier = Modifier.width(LintMoreSlotWidth),
                contentAlignment = Alignment.CenterEnd,
            ) {
                val showMoreButton = revealOptionalActions
                val moreInteraction = remember { MutableInteractionSource() }
                val moreHovered by moreInteraction.collectIsHoveredAsState()
                val moreFocused by moreInteraction.collectIsFocusedAsState()
                if (showMoreButton || moreFocused) {
                    val moreShape = RoundedCornerShape(InspectorTokens.Corner)
                    val moreBg = when {
                        menuExpanded -> accent.copy(alpha = 0.16f)
                        moreHovered -> colors.borders.normal.copy(alpha = 0.25f)
                        else -> Color.Transparent
                    }
                    InspectorTooltip("Actions") {
                        Box(
                            modifier = Modifier
                                .size(LintRowButtonHeight)
                                .clip(moreShape)
                                .background(moreBg, moreShape)
                                .accessibleFocusRing(moreFocused, focusRingColor, cornerRadius = InspectorTokens.Corner)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(
                                    interactionSource = moreInteraction,
                                    indication = null,
                                    role = Role.Button,
                                    onClick = { menuExpanded = !menuExpanded },
                                )
                                .semantics { contentDescription = "More actions for issue" }
                                .testTag("ciacola-doc-lint-more-${issue.id}"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                key = AllIconsKeys.Actions.MoreHorizontal,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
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
                        if (isInsight) {
                            selectableItem(
                                selected = false,
                                onClick = {
                                    menuExpanded = false
                                    onSuppress()
                                },
                            ) {
                                Text(
                                    text = "Suppress…",
                                    style = JewelTheme.typography.regular,
                                    modifier = Modifier.testTag("ciacola-doc-lint-action-suppress-${issue.id}"),
                                )
                            }
                        }
                    }
                }
                suppressAnchorContent()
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
                .testTag("ciacola-doc-lint-issue-${issue.id}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(severityColor).testTag("ciacola-doc-lint-stripe-${issue.id}"))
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
                    modifier = Modifier.size(13.dp),
                )
                if (compactHorizontal) {
                    Text(
                        sentence,
                        style = inspectorBodyStyle(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).testTag("ciacola-doc-lint-sentence-${issue.id}"),
                    )
                    actions()
                } else {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(sentence, style = inspectorBodyStyle(), modifier = Modifier.testTag("ciacola-doc-lint-sentence-${issue.id}"))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { actions() }
                    }
                }
            }
        }
    }
}

private val LintRowHeight = 30.dp
private val LintRowButtonHeight = 24.dp
private val LintThemeTagWidth = 64.dp
private val LintFixSlotWidth = 40.dp
private val LintMoreSlotWidth = 26.dp

/** Compact 24dp row action (`Show`, `Fix`). */
@Composable
private fun LintRowButton(
    label: String,
    testTag: String,
    onFocusedChanged: (Boolean) -> Unit = {},
    onClick: () -> Unit,
) {
    val colors = JewelTheme.globalColors
    val focusRingColor = rememberAccessibleFocusRingColor()
    val shape = RoundedCornerShape(InspectorTokens.Corner)
    Box(
        modifier = Modifier
            .height(LintRowButtonHeight)
            .widthIn(min = LintFixSlotWidth)
            .clip(shape)
            .border(1.dp, colors.borders.normal, shape)
            .designActivatableFocus(focusRingColor, onFocusedChanged = onFocusedChanged)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp)
            .testTag(testTag),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = inspectorBodyStyle(), maxLines = 1)
    }
}
