package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.design.designActivatableFocus
import dev.sebastiano.ciacola.inspector.design.humanizeTokenKey
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.element.InspectorDisplayNames
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreDecodeResult
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreEntry
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreScope
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreUpdateResult
import dev.sebastiano.ciacola.inspector.insights.SlideInsightCheckIds
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import dev.sebastiano.ciacola.ui.inspectorAccent
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.IconButton
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.component.VerticalScrollbar
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography
import dev.sebastiano.ciacola.ui.shortcut.saveEditShortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioPopupShortcutRoot
import org.jetbrains.jewel.ui.component.DefaultButton

private val SUPPRESS_POPUP_WIDTH_DP = 328.dp

/** Plain-language title for a structural or copy Insight rule ID (never shows raw `RULE_ID` codes). */
fun humanInsightRuleTitle(rule: String): String = when (rule.trim()) {
    StructuralInsightRules.TEMPLATE_REPETITION -> "Repeated slide layout"
    StructuralInsightRules.CARDITIS -> "Card styling overused"
    StructuralInsightRules.DECORATIVE_EYEBROW -> "Redundant eyebrow label"
    StructuralInsightRules.WEAK_TYPOGRAPHIC_HIERARCHY -> "Weak heading contrast"
    StructuralInsightRules.STAGE_DENSITY -> "Too much text on the slide"
    StructuralInsightRules.MARGIN_JITTER -> "Shifting left margins"
    StructuralInsightRules.THEME_TOKEN_BYPASS -> "Color bypasses the theme"
    StructuralInsightRules.EMOJI_AS_ICON -> "Emoji used as an icon"
    StructuralInsightRules.ANIMATION_SPAM -> "Too many identical animations"
    SlideInsightCheckIds.CHATBOT_CORPORATE_FILLER -> "Chatbot or corporate filler"
    SlideInsightCheckIds.FORMULAIC_ANTITHESIS -> "Formulaic contrast phrasing"
    SlideInsightCheckIds.STAGE_PROSE_WALL -> "Dense prose wall on stage"
    SlideInsightCheckIds.NOTES_VERBATIM_REDUNDANCY -> "Speaker notes repeat slide"
    SlideInsightCheckIds.MEANING_PRESERVED -> "Meaning check"
    PlaybackInsightRules.FRAME_BUDGET_DROP -> "Playback dropped below 60 fps"
    else -> humanizeTokenKey(rule.trim()).ifEmpty { "Insight rule" }
}

/** Plain-language label for each [InsightsIgnoreScope] stop in `Suppress…` and `Suppressed`. */
fun humanSuppressScopeLabel(scope: InsightsIgnoreScope): String = when (scope) {
    InsightsIgnoreScope.Element -> "This element"
    InsightsIgnoreScope.Slide -> "This slide"
    InsightsIgnoreScope.Deck -> "Whole deck"
}

/** Available suppression scopes for [issue], omitting `This element` when no [DocumentLintIssue.nodeId] exists. */
fun availableSuppressScopes(issue: DocumentLintIssue): List<InsightsIgnoreScope> =
    if (!issue.nodeId.isNullOrBlank()) {
        listOf(InsightsIgnoreScope.Element, InsightsIgnoreScope.Slide, InsightsIgnoreScope.Deck)
    } else {
        listOf(InsightsIgnoreScope.Slide, InsightsIgnoreScope.Deck)
    }

/** Human-readable target summary for a persisted [InsightsIgnoreEntry]. */
fun describeSuppressedTarget(
    entry: InsightsIgnoreEntry,
    document: DeckDocument?,
): String = when (entry.scope) {
    InsightsIgnoreScope.Deck -> "Whole deck"
    InsightsIgnoreScope.Slide -> {
        val slideId = entry.slideId
        val idx = slideId?.let { id -> document?.slides?.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
        val slide = idx?.let { document?.slides?.getOrNull(it) }
        val slideLabel = buildSlideSummaryLabel(slide, idx, slideId)
        slideLabel
    }
    InsightsIgnoreScope.Element -> {
        val slideId = entry.slideId
        val idx = slideId?.let { id -> document?.slides?.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
        val slide = idx?.let { document?.slides?.getOrNull(it) }
        val slideLabel = buildSlideSummaryLabel(slide, idx, slideId)
        val nodeId = entry.nodeId
        val node = slide?.let { s -> nodeId?.let { id -> DocumentThemeResolver.findNode(s.nodes, id) } }
        val nodeLabel = node?.let { InspectorDisplayNames.nodeDisplayName(it) }
            ?: nodeId?.substringAfterLast(':')?.let { InspectorDisplayNames.humanizeIdentifier(it) }
            ?: "Element"
        "$slideLabel · \u201C$nodeLabel\u201D"
    }
}

private fun buildSlideSummaryLabel(
    slide: SlideSpec?,
    slideIndex: Int?,
    slideId: String?,
): String {
    val numPart = if (slideIndex != null) "Slide ${slideIndex + 1}" else slideId ?: "Slide"
    val titlePart = lintSlideTitle(slide).takeIf { it.isNotBlank() }
    return if (titlePart != null) "$numPart (\u201C$titlePart\u201D)" else numPart
}

fun stableSuppressedEntryKey(entry: InsightsIgnoreEntry): String =
    "${entry.rule}:${entry.scope.name}:${entry.slideId.orEmpty()}:${entry.nodeId.orEmpty()}"

/**
 * Compact anchored Jewel [PopupContainer] for suppressing an Insight with `Scope` (`This element`,
 * `This slide`, `Whole deck`) and an optional `Note` stored in `<deckId>.insights-ignores.json`.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun SuppressInsightPopup(
    issue: DocumentLintIssue,
    document: DeckDocument?,
    isReadOnly: Boolean,
    errorMessage: String? = null,
    onSuppress: (scope: InsightsIgnoreScope, note: String?) -> Unit,
    onDismiss: (fromEscapeKey: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = JewelTheme.globalColors
    val isDark = JewelTheme.isDark
    val scopeOptions = remember(issue.id, issue.nodeId) { availableSuppressScopes(issue) }
    var selectedScope by remember(issue.id, scopeOptions) { mutableStateOf(scopeOptions.first()) }
    val noteState = rememberTextFieldState("")
    val noteFocusRequester = remember(issue.id) { FocusRequester() }
    var noteFocused by remember(issue.id) { mutableStateOf(false) }
    var initialFocusDone by remember(issue.id) { mutableStateOf(false) }
    var swallowEscapeKeyUp by remember { mutableStateOf(false) }

    LaunchedEffect(issue.id) {
        var attempts = 0
        while (!noteFocused && !initialFocusDone && attempts < 10) {
            val requested = runCatching { noteFocusRequester.requestFocus() }.getOrDefault(false)
            if (requested && noteFocused) {
                initialFocusDone = true
                break
            }
            withFrameNanos {}
            attempts++
        }
        initialFocusDone = true
    }

    val ruleSummary = remember(issue.code, issue.title) {
        issue.title.trim().takeIf { it.isNotEmpty() } ?: humanInsightRuleTitle(issue.code)
    }
    val targetLabel = remember(issue.id, document) {
        if (!issue.nodeId.isNullOrBlank()) {
            lintNodeName(document, issue.slideId, issue.nodeId)
        } else {
            val idx = document?.slides?.indexOfFirst { it.id == issue.slideId }?.takeIf { it >= 0 }
            buildSlideSummaryLabel(idx?.let { document.slides[it] }, idx, issue.slideId)
        }
    }

    // Left by hand: the popup hands Esc to this callback and swallows it before its content (and the
    // content's shortcut root) sees it.
    fun handlePopupKeyEvent(ev: KeyEvent): Boolean {
        if (ev.key == Key.Escape) {
            if (ev.type == KeyEventType.KeyUp && swallowEscapeKeyUp) {
                swallowEscapeKeyUp = false
                return true
            }
            if (ev.type == KeyEventType.KeyDown) {
                swallowEscapeKeyUp = true
                onDismiss(true)
                return true
            }
            return true
        }
        return false
    }

    PopupContainer(
        onDismissRequest = { onDismiss(false) },
        horizontalAlignment = Alignment.End,
        popupProperties = PopupProperties(
            focusable = true,
            dismissOnBackPress = false,
            dismissOnClickOutside = true,
        ),
        modifier = modifier
            .width(SUPPRESS_POPUP_WIDTH_DP)
            .onPreviewKeyEvent(::handlePopupKeyEvent)
            .testTag("ciacola-suppress-popup"),
    ) {
        // The popup is a scene of its own: ⌘⏎ / Ctrl+Enter suppresses the insight.
        StudioPopupShortcutRoot(
            Modifier.saveEditShortcut(enabled = !isReadOnly) {
                onSuppress(selectedScope, noteState.text.toString().trim().takeIf { it.isNotEmpty() })
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Suppress insight",
                        style = JewelTheme.typography.regular.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.text.normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(
                        onClick = { onDismiss(false) },
                        modifier = Modifier
                            .size(22.dp)
                            .designActivatableFocus(rememberAccessibleFocusRingColor())
                            .testTag("ciacola-suppress-close"),
                    ) {
                        Icon(
                            key = AllIconsKeys.Actions.Close,
                            contentDescription = "Close suppress popup",
                            modifier = Modifier.size(12.dp),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = ruleSummary,
                        style = inspectorBodyStyle(),
                        fontWeight = FontWeight.Medium,
                        color = colors.text.normal,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("ciacola-suppress-rule-summary"),
                    )
                    Text(
                        text = targetLabel,
                        style = inspectorCaptionStyle(),
                        color = inspectorSecondaryTextColor(isDark),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("ciacola-suppress-target-summary"),
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Scope",
                        style = inspectorBodyStyle(),
                        color = inspectorSecondaryTextColor(isDark),
                    )
                    InspectorMenuComboBox(
                        labelContent = {
                        Text(
                            text = humanSuppressScopeLabel(selectedScope),
                            style = JewelTheme.typography.regular,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        },
                        enabled = !isReadOnly,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(26.dp)
                            .testTag("ciacola-suppress-scope-dropdown"),
                        content = {
                            for (scopeOption in scopeOptions) {
                                selectableItem(
                                    selected = selectedScope == scopeOption,
                                    onClick = { selectedScope = scopeOption },
                                ) {
                                    Text(
                                        text = humanSuppressScopeLabel(scopeOption),
                                        style = JewelTheme.typography.regular,
                                        modifier = Modifier.testTag("ciacola-suppress-scope-${scopeOption.name.lowercase()}"),
                                    )
                                }
                            }
                        },
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Note (optional)",
                        style = inspectorBodyStyle(),
                        color = inspectorSecondaryTextColor(isDark),
                    )
                    TextField(
                        state = noteState,
                        enabled = !isReadOnly,
                        placeholder = {
                            Text(
                                text = "Why this is intentional…",
                                style = JewelTheme.typography.regular,
                                color = inspectorSecondaryTextColor(isDark),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .onPlaced {
                                if (!initialFocusDone && !noteFocused && !isReadOnly) {
                                    runCatching { noteFocusRequester.requestFocus() }
                                }
                            }
                            .onFocusChanged { state ->
                                if (state.isFocused) {
                                    noteFocused = true
                                    initialFocusDone = true
                                }
                            }
                            .focusRequester(noteFocusRequester)
                            .trackAuthoringTextInputFocus()
                            .testTag("ciacola-suppress-note-input"),
                    )
                }

                val resolvedError = errorMessage
                    ?: if (isReadOnly) "This deck is read-only; suppressions cannot be saved to disk." else null
                if (resolvedError != null) {
                    Text(
                        text = resolvedError,
                        style = inspectorCaptionStyle(),
                        color = colors.outlines.error,
                        modifier = Modifier.testTag("ciacola-suppress-error"),
                    )
                }

                Divider(Orientation.Horizontal, Modifier.fillMaxWidth())

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = { onDismiss(false) },
                            modifier = Modifier.testTag("ciacola-suppress-cancel"),
                        ) {
                            Text("Cancel", style = JewelTheme.typography.regular)
                        }
                        DefaultButton(
                            onClick = {
                                onSuppress(
                                    selectedScope,
                                    noteState.text.toString().trim().takeIf { it.isNotEmpty() },
                                )
                            },
                            modifier = Modifier.testTag("ciacola-suppress-confirm"),
                            enabled = !isReadOnly,
                        ) {
                            Text("Suppress", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Flat list of suppressed Insight rules backed by `<deckId>.insights-ignores.json` with a hover/focus
 * `Restore` action. Reusable across both the Issues dock and the Insights Settings page.
 */
@Composable
fun InsightsSuppressedListContent(
    entries: List<InsightsIgnoreEntry>,
    document: DeckDocument?,
    isReadOnly: Boolean,
    loadError: String? = null,
    restoreError: String? = null,
    useLazyList: Boolean = true,
    onRestore: (InsightsIgnoreEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = JewelTheme.globalColors
    val isDark = JewelTheme.isDark

    Column(
        modifier = modifier.testTag("ciacola-suppressed-list"),
    ) {
        if (loadError != null) {
            Text(
                text = "Could not load suppressed insights: $loadError",
                style = inspectorBodyStyle(),
                color = colors.outlines.error,
                modifier = Modifier
                    .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 6.dp)
                    .testTag("ciacola-suppressed-load-error"),
            )
        }
        if (restoreError != null) {
            Text(
                text = restoreError,
                style = inspectorBodyStyle(),
                color = colors.outlines.error,
                modifier = Modifier
                    .padding(horizontal = InspectorTokens.SectionHorizontalPadding, vertical = 4.dp)
                    .testTag("ciacola-suppressed-restore-error"),
            )
        }
        if (entries.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = if (useLazyList) InspectorTokens.SectionHorizontalPadding else 0.dp,
                        vertical = if (useLazyList) 16.dp else 4.dp,
                    )
                    .testTag("ciacola-suppressed-empty"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "No suppressed insights",
                    style = inspectorBodyStyle().copy(fontWeight = FontWeight.SemiBold),
                    color = colors.text.normal,
                )
                Text(
                    text = "Suppressed findings appear here so you can restore them anytime.",
                    style = inspectorBodyStyle(),
                    color = inspectorSecondaryTextColor(isDark),
                )
            }
        } else if (useLazyList) {
            val listState = rememberLazyListState()
            Box(Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().padding(end = 10.dp),
                ) {
                    items(entries, key = ::stableSuppressedEntryKey) { entry ->
                        SuppressedInsightRow(
                            entry = entry,
                            document = document,
                            isReadOnly = isReadOnly,
                            horizontalPadding = 12.dp,
                            onRestore = { onRestore(entry) },
                        )
                    }
                }
                VerticalScrollbar(
                    scrollState = listState,
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                for (entry in entries) {
                    SuppressedInsightRow(
                        entry = entry,
                        document = document,
                        isReadOnly = isReadOnly,
                        horizontalPadding = 0.dp,
                        onRestore = { onRestore(entry) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SuppressedInsightRow(
    entry: InsightsIgnoreEntry,
    document: DeckDocument?,
    isReadOnly: Boolean,
    horizontalPadding: androidx.compose.ui.unit.Dp,
    onRestore: () -> Unit,
) {
    val colors = JewelTheme.globalColors
    val isDark = JewelTheme.isDark
    val accent = inspectorAccent()
    val focusRingColor = rememberAccessibleFocusRingColor()
    val rowInteraction = remember { MutableInteractionSource() }
    val rowHovered by rowInteraction.collectIsHoveredAsState()
    val buttonInteraction = remember { MutableInteractionSource() }
    val buttonHovered by buttonInteraction.collectIsHoveredAsState()
    val buttonFocused by buttonInteraction.collectIsFocusedAsState()
    val showRestore = !isReadOnly && (rowHovered || buttonHovered || buttonFocused)
    val shape = RoundedCornerShape(InspectorTokens.Corner)
    val entryKey = remember(entry) { stableSuppressedEntryKey(entry) }
    val ruleTitle = remember(entry.rule) { humanInsightRuleTitle(entry.rule) }
    val targetText = remember(entry, document) { describeSuppressedTarget(entry, document) }
    val scopeLabel = humanSuppressScopeLabel(entry.scope)
    val metadataLine = buildString {
        append(scopeLabel)
        if (entry.scope != InsightsIgnoreScope.Deck) {
            append(" · ").append(targetText)
        }
        entry.note?.trim()?.takeIf { it.isNotEmpty() }?.let { note ->
            append(" · \u201C").append(note).append('\u201D')
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .hoverable(rowInteraction)
            .clip(shape)
            .background(if (rowHovered) accent.copy(alpha = 0.08f) else Color.Transparent)
            .padding(horizontal = horizontalPadding, vertical = 5.dp)
            .testTag("ciacola-suppressed-row-$entryKey"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            key = AllIconsKeys.General.ShowWarning,
            contentDescription = "Suppressed insight",
            modifier = Modifier.size(13.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = ruleTitle,
                style = inspectorBodyStyle(),
                color = colors.text.normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("ciacola-suppressed-title-$entryKey"),
            )
            Text(
                text = metadataLine,
                style = inspectorCaptionStyle(),
                color = inspectorSecondaryTextColor(isDark),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("ciacola-suppressed-detail-$entryKey"),
            )
        }
        Box(
            modifier = Modifier.widthIn(min = 62.dp).height(24.dp),
            contentAlignment = Alignment.CenterEnd,
        ) {
            if (!isReadOnly) {
                val restoreAlpha = if (showRestore) 1f else 0f
                val bg = if (buttonHovered) colors.borders.normal.copy(alpha = 0.25f) else Color.Transparent
                Box(
                    modifier = Modifier
                        .height(24.dp)
                        .clip(shape)
                        .background(bg, shape)
                        .border(1.dp, colors.borders.normal.copy(alpha = restoreAlpha), shape)
                        .accessibleFocusRing(buttonFocused, focusRingColor, cornerRadius = InspectorTokens.Corner)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(
                            interactionSource = buttonInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = onRestore,
                        )
                        .padding(horizontal = 8.dp)
                        .semantics { contentDescription = "Restore $ruleTitle ($scopeLabel)" }
                        .testTag("ciacola-suppressed-restore-$entryKey"),
                    contentAlignment = Alignment.Center,
                ) {
                    if (showRestore) {
                        Text(
                            text = "Restore",
                            style = inspectorBodyStyle(),
                            color = colors.text.normal,
                            maxLines = 1,
                        )
                    } else {
                        Spacer(Modifier.width(42.dp))
                    }
                }
            }
        }
    }
}

/**
 * Helper computing whether the modifier keys on a key event indicate Alt/Option-click.
 */
internal fun KeyEvent.isAltModifierOnly(): Boolean =
    isAltPressed && !isCtrlPressed && !isMetaPressed
