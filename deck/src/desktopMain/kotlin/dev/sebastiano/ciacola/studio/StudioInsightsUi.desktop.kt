package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.ui.studioLinkTextColor
import dev.sebastiano.ciacola.ui.studioErrorTextColor
import dev.sebastiano.ciacola.ui.studioSecondaryTextColor
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.inspector.insights.VisualCritiqueRunState
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.OutlinedSplitButton
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.SegmentedControl
import org.jetbrains.jewel.ui.component.SegmentedControlButtonData
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.icons.AllIconsKeys

private val HECTOR_POPUP_WIDTH_DP = 240.dp
internal val INSIGHTS_SETTINGS_SHEET_WIDTH_DP = 396.dp

internal fun insightsSecondaryTextColor(isDark: Boolean): Color = studioSecondaryTextColor(isDark)

internal fun insightsErrorTextColor(isDark: Boolean): Color = studioErrorTextColor(isDark)

internal fun insightsLinkTextColor(isDark: Boolean): Color = studioLinkTextColor(isDark)

/** Maps [InsightsLevel] to its neutral IntelliJ Hector status icon. */
fun hectorIconFor(level: InsightsLevel): IconKey = when (level) {
    InsightsLevel.Off -> AllIconsKeys.Ide.HectorOff
    InsightsLevel.Structure -> AllIconsKeys.Ide.HectorSyntax
    InsightsLevel.All -> AllIconsKeys.Ide.HectorOn
}

/** Human-readable label for each [InsightsLevel] stop in Hector chrome. */
fun insightsLevelLabel(level: InsightsLevel): String = when (level) {
    InsightsLevel.Off -> "Off"
    InsightsLevel.Structure -> "Structure"
    InsightsLevel.All -> "All"
}

/**
 * Icon-only Hector App Bar button beside [IssuesBadgeButton] opening the compact Insights popup.
 * Neutral Jewel styling throughout; returns focus to the stage only when dismissing with pointer
 * or triggering immediate stage actions, preserving keyboard focus when opened via keyboard.
 */
@Composable
internal fun HectorAppBarButton(
    model: StudioAppBarModel,
    actions: StudioAppBarActions,
    onRestoreStageFocus: () -> Unit,
) {
    var popupExpanded by remember { mutableStateOf(false) }
    val level = model.insightsLevel
    val icon = hectorIconFor(level)
    val levelName = insightsLevelLabel(level)
    val tooltip = "Insights ($levelName)"

    Box {
        AppBarButton(
            icon = icon,
            label = null,
            tooltip = tooltip,
            toggled = popupExpanded,
            showTooltip = !popupExpanded,
            testTag = "ciacola-app-bar-hector",
            onRestoreStageFocus = {},
            onClick = { popupExpanded = !popupExpanded },
        )
        if (popupExpanded) {
            HectorInsightsPopup(
                level = level,
                modelConfigured = model.insightsModelConfigured,
                isChecking = model.isCheckingInsights,
                copyInsightsError = model.copyInsightsError,
                onSelectLevel = { chosen ->
                    actions.onSelectInsightsLevel?.invoke(chosen)
                },
                onCheckDeck = {
                    popupExpanded = false
                    actions.onCheckDeckInsights?.invoke()
                    onRestoreStageFocus()
                },
                onCheckSlide = {
                    popupExpanded = false
                    actions.onCheckSlideInsights?.invoke()
                    onRestoreStageFocus()
                },
                onShowInIssues = {
                    popupExpanded = false
                    actions.onShowInsightsInIssues?.invoke()
                },
                onConfigure = {
                    popupExpanded = false
                    actions.onOpenInsightsSettings?.invoke()
                },
                onDismiss = { fromEscape ->
                    popupExpanded = false
                    if (fromEscape) onRestoreStageFocus()
                },
                visualCritiqueState = model.visualCritiqueState,
                visualCritiqueAvailable = model.visualCritiqueAvailable,
                onStartVisualCritique = { actions.onStartVisualCritique?.invoke() },
                onCancelVisualCritique = { actions.onCancelVisualCritique?.invoke() },
                trendSummary = model.insightsTrendSummary,
                styleGuidePicker = model.styleGuidePicker,
                styleGuideActions = actions.styleGuideActions?.let { picker ->
                    StyleGuidePickerActions(
                        onSelect = picker.onSelect,
                        onImport = {
                            popupExpanded = false
                            picker.onImport()
                        },
                        onCreate = picker.onCreate,
                        onShown = picker.onShown,
                    )
                },
            )
        }
    }
}

/**
 * Compact (~240 dp) IntelliJ-style Hector popup, built only from stock Jewel controls:
 * 1. Header (`Insights` + active Hector icon)
 * 2. Jewel [SegmentedControl] for the level (`Off` | `Structure` | `All`); ←/→ change it
 * 3. Quiet inline row (`No model configured` + `Configure…` link) ONLY when `All` + unconfigured,
 *    or a concise plain-English error row when the latest copy check failed
 * 4. Jewel [OutlinedSplitButton] at its natural size: `Check Deck`, chevron → `Check This Slide`
 * 5. Separator, then at `All` the style guide picker the visual critique checks against
 * 6. Jewel [Link] actions (`Visual critique…` with its progress/cancel line, `Show in Issues`,
 *    `Configure…`). A disabled `Visual critique…` explains why in a Jewel [Tooltip].
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun HectorInsightsPopup(
    level: InsightsLevel,
    modelConfigured: Boolean,
    isChecking: Boolean = false,
    copyInsightsError: String? = null,
    onSelectLevel: (InsightsLevel) -> Unit,
    onCheckDeck: () -> Unit,
    onCheckSlide: () -> Unit,
    onShowInIssues: () -> Unit,
    onConfigure: () -> Unit,
    onDismiss: (fromEscape: Boolean) -> Unit,
    visualCritiqueState: VisualCritiqueRunState = VisualCritiqueRunState.Idle,
    visualCritiqueAvailable: Boolean = false,
    onStartVisualCritique: () -> Unit = {},
    onCancelVisualCritique: () -> Unit = {},
    trendSummary: String? = null,
    styleGuidePicker: StyleGuidePickerModel? = null,
    styleGuideActions: StyleGuidePickerActions? = null,
) {
    val textColors = JewelTheme.globalColors.text
    val escapeLatch = remember { EscapeHoldLatch() }
    // Pull keyboard focus into the popup as it opens (pointer or keyboard), so its Esc handler
    // and Tab traversal work before anything inside has been clicked.
    val popupFocusRequester = remember { FocusRequester() }
    LaunchedEffect(popupFocusRequester) {
        withFrameNanos {}
        if (runCatching { popupFocusRequester.requestFocus() }.isFailure) {
            withFrameNanos {}
            runCatching { popupFocusRequester.requestFocus() }
        }
    }

    PopupContainer(
        onDismissRequest = { onDismiss(false) },
        horizontalAlignment = Alignment.End,
        popupProperties = PopupProperties(
            focusable = true,
            dismissOnBackPress = false,
            dismissOnClickOutside = true,
        ),
        modifier = Modifier
            .width(HECTOR_POPUP_WIDTH_DP)
            // Esc dismisses the popup. Left by hand: the popup hands Esc to this callback and swallows it
            // before its content (and the content's shortcut root) sees it.
            .onPreviewKeyEvent { ev ->
                if (ev.key != Key.Escape) return@onPreviewKeyEvent false
                if (escapeLatch.isHeldRepeat(ev)) return@onPreviewKeyEvent true
                if (ev.type == KeyEventType.KeyDown) {
                    // Dismiss on the key-up, so a held Esc does not go on to the Story window (#513).
                    escapeLatch.latch(onRelease = { onDismiss(true) })
                    return@onPreviewKeyEvent true
                }
                false
            }
            .focusRequester(popupFocusRequester)
            .focusable()
            .testTag("ciacola-hector-popup"),
    ) {
        // Every child owns its own HECTOR_POPUP_INSET horizontal inset (the style guide picker and
        // the visual critique status line already do), and this column owns every vertical gap.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = HECTOR_POPUP_INSET),
            verticalArrangement = Arrangement.spacedBy(HECTOR_POPUP_GAP),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = HECTOR_POPUP_INSET),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(text = "Insights", fontWeight = FontWeight.SemiBold)
                Icon(
                    key = hectorIconFor(level),
                    contentDescription = "Insights level: ${insightsLevelLabel(level)}",
                    modifier = Modifier
                        .size(16.dp)
                        .testTag("ciacola-hector-popup-icon"),
                )
            }

            HectorLevelSegmentedControl(
                selected = level,
                onSelect = onSelectLevel,
                modifier = Modifier.padding(horizontal = HECTOR_POPUP_INSET),
            )

            if (level == InsightsLevel.All && !modelConfigured) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = HECTOR_POPUP_INSET)
                        .testTag("ciacola-hector-no-model-row"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(HECTOR_POPUP_GAP),
                ) {
                    Text(
                        text = "No model configured",
                        color = textColors.info,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Link(
                        text = "Configure…",
                        onClick = onConfigure,
                        modifier = Modifier.testTag("ciacola-hector-inline-configure"),
                    )
                }
            } else if (level == InsightsLevel.All && copyInsightsError != null && !isChecking) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = HECTOR_POPUP_INSET)
                        .testTag("ciacola-hector-copy-error-row"),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = copyInsightsError,
                        color = textColors.error,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Link(
                        text = "Configure…",
                        onClick = onConfigure,
                        modifier = Modifier.testTag("ciacola-hector-error-configure"),
                    )
                }
            }

            HectorCheckSplitButton(
                label = if (isChecking) "Checking Deck…" else "Check Deck",
                enabled = !isChecking,
                onCheckDeck = onCheckDeck,
                onCheckSlide = onCheckSlide,
                modifier = Modifier.padding(horizontal = HECTOR_POPUP_INSET),
            )

            if (trendSummary != null && !isChecking) {
                Text(
                    text = trendSummary,
                    color = textColors.info,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = HECTOR_POPUP_INSET)
                        .testTag("ciacola-hector-trend"),
                )
            }

            Divider(
                orientation = Orientation.Horizontal,
                modifier = Modifier.fillMaxWidth(),
            )

            if (level == InsightsLevel.All && styleGuidePicker != null && styleGuideActions != null) {
                HectorStyleGuidePicker(model = styleGuidePicker, actions = styleGuideActions)
            }

            Column(verticalArrangement = Arrangement.spacedBy(HECTOR_POPUP_GAP)) {
                val critiqueDisabledReason = visualCritiqueDisabledReason(
                    level = level,
                    modelConfigured = modelConfigured,
                    available = visualCritiqueAvailable,
                    running = visualCritiqueState.isActive(),
                )
                Tooltip(
                    tooltip = { Text(critiqueDisabledReason.orEmpty()) },
                    enabled = critiqueDisabledReason != null,
                ) {
                    Column(
                        modifier = Modifier.testTag("ciacola-hector-visual-critique-area"),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        HectorVisualCritiqueSection(
                            state = visualCritiqueState,
                            available = visualCritiqueAvailable,
                            onStart = onStartVisualCritique,
                            onCancel = onCancelVisualCritique,
                        )
                    }
                }
                HectorPopupActionRow(
                    label = "Show in Issues",
                    testTag = "ciacola-hector-show-issues",
                    onClick = onShowInIssues,
                )
                HectorPopupActionRow(
                    label = "Configure…",
                    testTag = "ciacola-hector-configure",
                    onClick = onConfigure,
                )
            }
        }
    }
}

/** Horizontal inset of every popup child, and the popup's top and bottom padding. */
private val HECTOR_POPUP_INSET = 10.dp

/** The one vertical gap between popup sections. */
private val HECTOR_POPUP_GAP = 8.dp

/**
 * Why `Visual critique…` is disabled, for its tooltip, or `null` when it can run. The order matches
 * what the user has to deal with first: a running critique, then the level, then the model.
 */
internal fun visualCritiqueDisabledReason(
    level: InsightsLevel,
    modelConfigured: Boolean,
    available: Boolean,
    running: Boolean,
): String? = when {
    running -> "A visual critique is already running"
    available -> null
    level != InsightsLevel.All -> "Set Insights to All to run a visual critique"
    !modelConfigured -> "Configure a model to run a visual critique"
    else -> "Visual critique is not available right now"
}

/**
 * Jewel's stock [SegmentedControl] for the three Hector levels. The control is one focus stop;
 * ←/→ move the selection, as in IntelliJ.
 */
@Composable
private fun HectorLevelSegmentedControl(
    selected: InsightsLevel,
    onSelect: (InsightsLevel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val buttons = InsightsLevel.entries.map { option ->
        SegmentedControlButtonData(
            selected = option == selected,
            content = {
                Text(
                    text = insightsLevelLabel(option),
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.testTag("ciacola-hector-level-${option.name.lowercase()}"),
                )
            },
            onSelect = { onSelect(option) },
        )
    }
    SegmentedControl(
        buttons = buttons,
        modifier = modifier
            .semantics { contentDescription = "Insights level" }
            .testTag("ciacola-hector-level-control"),
    )
}

/**
 * Jewel's stock [OutlinedSplitButton] at its natural size. The main part runs the default action,
 * `Check Deck`; the chevron (or ↓ while the button has focus) opens a menu with `Check This Slide`.
 */
@Composable
private fun HectorCheckSplitButton(
    label: String,
    enabled: Boolean,
    onCheckDeck: () -> Unit,
    onCheckSlide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedSplitButton(
        onClick = onCheckDeck,
        secondaryOnClick = {},
        enabled = enabled,
        modifier = modifier.testTag("ciacola-hector-check-deck"),
        content = { Text(text = label, maxLines = 1) },
        menuContent = {
            selectableItem(
                selected = false,
                enabled = enabled,
                onClick = onCheckSlide,
            ) {
                Text(
                    text = "Check This Slide",
                    modifier = Modifier.testTag("ciacola-hector-check-slide"),
                )
            }
        },
    )
}

/**
 * One Hector popup action as a Jewel [Link]: link-coloured when enabled, with hover underline,
 * keyboard focus halo and Enter activation, and Jewel's disabled text colour when disabled.
 */
@Composable
internal fun HectorPopupActionRow(
    label: String,
    testTag: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HECTOR_POPUP_INSET),
        contentAlignment = Alignment.CenterStart,
    ) {
        Link(
            text = label,
            onClick = onClick,
            enabled = enabled,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag(testTag),
        )
    }
}
