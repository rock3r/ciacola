package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.studioLinkTextColor
import dev.sebastiano.ciacola.ui.studioErrorTextColor
import dev.sebastiano.ciacola.ui.studioSecondaryTextColor
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.inspector.insights.InsightsLevel
import dev.sebastiano.ciacola.inspector.insights.VisualCritiqueRunState
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import kotlin.math.roundToInt
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.IconActionButton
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
 * The App Bar's one Issues entry (#190): the [IssuesBadgeButton], then a Jewel [IconActionButton]
 * chevron that opens the Insights options popup (level, Check Deck / Check This Slide, visual
 * critique, style guide and Configure…). There is no separate Hector button.
 *
 * Before the deck has been checked, a click on the badge checks the deck and opens the Issues dock.
 * After that, it shows or hides the dock, as `F8` does.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun IssuesAppBarEntry(
    model: StudioAppBarModel,
    actions: StudioAppBarActions,
    compact: Boolean,
    onRestoreStageFocus: () -> Unit,
    /**
     * Where the badge takes its counts from. The App Bar passes the model it showed when one of its
     * popups opened, so a check that finishes meanwhile does not change the entry's width.
     */
    badgeModel: StudioAppBarModel = model,
    labelled: Boolean = true,
    visible: Boolean = true,
    /**
     * Whether the Insights options popup is open. The App Bar passes one state to both forms of the
     * entry and shows the popup itself with [InsightsOptionsPopupHost], anchored through [anchor].
     */
    popupState: MutableState<Boolean>,
    anchor: InsightsOptionsAnchor,
) {
    var popupExpanded by popupState
    val level = model.insightsLevel
    // A deck with nothing to show has nothing to check: the badge and its options are disabled.
    val disabledReason = model.noUsableDeck.unavailableReason(StudioActions.Issues)
    LaunchedEffect(disabledReason) { if (disabledReason != null) popupExpanded = false }
    Row(
        modifier = Modifier.testTag(if (visible) "ciacola-app-bar-issues-entry" else ""),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val badgeLevel = badgeModel.insightsLevel
        IssuesBadgeButton(
            errorCount = badgeModel.errorCount,
            warningCount = badgeModel.warningCount,
            insightCount = if (badgeModel.issuesAudited && badgeLevel != InsightsLevel.Off) badgeModel.insightCount else null,
            audited = badgeModel.issuesAudited,
            copyInsightsError = if (badgeLevel == InsightsLevel.All) badgeModel.copyInsightsError else null,
            toggled = model.issuesOpen,
            compact = compact,
            labelled = labelled,
            tagged = visible,
            item = AppBarItem.Issues,
            disabledReason = disabledReason,
            onRestoreStageFocus = onRestoreStageFocus,
            onClick = { issuesBadgeClick(model, actions) },
        )
        val roving = LocalAppBarRoving.current
        // The App Bar composes this entry twice (with and without labels) and places one: only the
        // placed one opens the popup.
        AppBarOpenRequests(AppBarItem.InsightsOptions) { if (visible) popupExpanded = true }
        val description = "Insights options"
        IconActionButton(
            key = AllIconsKeys.General.ChevronDown,
            contentDescription = description,
            enabled = disabledReason == null,
            focusable = appBarItemFocusable(AppBarItem.InsightsOptions),
            onClick = {
                roving?.highlight(AppBarItem.InsightsOptions)
                popupExpanded = !popupExpanded
            },
            modifier = Modifier
                .appBarItem(AppBarItem.InsightsOptions)
                .then(
                    if (visible) {
                        Modifier
                            .onPlaced { anchor.setChevron(labelled, it) }
                            .onGloballyPositioned { anchor.chevronPositioned(labelled, it) }
                    } else {
                        Modifier
                    },
                )
                .testTag(if (visible) "ciacola-app-bar-insights-menu" else "")
                .clipDisabledFilter(),
            tooltip = { ShortcutTooltipContent(description, shortcut = null, detail = disabledReason ?: "Insights level: ${insightsLevelLabel(level)}") },
        )
    }
}

/**
 * Where the Insights options chevron sits in the App Bar. Each form of the Issues entry has its own
 * chevron, which writes its place here once the App Bar has placed it; the App Bar's own box writes
 * [bar].
 */
internal class InsightsOptionsAnchor {
    var bar: LayoutCoordinates? = null
    private var labelledChevron by mutableStateOf<LayoutCoordinates?>(null)
    private var iconOnlyChevron by mutableStateOf<LayoutCoordinates?>(null)

    fun setChevron(labelled: Boolean, coordinates: LayoutCoordinates) {
        if (labelled) labelledChevron = coordinates else iconOnlyChevron = coordinates
    }

    /** Where each form's chevron sat in the bar when it was last positioned. */
    private val lastChevron = arrayOfNulls<Rect>(2)
    private var chevronMoves by mutableIntStateOf(0)

    /**
     * Called when a chevron is positioned. If the App Bar ever has to choose its layout again while
     * the popup is open (see [AppBarLayoutHold]), the chevron can move with no change of the bar's
     * width. A move is counted, so the popup is placed again under the chevron.
     */
    fun chevronPositioned(labelled: Boolean, coordinates: LayoutCoordinates) {
        val bar = bar?.takeIf { it.isAttached } ?: return
        if (!coordinates.isAttached) return
        val now = bar.localBoundingBoxOf(coordinates, clipBounds = false)
        val index = if (labelled) 1 else 0
        if (now != lastChevron[index]) {
            lastChevron[index] = now
            chevronMoves++
        }
    }

    /** Read in placement, so the popup is placed again when the chevron moves. */
    fun observeMoves(): Int = chevronMoves

    /** The chevron's size in the form the App Bar shows, or `null` before that form was placed. */
    fun chevronSize(labelled: Boolean): IntSize? = chevron(labelled)?.size

    /**
     * The bounds of the chevron of the form the App Bar shows, in the App Bar's space, or `null`
     * before that form was placed. Read in placement, after the App Bar's row has placed it.
     */
    fun chevronInBar(labelled: Boolean): Rect? {
        val bar = bar?.takeIf { it.isAttached } ?: return null
        val chevron = chevron(labelled) ?: return null
        return bar.localBoundingBoxOf(chevron, clipBounds = false)
    }

    private fun chevron(labelled: Boolean): LayoutCoordinates? =
        (if (labelled) labelledChevron else iconOnlyChevron)?.takeIf { it.isAttached }
}

/**
 * Shows the Insights options popup under the Issues entry's chevron while [popupState] is on.
 *
 * The App Bar composes the Issues entry in two forms and places one. The popup lives here, once, so
 * it is not closed and opened again when a window resize changes which form shows. While the popup
 * is open it holds the App Bar's layout ([HoldAppBarLayout]), so a background deck check does not
 * move the chevron; a window resize can, and the popup then moves with the chevron.
 *
 * Call it in the App Bar's root box, which [InsightsOptionsAnchor.bar] measures.
 */
@Composable
internal fun BoxScope.InsightsOptionsPopupHost(
    model: StudioAppBarModel,
    actions: StudioAppBarActions,
    popupState: MutableState<Boolean>,
    anchor: InsightsOptionsAnchor,
    shown: Boolean,
    /** Whether the App Bar shows the Issues entry's labelled form; read when the popup is placed. */
    labelled: () -> Boolean,
    onRestoreStageFocus: () -> Unit,
) {
    var popupExpanded by popupState
    if (!shown || !popupExpanded) return
    HoldAppBarLayout()
    Layout(
        content = {
            // The popup anchors to this box, which has the chevron's size and sits where the chevron is.
            Box {
                InsightsOptionsPopup(model, actions, onRestoreStageFocus, onClose = { popupExpanded = false })
            }
        },
        modifier = Modifier.matchParentSize(),
    ) { measurables, constraints ->
        val size = anchor.chevronSize(labelled())
        val box = measurables.single().measure(
            Constraints.fixed(size?.width ?: 0, size?.height ?: 0),
        )
        layout(constraints.maxWidth, constraints.maxHeight) {
            // Read in placement, after the App Bar's row has placed the chevron in this pass. A form
            // placed for the first time writes its place after the pass, and placement runs again.
            anchor.observeMoves()
            val rect = anchor.chevronInBar(labelled()) ?: return@layout
            box.place(rect.left.roundToInt(), rect.top.roundToInt())
        }
    }
}

@Composable
private fun InsightsOptionsPopup(
    model: StudioAppBarModel,
    actions: StudioAppBarActions,
    onRestoreStageFocus: () -> Unit,
    onClose: () -> Unit,
) {
    HectorInsightsPopup(
        level = model.insightsLevel,
        modelConfigured = model.insightsModelConfigured,
        isChecking = model.isCheckingInsights,
        copyInsightsError = model.copyInsightsError,
        onSelectLevel = { chosen -> actions.onSelectInsightsLevel?.invoke(chosen) },
        onCheckDeck = {
            onClose()
            actions.onCheckDeckInsights?.invoke()
            onRestoreStageFocus()
        },
        onCheckSlide = {
            onClose()
            actions.onCheckSlideInsights?.invoke()
            onRestoreStageFocus()
        },
        onShowInIssues = {
            onClose()
            actions.onShowInsightsInIssues?.invoke()
        },
        onConfigure = {
            onClose()
            actions.onOpenInsightsSettings?.invoke()
        },
        onDismiss = { fromEscape ->
            onClose()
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
                    onClose()
                    picker.onImport()
                },
                onCreate = picker.onCreate,
                onShown = picker.onShown,
            )
        },
    )
}

/**
 * What a click on the Issues badge does. Before the first check it checks the deck and opens the
 * dock, so the first click does what the badge says. After that it shows or hides the dock.
 */
internal fun issuesBadgeClick(model: StudioAppBarModel, actions: StudioAppBarActions) {
    val checkDeck = actions.onCheckDeckInsights
    if (model.issuesAudited || checkDeck == null) {
        actions.onToggleIssues()
        return
    }
    if (!model.isCheckingInsights) checkDeck()
    if (!model.issuesOpen) actions.onShowInsightsInIssues?.invoke() ?: actions.onToggleIssues()
}

/**
 * Compact (~240 dp) IntelliJ-style Hector popup, built only from stock Jewel controls:
 * 1. Header (`Insights`; the level shows in the control below, so no second icon)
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
            Text(
                text = "Insights",
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = HECTOR_POPUP_INSET),
            )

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
        modifier = modifier.testTag("ciacola-hector-check-deck").clipDisabledFilter(),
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
