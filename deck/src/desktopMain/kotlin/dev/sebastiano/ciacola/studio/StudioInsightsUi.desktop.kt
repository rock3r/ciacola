package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.inspector.insights.InsightsConfig
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.inspector.insights.InsightsProviderKind
import dev.sebastiano.ciacola.inspector.insights.InsightsTestConnectionState
import dev.sebastiano.ciacola.inspector.insights.StudioInsightsController
import dev.sebastiano.ciacola.inspector.insights.VisualCritiqueRunState
import dev.sebastiano.ciacola.inspector.insights.showLogsButtonLabel
import dev.sebastiano.ciacola.ui.CiacolaPrimaryButton
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.ButtonState
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Dropdown
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.OutlinedSplitButton
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.component.VerticalScrollbar
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.theme.outlinedSplitButtonStyle
import org.jetbrains.jewel.ui.typography

private val HECTOR_POPUP_WIDTH_DP = 240.dp
internal val INSIGHTS_SETTINGS_SHEET_WIDTH_DP = 396.dp

internal fun insightsSecondaryTextColor(isDark: Boolean): Color =
    if (isDark) Color(0xFFB4BCC8) else Color(0xFF475061)

internal fun insightsErrorTextColor(isDark: Boolean): Color =
    if (isDark) Color(0xFFF28B82) else Color(0xFFC62828)

internal fun insightsLinkTextColor(isDark: Boolean): Color =
    if (isDark) Color(0xFF7CB4FF) else Color(0xFF1D4ED8)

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
 * Compact (~240 dp) IntelliJ-style Hector popup:
 * 1. Header (`Insights` + active Hector icon)
 * 2. 3-stop level selector (`Off` | `Structure` | `All`)
 * 3. Quiet inline row (`No model configured` + `Configure…` link) ONLY when `All` + unconfigured,
 *    or a concise plain-English error row when the latest copy check failed
 * 4. Split action button (`Check deck` `▾` → `Check this slide`)
 * 5. Separator, then at `All` the style guide picker the visual critique checks against
 * 6. Menu rows (`Visual critique…` with its progress/cancel line, `Show in Issues`, `Configure…`)
 */
@OptIn(ExperimentalComposeUiApi::class)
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
    val globalColors = JewelTheme.globalColors
    var swallowEscapeKeyUp by remember { mutableStateOf(false) }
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
                if (ev.type == KeyEventType.KeyUp && swallowEscapeKeyUp) {
                    swallowEscapeKeyUp = false
                    return@onPreviewKeyEvent true
                }
                if (ev.type == KeyEventType.KeyDown) {
                    swallowEscapeKeyUp = true
                    onDismiss(true)
                    return@onPreviewKeyEvent true
                }
                false
            }
            .focusRequester(popupFocusRequester)
            .focusable()
            .testTag("ciacola-hector-popup"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Insights",
                    style = JewelTheme.typography.regular.copy(fontWeight = FontWeight.SemiBold),
                    color = globalColors.text.normal,
                )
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
                modifier = Modifier.padding(horizontal = 10.dp),
            )

            if (level == InsightsLevel.All && !modelConfigured) {
                val isDark = JewelTheme.isDark
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        .testTag("ciacola-hector-no-model-row"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "No model configured",
                        style = JewelTheme.typography.small,
                        color = insightsSecondaryTextColor(isDark),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Link(
                        text = "Configure…",
                        onClick = onConfigure,
                        textStyle = JewelTheme.typography.small.copy(color = insightsLinkTextColor(isDark)),
                        modifier = Modifier.testTag("ciacola-hector-inline-configure"),
                    )
                }
            } else if (level == InsightsLevel.All && copyInsightsError != null && !isChecking) {
                val isDark = JewelTheme.isDark
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        .testTag("ciacola-hector-copy-error-row"),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = copyInsightsError,
                        style = JewelTheme.typography.small,
                        color = insightsErrorTextColor(isDark),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Link(
                        text = "Configure…",
                        onClick = onConfigure,
                        textStyle = JewelTheme.typography.small.copy(color = insightsLinkTextColor(isDark)),
                        modifier = Modifier.testTag("ciacola-hector-error-configure"),
                    )
                }
            }

            HectorCheckSplitButton(
                label = if (isChecking) "Checking deck…" else "Check deck",
                enabled = !isChecking,
                onCheckDeck = onCheckDeck,
                onCheckSlide = onCheckSlide,
                modifier = Modifier.padding(horizontal = 10.dp),
            )

            if (trendSummary != null && !isChecking) {
                Text(
                    text = trendSummary,
                    style = JewelTheme.typography.small,
                    color = insightsSecondaryTextColor(JewelTheme.isDark),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        .testTag("ciacola-hector-trend"),
                )
            }

            Divider(
                orientation = Orientation.Horizontal,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp),
            )

            if (level == InsightsLevel.All && styleGuidePicker != null && styleGuideActions != null) {
                HectorStyleGuidePicker(model = styleGuidePicker, actions = styleGuideActions)
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                HectorVisualCritiqueSection(
                    state = visualCritiqueState,
                    available = visualCritiqueAvailable,
                    onStart = onStartVisualCritique,
                    onCancel = onCancelVisualCritique,
                )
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

@Composable
private fun HectorLevelSegmentedControl(
    selected: InsightsLevel,
    onSelect: (InsightsLevel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val globalColors = JewelTheme.globalColors
    val isDark = JewelTheme.isDark
    val focusRingColor = rememberAccessibleFocusRingColor()
    val outerShape = RoundedCornerShape(6.dp)
    val segmentShape = RoundedCornerShape(4.dp)
    // Match StudioModeSegmentedControl: 2 dp outer padding gives focus halos breathing room,
    // and 2 dp inner inset prevents the outer border from clipping the selected segment's stroke.
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .height(28.dp)
            .border(1.dp, globalColors.borders.normal, outerShape)
            .padding(2.dp)
            .selectableGroup()
            .testTag("ciacola-hector-level-control"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        InsightsLevel.entries.forEach { option ->
            val isSelected = option == selected
            val interaction = remember { MutableInteractionSource() }
            val focused by interaction.collectIsFocusedAsState()
            val hovered by interaction.collectIsHoveredAsState()
            val label = insightsLevelLabel(option)
            val bg = when {
                isSelected -> globalColors.outlines.focused.copy(alpha = 0.18f)
                hovered -> globalColors.borders.normal.copy(alpha = 0.30f)
                else -> Color.Transparent
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(bg, segmentShape)
                    .then(
                        if (isSelected) {
                            Modifier.border(1.dp, globalColors.outlines.focused.copy(alpha = 0.7f), segmentShape)
                        } else {
                            Modifier
                        },
                    )
                    .accessibleFocusRing(focused, focusRingColor, cornerRadius = 4.dp)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.RadioButton,
                        onClick = { onSelect(option) },
                    )
                    .semantics {
                        this.selected = isSelected
                        contentDescription = "Insights level: $label"
                    }
                    .testTag("ciacola-hector-level-${option.name.lowercase()}"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = JewelTheme.typography.small.copy(
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = if (isSelected) globalColors.text.normal else insightsSecondaryTextColor(isDark),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun HectorCheckSplitButton(
    label: String,
    enabled: Boolean,
    onCheckDeck: () -> Unit,
    onCheckSlide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Use Jewel's real OutlinedSplitButton with vertical breathing room so its native focus halo
    // and split divider render completely unclipped.
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
    ) {
        OutlinedSplitButton(
            onClick = onCheckDeck,
            secondaryOnClick = {},
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ciacola-hector-check-deck"),
            content = {
                Text(
                    text = label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            menuContent = {
                selectableItem(
                    selected = false,
                    enabled = enabled,
                    onClick = onCheckSlide,
                ) {
                    Text(
                        text = "Check this slide",
                        modifier = Modifier.testTag("ciacola-hector-check-slide"),
                    )
                }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HectorPopupActionRow(
    label: String,
    testTag: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val globalColors = JewelTheme.globalColors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val focusRingColor = rememberAccessibleFocusRingColor()
    val shape = RoundedCornerShape(4.dp)
    val bg = if (hovered && enabled) globalColors.borders.normal.copy(alpha = 0.32f) else Color.Transparent

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp)
            .height(26.dp)
            .clip(shape)
            .background(bg, shape)
            .accessibleFocusRing(focused, focusRingColor, cornerRadius = 4.dp)
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 6.dp)
            .testTag(testTag),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = label,
            style = JewelTheme.typography.regular,
            color = if (enabled) globalColors.text.normal else globalColors.text.disabled,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
