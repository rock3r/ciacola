package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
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
private val INSIGHTS_SETTINGS_SHEET_WIDTH_DP = 396.dp

private fun insightsSecondaryTextColor(isDark: Boolean): Color =
    if (isDark) Color(0xFFB4BCC8) else Color(0xFF475061)

private fun insightsErrorTextColor(isDark: Boolean): Color =
    if (isDark) Color(0xFFF28B82) else Color(0xFFC62828)

private fun insightsLinkTextColor(isDark: Boolean): Color =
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
 * 5. Separator + menu rows (`Show in Issues`, `Configure…`)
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
) {
    val globalColors = JewelTheme.globalColors
    var swallowEscapeKeyUp by remember { mutableStateOf(false) }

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

            Divider(
                orientation = Orientation.Horizontal,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp),
            )

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
    val shape = RoundedCornerShape(4.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(26.dp)
            .clip(shape)
            .border(1.dp, globalColors.borders.normal, shape)
            .selectableGroup()
            .testTag("ciacola-hector-level-control"),
    ) {
        InsightsLevel.entries.forEachIndexed { index, option ->
            val isSelected = option == selected
            val interaction = remember { MutableInteractionSource() }
            val focused by interaction.collectIsFocusedAsState()
            val hovered by interaction.collectIsHoveredAsState()
            val label = insightsLevelLabel(option)
            val bg = when {
                isSelected -> globalColors.outlines.focused.copy(alpha = 0.16f)
                hovered -> globalColors.borders.normal.copy(alpha = 0.30f)
                else -> Color.Transparent
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(bg)
                    .then(if (isSelected) Modifier.border(1.dp, globalColors.outlines.focused, shape) else Modifier)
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
            if (index < InsightsLevel.entries.lastIndex) {
                Box(Modifier.fillMaxHeight().width(1.dp).background(globalColors.borders.normal))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HectorCheckSplitButton(
    label: String,
    enabled: Boolean,
    onCheckDeck: () -> Unit,
    onCheckSlide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val splitStyle = JewelTheme.outlinedSplitButtonStyle
    val buttonColors = splitStyle.button.colors
    val buttonMetrics = splitStyle.button.metrics
    val focusRingColor = rememberAccessibleFocusRingColor()
    val cornerSize = buttonMetrics.cornerSize
    val fullShape = RoundedCornerShape(cornerSize)
    val leftShape = RoundedCornerShape(
        topStart = cornerSize,
        bottomStart = cornerSize,
        topEnd = ZeroCornerSize,
        bottomEnd = ZeroCornerSize,
    )
    val rightShape = RoundedCornerShape(
        topStart = ZeroCornerSize,
        bottomStart = ZeroCornerSize,
        topEnd = cornerSize,
        bottomEnd = cornerSize,
    )

    var menuExpanded by remember { mutableStateOf(false) }

    val primaryInteraction = remember { MutableInteractionSource() }
    val primaryFocused by primaryInteraction.collectIsFocusedAsState()
    val primaryHovered by primaryInteraction.collectIsHoveredAsState()
    val primaryPressed by primaryInteraction.collectIsPressedAsState()
    val primaryState = ButtonState.of(
        enabled = enabled,
        focused = primaryFocused,
        hovered = primaryHovered,
        pressed = primaryPressed,
    )

    val menuInteraction = remember { MutableInteractionSource() }
    val menuFocused by menuInteraction.collectIsFocusedAsState()
    val menuHovered by menuInteraction.collectIsHoveredAsState()
    val menuPressed by menuInteraction.collectIsPressedAsState()
    val menuState = ButtonState.of(
        enabled = enabled,
        focused = menuFocused,
        hovered = menuHovered || menuExpanded,
        pressed = menuPressed || menuExpanded,
    )

    val containerState = ButtonState.of(
        enabled = enabled,
        focused = false,
        hovered = primaryHovered || menuHovered || menuExpanded,
        pressed = primaryPressed || menuPressed || menuExpanded,
    )
    val outerBorder by buttonColors.borderFor(containerState)
    val primaryBg by buttonColors.backgroundFor(primaryState)
    val primaryTextColor by buttonColors.contentFor(primaryState)
    val menuBg by buttonColors.backgroundFor(menuState)
    val dividerColor = if (enabled) splitStyle.colors.dividerColor else splitStyle.colors.dividerDisabledColor

    Box(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(buttonMetrics.minSize.height.coerceAtLeast(28.dp))
                .border(buttonMetrics.borderWidth, outerBorder, fullShape)
                .clip(fullShape),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(leftShape)
                    .background(primaryBg)
                    .accessibleFocusRing(primaryFocused, focusRingColor, cornerRadius = 4.dp)
                    .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                    .clickable(
                        interactionSource = primaryInteraction,
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onCheckDeck,
                    )
                    .padding(horizontal = 10.dp)
                    .testTag("ciacola-hector-check-deck"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = JewelTheme.typography.regular,
                    color = primaryTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Box(
                modifier = Modifier
                    .width(splitStyle.metrics.dividerMetrics.thickness)
                    .fillMaxHeight()
                    .padding(vertical = splitStyle.metrics.dividerPadding)
                    .background(dividerColor),
            )

            Box(
                modifier = Modifier
                    .width(30.dp)
                    .fillMaxHeight()
                    .clip(rightShape)
                    .background(menuBg)
                    .accessibleFocusRing(menuFocused, focusRingColor, cornerRadius = 4.dp)
                    .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                    .clickable(
                        interactionSource = menuInteraction,
                        indication = null,
                        enabled = enabled,
                        role = Role.DropdownList,
                        onClick = { menuExpanded = !menuExpanded },
                    )
                    .semantics { contentDescription = "More check actions" }
                    .testTag("ciacola-hector-check-menu"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    key = AllIconsKeys.General.ChevronDown,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = if (enabled) splitStyle.colors.chevronColor else buttonColors.contentDisabled,
                )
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
            ) {
                selectableItem(
                    selected = false,
                    enabled = enabled,
                    onClick = {
                        menuExpanded = false
                        onCheckSlide()
                    },
                ) {
                    Text(
                        text = "Check this slide",
                        style = JewelTheme.typography.regular,
                        modifier = Modifier.testTag("ciacola-hector-check-slide"),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HectorPopupActionRow(
    label: String,
    testTag: String,
    onClick: () -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val focusRingColor = rememberAccessibleFocusRingColor()
    val shape = RoundedCornerShape(4.dp)
    val bg = if (hovered) globalColors.borders.normal.copy(alpha = 0.32f) else Color.Transparent

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp)
            .height(26.dp)
            .clip(shape)
            .background(bg, shape)
            .accessibleFocusRing(focused, focusRingColor, cornerRadius = 4.dp)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interaction,
                indication = null,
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
            color = globalColors.text.normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Right-aligned elevated Studio sheet hosting the single-column Jewel **Insights** Settings page
 * (`Configure…`), matching [StudioThemeSheet] elevation, borders, and `Esc` dismissal semantics.
 */
@Composable
fun StudioInsightsSettingsSheet(
    controller: StudioInsightsController,
    scope: CoroutineScope,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val globalColors = JewelTheme.globalColors
    val shape = RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp)
    Column(
        modifier = modifier
            .width(INSIGHTS_SETTINGS_SHEET_WIDTH_DP)
            .fillMaxHeight()
            .padding(top = 6.dp, bottom = 6.dp)
            .shadow(elevation = 14.dp, shape = shape)
            .background(globalColors.panelBackground, shape)
            .border(1.dp, globalColors.borders.normal, shape)
            .testTag("ciacola-insights-settings-sheet"),
    ) {
        PanelHeader(
            title = "Insights",
            subtitle = "Decision model & checks",
            closeTooltip = "Close Insights settings (Esc)",
            closeTestTag = "ciacola-insights-settings-close",
            onClose = onClose,
        )
        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
        InsightsSettingsPage(
            controller = controller,
            scope = scope,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
    }
}

/**
 * Single-column JetBrains Jewel Settings page for configuring Insights backend settings
 * (`Provider`, `Endpoint`, `Model`, `API key`), running `Test connection`, and inspecting the
 * collapsed `Advanced` section (`Samples`, `Clear verdict cache`, log reveal).
 */
@Composable
fun InsightsSettingsPage(
    controller: StudioInsightsController,
    scope: CoroutineScope = rememberCoroutineScope(),
    modifier: Modifier = Modifier,
) {
    val globalColors = JewelTheme.globalColors
    val config = controller.config
    val scroll = rememberScrollState()
    var advancedExpanded by remember { mutableStateOf(false) }

    val endpointState = rememberTextFieldState(config.endpoint)
    LaunchedEffect(config.endpoint) {
        if (endpointState.text.toString() != config.endpoint) {
            endpointState.setTextAndPlaceCursorAtEnd(config.endpoint)
        }
    }

    val modelState = rememberTextFieldState(config.model)
    LaunchedEffect(config.model) {
        if (modelState.text.toString() != config.model) {
            modelState.setTextAndPlaceCursorAtEnd(config.model)
        }
    }

    val apiKeyState = rememberTextFieldState(config.apiKey.orEmpty())
    LaunchedEffect(config.apiKey) {
        val target = config.apiKey.orEmpty()
        if (apiKeyState.text.toString() != target) {
            apiKeyState.setTextAndPlaceCursorAtEnd(target)
        }
    }

    val samplesState = rememberTextFieldState(config.samples.toString())
    LaunchedEffect(config.samples) {
        val target = config.samples.toString()
        if (samplesState.text.toString() != target) {
            samplesState.setTextAndPlaceCursorAtEnd(target)
        }
    }

    fun commitTextFields(): InsightsConfig {
        val nextSamples = samplesState.text.toString().trim().toIntOrNull()?.coerceIn(1, 16)
            ?: controller.config.samples
        val committed = controller.config.copy(
            endpoint = endpointState.text.toString(),
            model = modelState.text.toString(),
            apiKey = apiKeyState.text.toString().trim().takeIf { it.isNotEmpty() },
            samples = nextSamples,
        )
        controller.updateBackendSettings(
            endpoint = committed.endpoint,
            model = committed.model,
            apiKey = committed.apiKey,
            samples = committed.samples,
        )
        return controller.config
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(globalColors.panelBackground)
            .testTag("ciacola-insights-settings-page"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scroll)
                .padding(start = 16.dp, end = 22.dp, top = 14.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            controller.configLoadWarning?.let { warning ->
                Text(
                    text = warning,
                    style = JewelTheme.typography.small,
                    color = insightsErrorTextColor(JewelTheme.isDark),
                    modifier = Modifier.testTag("ciacola-insights-config-warning"),
                )
            }

            SettingsLabeledRow(label = "Provider") {
                Dropdown(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(28.dp)
                        .testTag("ciacola-insights-provider-dropdown"),
                    menuContent = {
                        for (kind in InsightsProviderKind.entries) {
                            selectableItem(
                                selected = config.provider == kind,
                                onClick = {
                                    commitTextFields()
                                    controller.selectProvider(kind)
                                },
                            ) {
                                Text(
                                    text = kind.displayName,
                                    style = JewelTheme.typography.regular,
                                    modifier = Modifier.testTag("ciacola-insights-provider-${kind.name.lowercase()}"),
                                )
                            }
                        }
                    },
                ) {
                    Text(
                        text = config.provider.displayName,
                        style = JewelTheme.typography.regular,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            SettingsLabeledRow(
                label = "Endpoint",
                helper = endpointHelperText(config.provider),
            ) {
                val isDark = JewelTheme.isDark
                TextField(
                    state = endpointState,
                    placeholder = {
                        Text(
                            text = endpointPlaceholderText(config.provider),
                            style = JewelTheme.typography.regular,
                            color = insightsSecondaryTextColor(isDark),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .trackAuthoringTextInputFocus()
                        .onFocusChanged { state ->
                            if (!state.isFocused) {
                                controller.updateEndpoint(endpointState.text.toString())
                            }
                        }
                        .testTag("ciacola-insights-endpoint-field"),
                )
            }

            SettingsLabeledRow(label = "Model") {
                val isDark = JewelTheme.isDark
                TextField(
                    state = modelState,
                    placeholder = {
                        Text(
                            text = config.provider.defaultModel.ifBlank { "clef-flash" },
                            style = JewelTheme.typography.regular,
                            color = insightsSecondaryTextColor(isDark),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .trackAuthoringTextInputFocus()
                        .onFocusChanged { state ->
                            if (!state.isFocused) {
                                controller.updateModel(modelState.text.toString())
                            }
                        }
                        .testTag("ciacola-insights-model-field"),
                )
            }

            SettingsLabeledRow(
                label = "API key",
                helper = apiKeyHelperText(config.provider),
            ) {
                val isDark = JewelTheme.isDark
                TextField(
                    state = apiKeyState,
                    placeholder = {
                        Text(
                            text = if (config.provider == InsightsProviderKind.Local) {
                                "Optional for local loopback servers"
                            } else {
                                "op://Vault/Item/key or env:API_KEY"
                            },
                            style = JewelTheme.typography.regular,
                            color = insightsSecondaryTextColor(isDark),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .trackAuthoringTextInputFocus()
                        .onFocusChanged { state ->
                            if (!state.isFocused) {
                                controller.updateApiKey(apiKeyState.text.toString())
                            }
                        }
                        .testTag("ciacola-insights-apikey-field"),
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val testing = controller.testConnectionState == InsightsTestConnectionState.Testing
                val isDark = JewelTheme.isDark
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CiacolaPrimaryButton(
                        text = if (testing) "Testing…" else "Test connection",
                        enabled = !testing,
                        onClick = {
                            val committed = commitTextFields()
                            controller.testConnection(scope, overrideConfig = committed)
                        },
                        modifier = Modifier.testTag("ciacola-insights-test-connection"),
                    )
                }
                when (val testState = controller.testConnectionState) {
                    InsightsTestConnectionState.Idle -> Unit
                    InsightsTestConnectionState.Testing -> {
                        Text(
                            text = "Checking connectivity and calibration…",
                            style = JewelTheme.typography.small,
                            color = insightsSecondaryTextColor(isDark),
                            modifier = Modifier.testTag("ciacola-insights-test-status"),
                        )
                    }
                    is InsightsTestConnectionState.Success -> {
                        Text(
                            text = testState.message,
                            style = JewelTheme.typography.small,
                            color = globalColors.text.normal,
                            modifier = Modifier.testTag("ciacola-insights-test-status"),
                        )
                    }
                    is InsightsTestConnectionState.Error -> {
                        Text(
                            text = testState.message,
                            style = JewelTheme.typography.small,
                            color = insightsErrorTextColor(isDark),
                            modifier = Modifier.testTag("ciacola-insights-test-status"),
                        )
                    }
                }
            }

            Divider(Orientation.Horizontal, Modifier.fillMaxWidth())

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val disclosureInteraction = remember { MutableInteractionSource() }
                val disclosureFocused by disclosureInteraction.collectIsFocusedAsState()
                val disclosureHovered by disclosureInteraction.collectIsHoveredAsState()
                val focusRingColor = rememberAccessibleFocusRingColor()
                val rowBg = if (disclosureHovered) globalColors.borders.normal.copy(alpha = 0.25f) else Color.Transparent

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(26.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(rowBg)
                        .accessibleFocusRing(disclosureFocused, focusRingColor, cornerRadius = 4.dp)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(
                            interactionSource = disclosureInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = {
                                advancedExpanded = !advancedExpanded
                                if (advancedExpanded) controller.refreshCacheCount()
                            },
                        )
                        .semantics {
                            stateDescription = if (advancedExpanded) "Expanded" else "Collapsed"
                        }
                        .padding(horizontal = 4.dp)
                        .testTag("ciacola-insights-advanced-toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        key = if (advancedExpanded) AllIconsKeys.General.ChevronDown else AllIconsKeys.General.ChevronRight,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Advanced",
                        style = JewelTheme.typography.regular.copy(fontWeight = FontWeight.Medium),
                        color = globalColors.text.normal,
                    )
                }

                if (advancedExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, top = 2.dp)
                            .testTag("ciacola-insights-advanced-body"),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        SettingsLabeledRow(
                            label = "Samples",
                            helper = "Number of decisions averaged per check (1–16).",
                        ) {
                            TextField(
                                state = samplesState,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier
                                    .width(88.dp)
                                    .trackAuthoringTextInputFocus()
                                    .onFocusChanged { state ->
                                        if (!state.isFocused) {
                                            val parsed = samplesState.text.toString().trim().toIntOrNull()
                                            if (parsed != null) {
                                                val clamped = parsed.coerceIn(1, 16)
                                                controller.updateSamples(clamped)
                                                samplesState.setTextAndPlaceCursorAtEnd(clamped.toString())
                                            } else {
                                                samplesState.setTextAndPlaceCursorAtEnd(controller.config.samples.toString())
                                            }
                                        }
                                    }
                                    .testTag("ciacola-insights-samples-field"),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = { controller.clearVerdictCache() },
                                modifier = Modifier.testTag("ciacola-insights-clear-cache"),
                            ) {
                                Text("Clear verdict cache", style = JewelTheme.typography.regular)
                            }
                            OutlinedButton(
                                onClick = { controller.showLogsInFileManager() },
                                modifier = Modifier.testTag("ciacola-insights-show-logs"),
                            ) {
                                Text(showLogsButtonLabel(), style = JewelTheme.typography.regular)
                            }
                        }

                        controller.cacheClearFeedback?.let { msg ->
                            Text(
                                text = msg,
                                style = JewelTheme.typography.small,
                                color = insightsSecondaryTextColor(JewelTheme.isDark),
                                modifier = Modifier.testTag("ciacola-insights-cache-feedback"),
                            )
                        }

                        controller.logOpenFeedback?.let { msg ->
                            Text(
                                text = msg,
                                style = JewelTheme.typography.small,
                                color = insightsSecondaryTextColor(JewelTheme.isDark),
                                modifier = Modifier.testTag("ciacola-insights-logs-feedback"),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
        }
        VerticalScrollbar(
            scrollState = scroll,
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
        )
    }
}

@Composable
private fun SettingsLabeledRow(
    label: String,
    helper: String? = null,
    control: @Composable () -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val isDark = JewelTheme.isDark
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = JewelTheme.typography.regular.copy(fontWeight = FontWeight.Medium),
            color = globalColors.text.normal,
        )
        control()
        if (helper != null) {
            Text(
                text = helper,
                style = JewelTheme.typography.small,
                color = insightsSecondaryTextColor(isDark),
            )
        }
    }
}

private fun endpointHelperText(provider: InsightsProviderKind): String = when (provider) {
    InsightsProviderKind.Local -> "Local loopback server (clef-flash, Ollama, MLX)."
    InsightsProviderKind.TypeSafeJev -> "TypeSafe Jev /v1/systemone endpoint."
    InsightsProviderKind.CloudflareWorkersAi -> "Cloudflare Workers AI run URL (with account ID)."
    InsightsProviderKind.Custom -> "Base URL or full /v1/systemone endpoint."
}

private fun endpointPlaceholderText(provider: InsightsProviderKind): String = when (provider) {
    InsightsProviderKind.Local -> "http://localhost:11434/v1/systemone"
    InsightsProviderKind.TypeSafeJev -> "https://api.typesafe.ai/v1/systemone"
    InsightsProviderKind.CloudflareWorkersAi -> "https://api.cloudflare.com/client/v4/accounts/<id>/ai/run"
    InsightsProviderKind.Custom -> "https://host.example/v1/systemone"
}

private fun apiKeyHelperText(provider: InsightsProviderKind): String = when (provider) {
    InsightsProviderKind.Local -> "Leave blank for keyless localhost, or enter op://, env:VAR, file path, or !cmd."
    else -> "Stored as a reference (op://, file path, env:VAR, or !cmd) or literal token in insights.json."
}
