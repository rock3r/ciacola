package dev.sebastiano.ciacola.presenter

import dev.sebastiano.ciacola.ui.studioSecondaryTextColor
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrain
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.bnorm.storyboard.AdvanceDirection
import dev.sebastiano.ciacola.ui.WindowRelativeWidth
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import dev.sebastiano.ciacola.ui.measureWindowInset
import dev.sebastiano.ciacola.ui.rememberWindowWidthClass
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.IconButton
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.separator
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PresenterTopControlBar(
    controller: PresenterController,
    clock: PresenterClock,
    palette: PresenterStatusPalette,
    displayPopupOpen: Boolean,
    onDisplayPopupOpenChange: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val globalColors = JewelTheme.globalColors
    val keymap = StudioKeymap.Default
    val displays = controller.availableDisplays
    LocalPresenterCompositionProbe.current?.invoke(PresenterCompositionSites.TOP_BAR)
    // `isTransitioning` reads the per-frame transition fraction; derive it so the bar recomposes
    // only when the flag flips, not on every frame of a transition.
    val isTransitioning by remember(controller) { derivedStateOf { controller.isTransitioning } }

    val slideLabel = "Slide ${controller.currentSceneIndex + 1} of ${controller.slideCount.coerceAtLeast(1)}" +
        " · Build ${controller.currentBeatIndex + 1} of ${controller.currentBeatCount}"
    val timerRunning = controller.timer.runState == TimerRunState.Running

    // One width for both rows: the toolbar labels and the timer controls compact together. The
    // width comes from the window's width less an inset measured in the layout pass (#236), instead
    // of a BoxWithConstraints subcomposition, so the bar recomposes only when a breakpoint is
    // crossed. In the Presenter window the bar spans the window, so the inset starts at its padding
    // and the first frame is right.
    val density = LocalDensity.current
    val windowInfo = LocalWindowInfo.current
    val barWidth = remember(density) {
        WindowRelativeWidth(initialInsetPx = with(density) { PresenterBarHorizontalPadding.roundToPx() } * 2)
    }
    val widthClass by rememberWindowWidthClass(barWidth, unmeasured = PresenterBarWidthClass.of(960.dp)) {
        PresenterBarWidthClass.of(it)
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(globalColors.panelBackground)
            .padding(horizontal = PresenterBarHorizontalPadding, vertical = 8.dp)
            .measureWindowInset(barWidth, windowInfo),
    ) {
        val wideBar = widthClass.wideBar
        val compactStatus = widthClass.compactStatus
        val sceneTitle = controller.currentSlideTitle()
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Row 1: Slide & Beat navigation, scene title, stage status, and live stage aids.
            Box(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f, fill = false).padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PresenterIconButton(
                            icon = AllIconsKeys.General.ChevronLeft,
                            contentDescription = "Previous Build Step",
                            tooltip = "Previous Build Step",
                            shortcut = keymap.allShortcutsText(StudioActions.GoBack, StudioActions.PreviousStep),
                            enabled = controller.canStepBackward,
                            testTag = "ciacola-presenter-prev-beat",
                            onClick = { controller.step(scope, AdvanceDirection.Backward) },
                        )
                        PresenterIconButton(
                            icon = AllIconsKeys.General.ChevronRight,
                            contentDescription = "Next Build Step",
                            tooltip = "Next Build Step",
                            shortcut = keymap.allShortcutsText(StudioActions.Advance, StudioActions.NextStep, StudioActions.Continue),
                            enabled = controller.canStepForward,
                            testTag = "ciacola-presenter-next-beat",
                            onClick = { controller.step(scope, AdvanceDirection.Forward) },
                        )

                        val deckTitle = controller.animatic.storyboard.title.ifBlank { "Untitled Deck" }
                        // The titles, the stage status and the curtain chip mix three text sizes. They
                        // share one baseline, and the group stays centred on the icon buttons (#220).
                        Row(
                            modifier = Modifier.weight(1f, fill = false),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            // Weighted, so the stage status is measured first and never cut. Inside, the
                            // slide label shows in full, the deck chip keeps a readable minimum before the
                            // scene title shrinks, and hides when even that minimum does not fit.
                            PresenterTitleSlots(modifier = Modifier.weight(1f, fill = false).alignByBaseline()) {
                                Tooltip(tooltip = { Text("Active deck: $deckTitle") }) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .border(1.dp, globalColors.borders.normal, RoundedCornerShape(4.dp))
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = deckTitle,
                                            style = JewelTheme.typography.small.copy(fontWeight = FontWeight.SemiBold),
                                            color = globalColors.text.normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier
                                                .widthAtMostBarFraction(barWidth, windowInfo, DECK_TITLE_MAX_WIDTH_FRACTION)
                                                .testTag("ciacola-presenter-deck-title"),
                                        )
                                    }
                                }

                                // The deck title is always reachable here, also when its chip is hidden.
                                Tooltip(tooltip = { Text("Active deck: $deckTitle") }) {
                                    Text(
                                        text = slideLabel,
                                        style = JewelTheme.typography.medium.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = globalColors.text.normal,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.testTag("ciacola-presenter-slide-beat"),
                                    )
                                }

                                Tooltip(tooltip = { Text(sceneTitle) }) {
                                    Text(
                                        text = "· $sceneTitle",
                                        style = JewelTheme.typography.medium,
                                        color = globalColors.text.info,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("ciacola-presenter-scene-title"),
                                    )
                                }
                            }

                            StageStatusIndicator(
                                isTransitioning = isTransitioning,
                                compact = compactStatus,
                                palette = palette,
                                // The compact dot has no text, so it centres on the titles instead.
                                modifier = if (compactStatus) Modifier.align(Alignment.CenterVertically) else Modifier.alignByBaseline(),
                            )

                            if (controller.curtain != StageCurtain.None) {
                                val curtainLabel = when (controller.curtain) {
                                    StageCurtain.Blackout -> "Blackout"
                                    StageCurtain.Whiteout -> "Whiteout"
                                    StageCurtain.None -> ""
                                }
                                Tooltip(
                                    tooltip = {
                                        ShortcutTooltipContent("Click to resume the live stage", keymap.shortcutText(StudioActions.Cancel))
                                    },
                                    modifier = Modifier.alignByBaseline(),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(palette.curtainActiveBg)
                                            .border(1.dp, palette.curtainActiveBorder, RoundedCornerShape(4.dp))
                                            .clickable { controller.clearCurtain() }
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                            .testTag("ciacola-presenter-curtain-pill"),
                                    ) {
                                        Text(
                                            text = curtainLabel,
                                            style = JewelTheme.typography.small.copy(fontWeight = FontWeight.SemiBold),
                                            color = palette.curtainActiveInk,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val showTooltips = !controller.jumpDialogOpen && !displayPopupOpen
                        PresenterToolbarButton(
                            label = "Jump",
                            tooltip = "Jump to slide by number or title",
                            shortcut = keymap.shortcutText(StudioActions.JumpToSlide),
                            showTooltip = showTooltips,
                            testTag = "ciacola-presenter-jump-button",
                            onClick = { controller.openJumpDialog(JumpDialogHost.Presenter) },
                        )
                        PresenterToolbarButton(
                            label = if (wideBar) "Blackout" else "Black",
                            tooltip = "Blackout audience stage",
                            shortcut = keymap.shortcutText(StudioActions.Blackout),
                            showTooltip = showTooltips,
                            testTag = "ciacola-presenter-blackout-button",
                            active = controller.curtain == StageCurtain.Blackout,
                            palette = palette,
                            onClick = { controller.toggleCurtain(StageCurtain.Blackout) },
                        )
                        PresenterToolbarButton(
                            label = if (wideBar) "Whiteout" else "White",
                            tooltip = "Whiteout audience stage",
                            shortcut = keymap.shortcutText(StudioActions.Whiteout),
                            showTooltip = showTooltips,
                            testTag = "ciacola-presenter-whiteout-button",
                            active = controller.curtain == StageCurtain.Whiteout,
                            palette = palette,
                            onClick = { controller.toggleCurtain(StageCurtain.Whiteout) },
                        )

                        if (displays.isNotEmpty()) {
                            Box {
                                PresenterToolbarButton(
                                    label = "Displays",
                                    trailingIcon = AllIconsKeys.General.ChevronDown,
                                    tooltip = "Route audience stage to a display or swap screens",
                                    showTooltip = showTooltips,
                                    testTag = "ciacola-presenter-displays-button",
                                    active = displayPopupOpen,
                                    onClick = { onDisplayPopupOpenChange(!displayPopupOpen) },
                                )

                                if (displayPopupOpen) {
                                    DisplayRoutingPopup(
                                        displays = displays,
                                        onSelectDisplay = { screen ->
                                            onDisplayPopupOpenChange(false)
                                            controller.presentOnDisplay(screen)
                                        },
                                        onSwapDisplays = {
                                            onDisplayPopupOpenChange(false)
                                            controller.swapAudienceAndPresenterDisplays()
                                        },
                                        onDismiss = { onDisplayPopupOpenChange(false) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Row 2: Glanceable Wall Clock, Elapsed Timer (T/R), Target Duration (-5m/+5m), Remaining & Pace.
            // On a narrow window the Target group moves below the timer instead of crowding it.
            TimerRowLayout(modifier = Modifier.fillMaxWidth().testTag("ciacola-presenter-timer-row")) {
                // Text items share one baseline (#220); the divider and icon buttons stay centred.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LabeledReadout(
                        label = "Clock",
                        labelTestTag = "ciacola-presenter-wall-clock-label",
                        modifier = Modifier.alignByBaseline(),
                    ) {
                        PresenterWallClockText(clock)
                    }

                    Divider(Orientation.Vertical, Modifier.height(18.dp))

                    LabeledReadout(
                        label = "Elapsed",
                        labelTestTag = "ciacola-presenter-elapsed-label",
                        modifier = Modifier.alignByBaseline(),
                    ) {
                        PresenterElapsedText(clock)
                    }

                    val timerToggleLabel = if (timerRunning) "Pause timer" else "Start timer"
                    val timerToggleShortcut = keymap.shortcutText(StudioActions.PresenterTimerToggle)
                    if (compactStatus) {
                        // Below the compact breakpoint the toggle shortens to its icon, like Jump/Black/White.
                        IconActionButton(
                            key = if (timerRunning) AllIconsKeys.Actions.Pause else AllIconsKeys.Actions.Execute,
                            contentDescription = timerToggleLabel,
                            onClick = { controller.timer.togglePlayPause() },
                            modifier = Modifier.testTag("ciacola-presenter-timer-play-pause"),
                            tooltip = { ShortcutTooltipContent(timerToggleLabel, timerToggleShortcut) },
                        )
                    } else {
                        Tooltip(
                            tooltip = { ShortcutTooltipContent(timerToggleLabel, timerToggleShortcut) },
                            modifier = Modifier.alignByBaseline(),
                        ) {
                            OutlinedButton(
                                onClick = { controller.timer.togglePlayPause() },
                                modifier = Modifier.testTag("ciacola-presenter-timer-play-pause"),
                            ) {
                                Text(if (timerRunning) "Pause" else "Start")
                            }
                        }
                    }

                    IconActionButton(
                        key = AllIconsKeys.Actions.Restart,
                        contentDescription = "Reset timer",
                        onClick = { controller.timer.reset() },
                        modifier = Modifier.testTag("ciacola-presenter-timer-reset"),
                        tooltip = { ShortcutTooltipContent("Reset timer", keymap.shortcutText(StudioActions.PresenterTimerReset)) },
                    )
                }

                // Every item here carries text, so the whole group shares one baseline (#220).
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Target",
                        style = JewelTheme.typography.small,
                        color = studioSecondaryTextColor(JewelTheme.isDark),
                        modifier = Modifier.alignByBaseline().testTag("ciacola-presenter-target-label"),
                    )

                    PresenterToolbarButton(
                        label = "−5m",
                        tooltip = "Decrease target duration by 5 minutes",
                        testTag = "ciacola-presenter-target-dec",
                        enabled = controller.timer.targetDurationMinutes > PresenterTimerState.MIN_TARGET_MINUTES,
                        modifier = Modifier.alignByBaseline(),
                        onClick = { controller.timer.adjustTargetMinutes(-PresenterTimerState.TARGET_STEP_MINUTES) },
                    )

                    Text(
                        text = PresenterTimerState.formatMmSs(controller.timer.targetDurationMinutes * 60L),
                        style = JewelTheme.typography.medium.copy(
                            fontFeatureSettings = "tnum",
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = globalColors.text.normal,
                        modifier = Modifier.alignByBaseline().testTag("ciacola-presenter-target-duration"),
                    )

                    PresenterToolbarButton(
                        label = "+5m",
                        tooltip = "Increase target duration by 5 minutes",
                        testTag = "ciacola-presenter-target-inc",
                        enabled = controller.timer.targetDurationMinutes < PresenterTimerState.MAX_TARGET_MINUTES,
                        modifier = Modifier.alignByBaseline(),
                        onClick = { controller.timer.adjustTargetMinutes(PresenterTimerState.TARGET_STEP_MINUTES) },
                    )

                    PresenterPaceReadout(
                        controller = controller,
                        clock = clock,
                        palette = palette,
                        modifier = Modifier.alignByBaseline(),
                    )
                }
            }
        }
    }
}

/** Leaf for the wall clock, so a clock tick recomposes only this text. */
@Composable
private fun PresenterWallClockText(clock: PresenterClock) {
    LocalPresenterCompositionProbe.current?.invoke(PresenterCompositionSites.WALL_CLOCK)
    Text(
        text = clock.wallClock,
        style = JewelTheme.typography.medium.copy(
            fontFeatureSettings = "tnum",
            fontWeight = FontWeight.Medium,
        ),
        color = studioSecondaryTextColor(JewelTheme.isDark),
        modifier = Modifier.testTag("ciacola-presenter-wall-clock"),
    )
}

/** Leaf for the elapsed timer, so a clock tick recomposes only this text. */
@Composable
private fun PresenterElapsedText(clock: PresenterClock) {
    LocalPresenterCompositionProbe.current?.invoke(PresenterCompositionSites.ELAPSED)
    Text(
        text = PresenterTimerState.formatMmSs(clock.elapsedSeconds.value),
        style = JewelTheme.typography.h2TextStyle.copy(
            fontFeatureSettings = "tnum",
            fontWeight = FontWeight.Bold,
        ),
        color = JewelTheme.globalColors.text.normal,
        modifier = Modifier.testTag("ciacola-presenter-elapsed-timer"),
    )
}

/** Leaf for the remaining time and pace, so a clock tick recomposes only this pill. */
@Composable
private fun PresenterPaceReadout(
    controller: PresenterController,
    clock: PresenterClock,
    palette: PresenterStatusPalette,
    modifier: Modifier = Modifier,
) {
    val elapsedSeconds = clock.elapsedSeconds.value
    val pace = controller.timer.paceStatus(
        elapsedSeconds = elapsedSeconds,
        flatBeatIndex = controller.flatBeatIndex,
        totalBeats = controller.totalFlatBeats,
    )
    PaceStatusPill(
        remainingText = PresenterTimerState.formatRemaining(
            elapsedSeconds = elapsedSeconds,
            targetMinutes = controller.timer.targetDurationMinutes,
        ),
        pace = pace,
        palette = palette,
        modifier = modifier,
    )
}

/**
 * Lays out the deck chip, the slide label and the scene title on one line, [TitleSlotGap] apart.
 * The slide label always shows in full. The deck chip then gets at least [DeckChipMinWidth] (or its
 * own width, if smaller) before the scene title shrinks; when even that does not fit, the chip is
 * left out and the scene title takes the rest.
 */
@Composable
private fun PresenterTitleSlots(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val (chip, label, scene) = measurables
        val gap = TitleSlotGap.roundToPx()
        val available = constraints.maxWidth
        val labelPlaceable = label.measure(constraints.copy(minWidth = 0, maxWidth = available))
        var rest = (available - labelPlaceable.width).coerceAtLeast(0)
        val chipNatural = chip.maxIntrinsicWidth(constraints.maxHeight)
        val chipFloor = minOf(chipNatural, DeckChipMinWidth.roundToPx())
        val sceneNatural = scene.maxIntrinsicWidth(constraints.maxHeight)
        val showChip = rest >= chipFloor + gap
        val chipPlaceable = if (showChip) {
            val chipWidth = (rest - gap - sceneNatural - gap).coerceIn(chipFloor, chipNatural)
            chip.measure(constraints.copy(minWidth = 0, maxWidth = chipWidth)).also { rest -= it.width + gap }
        } else {
            null
        }
        val scenePlaceable = if (rest > gap) scene.measure(constraints.copy(minWidth = 0, maxWidth = rest - gap)) else null
        val height = listOfNotNull(chipPlaceable, labelPlaceable, scenePlaceable).maxOf { it.height }
        val width = listOfNotNull(chipPlaceable, labelPlaceable, scenePlaceable).sumOf { it.width } +
            gap * (listOfNotNull(chipPlaceable, labelPlaceable, scenePlaceable).size - 1)
        // The chip, the label and the scene title use three text sizes: they share one baseline (#220).
        val placed = listOfNotNull(chipPlaceable, labelPlaceable, scenePlaceable)
        val baselines = placed.map { it[FirstBaseline].takeIf { line -> line != AlignmentLine.Unspecified } }
        val tops = if (baselines.all { it != null }) {
            val shared = baselines.maxOf { it!! }
            baselines.map { shared - it!! }
        } else {
            placed.map { (height - it.height) / 2 }
        }
        val alignedHeight = placed.indices.maxOf { tops[it] + placed[it].height }
        layout(width, alignedHeight) {
            var x = 0
            placed.forEachIndexed { index, placeable ->
                placeable.placeRelative(x, tops[index])
                x += placeable.width + gap
            }
        }
    }
}

private val TitleSlotGap = 6.dp
private val DeckChipMinWidth = 76.dp

/**
 * Places the timer group at the start and the Target group at the end of one line when both fit at
 * full width with [TimerRowMinGap] between them; otherwise the Target group takes its own line,
 * still aligned to the end. Neither group is ever squeezed.
 */
@Composable
private fun TimerRowLayout(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val (timer, target) = measurables.map { it.measure(loose) }
        val width = constraints.maxWidth
        val oneLine = timer.width + TimerRowMinGap.roundToPx() + target.width <= width
        val lineGap = TimerRowLineGap.roundToPx()
        // On one line the two groups share the timer's baseline (#220).
        val timerBaseline = timer[FirstBaseline]
        val targetBaseline = target[FirstBaseline]
        val baselinesKnown = timerBaseline != AlignmentLine.Unspecified && targetBaseline != AlignmentLine.Unspecified
        val shared = if (baselinesKnown) maxOf(timerBaseline, targetBaseline) else 0
        val timerTop = if (baselinesKnown) shared - timerBaseline else 0
        val targetTop = if (baselinesKnown) shared - targetBaseline else 0
        val height = when {
            !oneLine -> timer.height + lineGap + target.height
            baselinesKnown -> maxOf(timerTop + timer.height, targetTop + target.height)
            else -> maxOf(timer.height, target.height)
        }
        layout(width, height) {
            if (oneLine && baselinesKnown) {
                timer.placeRelative(0, timerTop)
                target.placeRelative(width - target.width, targetTop)
            } else if (oneLine) {
                timer.placeRelative(0, (height - timer.height) / 2)
                target.placeRelative(width - target.width, (height - target.height) / 2)
            } else {
                timer.placeRelative(0, 0)
                target.placeRelative(width - target.width, timer.height + lineGap)
            }
        }
    }
}

private val TimerRowMinGap = 16.dp
private val TimerRowLineGap = 6.dp

/** Plain dot plus single-line label; below [PresenterStatusCompactBreakpoint] only the dot shows, with the label in a tooltip. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StageStatusIndicator(
    isTransitioning: Boolean,
    compact: Boolean,
    palette: PresenterStatusPalette,
    modifier: Modifier = Modifier,
) {
    val dotColor = if (isTransitioning) palette.transitioning else palette.ready
    val textColor = if (isTransitioning) palette.transitioningInk else palette.readyInk
    val label = if (isTransitioning) "Transitioning" else "Ready"

    val indicator = @Composable {
        Row(
            modifier = Modifier
                .semantics(mergeDescendants = true) { if (compact) contentDescription = label }
                .testTag("ciacola-presenter-stage-status"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            if (!compact) {
                Text(
                    text = label,
                    style = JewelTheme.typography.small.copy(fontWeight = FontWeight.Medium),
                    color = textColor,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
    if (compact) {
        Tooltip(tooltip = { Text(label) }, modifier = modifier) { indicator() }
    } else {
        Box(modifier) { indicator() }
    }
}

@Composable
private fun PaceStatusPill(
    remainingText: String,
    pace: PaceStatus,
    palette: PresenterStatusPalette,
    modifier: Modifier = Modifier,
) {
    val (accent, ink) = when (pace) {
        PaceStatus.OnPace -> palette.onPace to palette.onPaceInk
        PaceStatus.Tight -> palette.tight to palette.tightInk
        PaceStatus.Over -> palette.over to palette.overInk
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(accent.copy(alpha = 0.14f))
            .border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
            .semantics(mergeDescendants = true) {}
            .testTag("ciacola-presenter-pace-pill"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "$remainingText · ${pace.label}",
            style = JewelTheme.typography.small.copy(
                fontFeatureSettings = "tnum",
                fontWeight = FontWeight.SemiBold,
            ),
            color = ink,
            maxLines = 1,
            softWrap = false,
        )
    }
}

private const val DECK_TITLE_MAX_WIDTH_FRACTION = 0.34f

private val PresenterBarHorizontalPadding = 12.dp

/** What the Presenter top bar shows at one bar width. */
@Immutable
private data class PresenterBarWidthClass(val wideBar: Boolean, val compactStatus: Boolean) {
    companion object {
        fun of(barWidth: Dp) = PresenterBarWidthClass(
            wideBar = barWidth >= 960.dp,
            compactStatus = presenterStageStatusCompact(barWidth),
        )
    }
}

/**
 * `widthIn(max = bar width × fraction)`, with the bar's width read in the layout pass, so a resize
 * relayouts the deck title instead of recomposing the bar (#236).
 */
private fun Modifier.widthAtMostBarFraction(barWidth: WindowRelativeWidth, windowInfo: WindowInfo, fraction: Float): Modifier =
    this then BarFractionWidthElement(barWidth, windowInfo, fraction)

private data class BarFractionWidthElement(
    val barWidth: WindowRelativeWidth,
    val windowInfo: WindowInfo,
    val fraction: Float,
) : ModifierNodeElement<BarFractionWidthNode>() {
    override fun create() = BarFractionWidthNode(barWidth, windowInfo, fraction)

    override fun update(node: BarFractionWidthNode) {
        node.barWidth = barWidth
        node.windowInfo = windowInfo
        node.fraction = fraction
    }
}

/** Measures like `Modifier.widthIn(max = ...)`, intrinsics included. */
private class BarFractionWidthNode(
    var barWidth: WindowRelativeWidth,
    var windowInfo: WindowInfo,
    var fraction: Float,
) : Modifier.Node(), LayoutModifierNode {
    private fun Density.targetConstraints(): Constraints {
        val maxWidth = (barWidth.widthPx(windowInfo).toDp() * fraction).roundToPx().coerceAtLeast(0)
        return Constraints(minWidth = 0, maxWidth = maxWidth, minHeight = 0, maxHeight = Constraints.Infinity)
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints.constrain(targetConstraints()))
        return layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
    }

    override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int {
        val target = targetConstraints()
        return if (target.hasFixedWidth) target.maxWidth else target.constrainWidth(measurable.minIntrinsicWidth(height))
    }

    override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int {
        val target = targetConstraints()
        return if (target.hasFixedWidth) target.maxWidth else target.constrainWidth(measurable.maxIntrinsicWidth(height))
    }

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int =
        measurable.minIntrinsicHeight(width)

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int =
        measurable.maxIntrinsicHeight(width)
}

private val PresenterStatusCompactBreakpoint = 720.dp

/** True when the Presenter bar is too narrow for the status label, so only its dot shows. */
internal fun presenterStageStatusCompact(barWidth: Dp): Boolean = barWidth < PresenterStatusCompactBreakpoint

@Composable
private fun LabeledReadout(
    label: String,
    labelTestTag: String,
    modifier: Modifier = Modifier,
    readout: @Composable () -> Unit,
) {
    // The small label sits on the larger readout's baseline, not on its centre line (#220).
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            style = JewelTheme.typography.small,
            color = studioSecondaryTextColor(JewelTheme.isDark),
            modifier = Modifier.alignByBaseline().testTag(labelTestTag),
        )
        Box(Modifier.alignByBaseline()) { readout() }
    }
}

/**
 * The one Presenter toolbar button style shared by `Jump`, `Blackout`, `Whiteout`, `Displays`, and
 * the timer target steppers: 26dp, 1dp outline, active state as a tint (never a filled primary).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PresenterToolbarButton(
    label: String,
    tooltip: String,
    testTag: String,
    shortcut: String? = null,
    active: Boolean = false,
    enabled: Boolean = true,
    showTooltip: Boolean = true,
    palette: PresenterStatusPalette? = null,
    trailingIcon: IconKey? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val focusRingColor = rememberAccessibleFocusRingColor()
    var focused by remember { mutableStateOf(false) }
    val activeBg = palette?.curtainActiveBg ?: globalColors.outlines.focused.copy(alpha = 0.16f)
    val activeBorder = palette?.curtainActiveBorder ?: globalColors.outlines.focused
    val activeInk = palette?.curtainActiveInk ?: globalColors.text.normal
    val bg = if (active) activeBg else Color.Transparent
    val border = if (active) activeBorder else globalColors.borders.normal
    val ink = when {
        !enabled -> globalColors.text.disabled
        active -> activeInk
        else -> globalColors.text.normal
    }

    val buttonContent: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .height(26.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(bg)
                .border(1.dp, border, RoundedCornerShape(4.dp))
                .onFocusChanged { focused = it.isFocused }
                .accessibleFocusRing(focused = focused, ringColor = focusRingColor, cornerRadius = 4.dp)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 10.dp)
                .semantics {
                    contentDescription = tooltip
                    stateDescription = if (active) "Active" else "Off"
                }
                .testTag(testTag),
            contentAlignment = Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = label,
                    style = JewelTheme.typography.regular.copy(fontWeight = FontWeight.Medium),
                    color = ink,
                    maxLines = 1,
                )
                if (trailingIcon != null) Icon(key = trailingIcon, contentDescription = null, modifier = Modifier.size(12.dp))
            }
        }
    }
    Tooltip(tooltip = { ShortcutTooltipContent(tooltip, shortcut) }, modifier = modifier, enabled = showTooltip) { buttonContent() }
}

/** Stock Jewel menu routing the audience stage to a display, or swapping the two screens. */
@Composable
private fun DisplayRoutingPopup(
    displays: List<DisplayScreenInfo>,
    onSelectDisplay: (DisplayScreenInfo) -> Unit,
    onSwapDisplays: () -> Unit,
    onDismiss: () -> Unit,
) {
    PopupMenu(
        onDismissRequest = {
            onDismiss()
            true
        },
        horizontalAlignment = Alignment.End,
        popupProperties = PopupProperties(focusable = true),
        modifier = Modifier
            .onPreviewKeyEvent { ev ->
                if (ev.key == Key.Escape) {
                    if (ev.type == KeyEventType.KeyDown) onDismiss()
                    true
                } else {
                    false
                }
            }
            .testTag("ciacola-presenter-displays-popup"),
    ) {
        passiveItem {
            Text(
                text = "Present audience stage on",
                style = JewelTheme.typography.small,
                color = JewelTheme.globalColors.text.info,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        displays.forEach { screen ->
            selectableItem(selected = false, iconKey = AllIconsKeys.Actions.Preview, onClick = { onSelectDisplay(screen) }) {
                Text(screen.label, maxLines = 1)
            }
        }
        separator()
        val canSwap = displays.size >= 2
        selectableItem(
            selected = false,
            iconKey = AllIconsKeys.Actions.Refresh,
            enabled = canSwap,
            onClick = onSwapDisplays,
        ) {
            Text(
                text = if (canSwap) "Swap Audience & Presenter Displays" else "Swap Displays (needs 2+ monitors)",
                maxLines = 1,
                modifier = Modifier.testTag("ciacola-presenter-swap-displays"),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PresenterIconButton(
    icon: IconKey,
    contentDescription: String,
    tooltip: String,
    testTag: String,
    shortcut: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val focusRingColor = rememberAccessibleFocusRingColor()
    var focused by remember { mutableStateOf(false) }
    Tooltip(tooltip = { ShortcutTooltipContent(tooltip, shortcut) }) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier
                .size(26.dp)
                .onFocusChanged { focused = it.isFocused }
                .accessibleFocusRing(focused = focused, ringColor = focusRingColor, cornerRadius = 4.dp)
                .testTag(testTag),
        ) {
            Icon(
                key = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}
