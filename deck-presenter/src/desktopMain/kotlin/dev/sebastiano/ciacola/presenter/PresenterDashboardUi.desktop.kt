package dev.sebastiano.ciacola.presenter

import dev.sebastiano.ciacola.ui.FallbackFocusTarget
import dev.sebastiano.ciacola.ui.fallbackFocusTarget
import dev.sebastiano.ciacola.ui.studioTrackFill
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.holdKeyAfterUnseenPress
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.ScenePreview
import kotlinx.coroutines.delay
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.component.VerticalScrollbar
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography
import kotlin.math.roundToInt

/**
 * Full Jewel-styled Presenter View dashboard rendered inside the `F2` Presenter window.
 */
@Composable
fun PresenterDashboard(
    controller: PresenterController,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val globalColors = JewelTheme.globalColors
    val palette = rememberPresenterStatusPalette()
    LocalPresenterCompositionProbe.current?.invoke(PresenterCompositionSites.DASHBOARD)

    // Only the clock leaves read this state, so a tick does not recompose the whole window.
    val clock = remember(controller) { PresenterClock(controller) }
    var displayPopupOpen by remember { mutableStateOf(false) }
    // The menu closes on Esc in its own scene, so this window never sees that press. Its repeats would
    // go on to stop presenting.
    var holdEscapeAfterPopup by remember { mutableStateOf(false) }
    LaunchedEffect(controller) {
        while (true) {
            clock.tick()
            delay(250L)
        }
    }
    // Screens are read when this window comes to the front (a screen may have been plugged in
    // meanwhile) and when the display menu opens, never on a timer: reading them can stall the UI (#226).
    // Read in the effect, not in composition, so a focus change does not recompose the dashboard.
    val windowInfo = LocalWindowInfo.current
    LaunchedEffect(controller, windowInfo) {
        snapshotFlow { windowInfo.isWindowFocused }.collect { focused ->
            controller.isPresenterWindowFocused = focused
            if (focused) controller.refreshDisplays()
        }
    }

    val readiness = controller.readinessStatus()

    // The dashboard holds the keyboard for the presenter keys when none of its controls does. It is
    // not a Tab stop: it covers the whole window and draws no focus ring.
    val dashboardFocus = remember { FallbackFocusTarget() }
    val notesEditorFocus = remember { FocusRequester() }
    var dashboardHadFocus by remember { mutableStateOf(false) }
    var dashboardHasFocus by remember { mutableStateOf(false) }
    // The dashboard itself, not one of its buttons: a focused button keeps Space and Enter.
    var dashboardIsFocused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        dashboardFocus.requestFocus()
    }
    LaunchedEffect(
        dashboardHasFocus,
        controller.jumpDialogHost,
        displayPopupOpen,
        controller.canStepBackward,
        controller.canStepForward,
        controller.notesFontSizeSp,
        controller.timer.targetDurationMinutes,
        controller.isEditingNotes,
    ) {
        if (dashboardHadFocus &&
            !dashboardHasFocus &&
            controller.jumpDialogHost != JumpDialogHost.Presenter &&
            !displayPopupOpen
        ) {
            if (!controller.isEditingNotes) {
                dashboardFocus.requestFocus()
            } else if (windowInfo.isWindowFocused) {
                // The focused control went away, as the curtain button does on its click: typing goes on in the notes.
                runCatching { notesEditorFocus.requestFocus() }
            }
        }
    }
    var wasPresenterJumpOpen by remember { mutableStateOf(false) }
    LaunchedEffect(controller.jumpDialogHost) {
        val isOpen = controller.jumpDialogHost == JumpDialogHost.Presenter
        if (!isOpen && wasPresenterJumpOpen) {
            dashboardFocus.requestFocus()
        }
        wasPresenterJumpOpen = isOpen
    }
    // The dialog belongs to this window. Left open, it would keep the stage keys off with no dialog to see.
    DisposableEffect(controller) {
        onDispose {
            if (controller.jumpDialogHost == JumpDialogHost.Presenter) controller.closeJumpDialog()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(globalColors.panelBackground)
            .onFocusChanged { state ->
                if (state.hasFocus) dashboardHadFocus = true
                dashboardHasFocus = state.hasFocus
                dashboardIsFocused = state.isFocused
            }
            .presenterDashboardShortcutBindings(controller, scope, dashboardFocused = dashboardIsFocused)
            .holdKeyAfterUnseenPress(EscapeSequence, holding = holdEscapeAfterPopup) { holdEscapeAfterPopup = false }
            .fallbackFocusTarget(dashboardFocus)
            .testTag("ciacola-presenter-dashboard"),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            PresenterTopControlBar(
                controller = controller,
                clock = clock,
                palette = palette,
                displayPopupOpen = displayPopupOpen,
                onDisplayPopupOpenChange = { open ->
                    if (open) controller.refreshDisplays()
                    displayPopupOpen = open
                    holdEscapeAfterPopup = !open
                },
            )

            Divider(Orientation.Horizontal, Modifier.fillMaxWidth())

            if (readiness.hasAnyHazard) {
                PreShowReadinessBanner(
                    readiness = readiness,
                    onEnterCleanShowMode = { controller.enterCleanShowMode() },
                )
                Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
            }

            val notesFraction = presenterNotesPaneFraction(
                hasNotes = controller.resolvedCurrentNotes().hasNotes,
                editing = controller.isEditingNotes,
            )
            // The preview sizes depend on the room left under the top bar. The layout pass works them
            // out (#236), so resizing the window re-measures the previews instead of recomposing them.
            val previewSizes = remember { PresenterPreviewSizes() }
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .weight(1f)
                    .presenterPreviewSizes(previewSizes, notesFraction) {
                        val stage = controller.animatic.storyboard.format.size
                        stage.width.toFloat() / stage.height
                    },
            ) {
                PresenterPreviewColumn(
                    controller = controller,
                    palette = palette,
                    sizes = previewSizes,
                    modifier = Modifier
                        .widthFrom { previewSizes.columnWidth }
                        .fillMaxHeight(),
                )

                Divider(Orientation.Vertical, Modifier.fillMaxHeight())

                PresenterSpeakerNotesPane(
                    controller = controller,
                    editorFocus = notesEditorFocus,
                    onEditorClosed = { dashboardFocus.requestFocus() },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .testTag("ciacola-presenter-notes-pane"),
                )
            }
        }

        if (controller.jumpDialogHost == JumpDialogHost.Presenter) {
            QuickSlideJumpDialog(
                controller = controller,
                navigationScope = scope,
                onDismiss = controller::closeJumpDialog,
            )
        }
    }
}

private val EscapeSequence = JewelKeySequence(JewelKeyStroke(Key.Escape))

/**
 * Same as `Modifier.fillMaxWidth(fraction)`, but reads [fraction] in the layout phase so a changing
 * fraction re-measures this node instead of recomposing its parent.
 */
private fun Modifier.fillMaxWidthFraction(fraction: () -> Float): Modifier = layout { measurable, constraints ->
    val childConstraints = if (constraints.hasBoundedWidth) {
        val width = (constraints.maxWidth * fraction()).roundToInt()
            .coerceIn(constraints.minWidth, constraints.maxWidth)
        constraints.copy(minWidth = width, maxWidth = width)
    } else {
        constraints
    }
    val placeable = measurable.measure(childConstraints)
    layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
}

/** Width share of the speaker notes pane: 40% with notes (or while editing), 28% when empty. */
fun presenterNotesPaneFraction(hasNotes: Boolean, editing: Boolean): Float =
    if (hasNotes || editing) NOTES_PANE_FRACTION_WITH_NOTES else NOTES_PANE_FRACTION_EMPTY

const val NOTES_PANE_FRACTION_WITH_NOTES = 0.40f
const val NOTES_PANE_FRACTION_EMPTY = 0.28f

/** Vertical space reserved per preview block for its header line and spacing. */
val PresenterPreviewHeaderHeight: Dp = 26.dp
val PresenterPreviewGap: Dp = 14.dp

/**
 * Shared width of the `Current` and `Next` previews: the largest frame of [aspectRatio] such that both stacked
 * previews (plus their headers and the gap between them) fit in the column.
 */
fun presenterPreviewWidth(
    availableWidth: Dp,
    availableHeight: Dp,
    aspectRatio: Float = 16f / 9f,
    headerHeight: Dp = PresenterPreviewHeaderHeight,
    gap: Dp = PresenterPreviewGap,
): Dp {
    val heightForFrames = (availableHeight - headerHeight * 2 - gap).coerceAtLeast(0.dp)
    val widthFromHeight = (heightForFrames / 2) * aspectRatio
    return min(availableWidth, widthFromHeight).coerceAtLeast(1.dp)
}

/** Padding around the preview column. */
val PresenterPreviewPadding: Dp = 16.dp

/** Resolved `Current` / `Next` preview arrangement for the available preview area. */
data class PresenterPreviewLayout(
    val sideBySide: Boolean,
    val currentWidth: Dp,
    val nextWidth: Dp,
    val contentWidth: Dp,
)

/**
 * Chooses stacked (`Current` above `Next`, one shared width) or side-by-side (`Current` ~60%,
 * `Next` ~40%) — whichever gives `Current` the larger frame — and reports the content width so the
 * column can hug its previews instead of leaving a dead strip.
 */
fun presenterPreviewLayout(
    availableWidth: Dp,
    availableHeight: Dp,
    aspectRatio: Float = 16f / 9f,
    headerHeight: Dp = PresenterPreviewHeaderHeight,
    gap: Dp = PresenterPreviewGap,
): PresenterPreviewLayout {
    val stacked = presenterPreviewWidth(availableWidth, availableHeight, aspectRatio, headerHeight, gap)
    val rowWidth = (availableWidth - gap).coerceAtLeast(0.dp)
    var sideCurrent = rowWidth * 0.6f
    val maxByHeight = (availableHeight - headerHeight).coerceAtLeast(0.dp) * aspectRatio
    if (sideCurrent > maxByHeight) sideCurrent = maxByHeight
    val sideNext = sideCurrent * (2f / 3f)
    return if (sideCurrent > stacked + 8.dp) {
        PresenterPreviewLayout(true, sideCurrent, sideNext, sideCurrent + gap + sideNext)
    } else {
        PresenterPreviewLayout(false, stacked, stacked, stacked)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PresenterPreviewColumn(
    controller: PresenterController,
    palette: PresenterStatusPalette,
    sizes: PresenterPreviewSizes,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val globalColors = JewelTheme.globalColors
    LocalPresenterCompositionProbe.current?.invoke(PresenterCompositionSites.PREVIEW_COLUMN)
    // `isTransitioning` reads the per-frame transition fraction; derive it so this column
    // recomposes only when the flag flips, not on every frame of a transition.
    val isTransitioning by remember(controller) { derivedStateOf { controller.isTransitioning } }

    // Side by side, the pair is vertically centred so a short row never strands the column's lower half.
    PresenterPreviewAlignedBox(
        sideBySide = { sizes.layout.sideBySide },
        modifier = modifier.padding(PresenterPreviewPadding),
    ) {
        val previewWidth = { sizes.layout.currentWidth }
        val previewHeight = { sizes.layout.currentWidth / sizes.aspectRatio }
        val nextWidth = { sizes.layout.nextWidth }
        val nextHeight = { sizes.layout.nextWidth / sizes.aspectRatio }
        // Stacked: `Current` and `Next` share one left edge and one width so the eye tracks straight
        // down. Side by side: top-aligned, `Current` larger.
        PresenterPreviewArrangement(
            sideBySide = { sizes.layout.sideBySide },
            modifier = Modifier.testTag("ciacola-presenter-preview-column"),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PreviewHeader(width = previewWidth) {
                    PreviewCaption(
                        text = "Current · Slide ${controller.currentSceneIndex + 1}",
                        testTag = "ciacola-presenter-current-header",
                    )
                    if (controller.curtain != StageCurtain.None) {
                        Text(
                            text = when (controller.curtain) {
                                StageCurtain.Blackout -> "Audience sees Blackout"
                                StageCurtain.Whiteout -> "Audience sees Whiteout"
                                StageCurtain.None -> ""
                            },
                            style = JewelTheme.typography.small.copy(fontWeight = FontWeight.SemiBold),
                            color = palette.curtainActiveInk,
                            maxLines = 1,
                        )
                    }
                }
                val frameBorder = if (controller.curtain != StageCurtain.None) {
                    palette.curtainActiveBorder
                } else {
                    globalColors.borders.normal
                }
                PresenterPreviewFrame(
                    width = previewWidth,
                    height = previewHeight,
                    borderColor = frameBorder,
                    testTag = "ciacola-presenter-current-preview",
                ) {
                    LookOnlySlide {
                        val customCurrentSb = controller.previewStoryboardProvider?.invoke()
                        if (customCurrentSb != null) {
                            ScenePreview(
                                storyboard = customCurrentSb,
                                index = controller.currentIndex,
                                sceneMode = SceneMode.Preview,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Easel(
                                animatic = controller.animatic,
                                mode = SceneMode.Preview,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    // Subtle themed transition progress track at the bottom of the preview frame.
                    val barColor = if (isTransitioning) palette.transitioning else palette.ready
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(studioTrackFill()),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidthFraction { controller.transitionProgress }
                                .background(barColor),
                        )
                    }
                }
            }

            val nextIdx = controller.nextPreviewIndex
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PreviewHeader(width = nextWidth) {
                    PreviewCaption(text = controller.nextStepLabel(), testTag = "ciacola-presenter-next-header")
                }
                if (nextIdx != null) {
                    val cardContent: @Composable () -> Unit = {
                        PresenterPreviewFrame(
                            width = nextWidth,
                            height = nextHeight,
                            borderColor = globalColors.borders.normal,
                            testTag = "ciacola-presenter-next-preview",
                        ) {
                            LookOnlySlide {
                                ScenePreview(
                                    storyboard = controller.nextPreviewStoryboardProvider?.invoke()
                                        ?: controller.animatic.storyboard,
                                    index = nextIdx,
                                    sceneMode = SceneMode.Preview,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable { controller.step(scope, AdvanceDirection.Forward) },
                            )
                        }
                    }
                    Tooltip(
                        tooltip = {
                            ShortcutTooltipContent(
                                "Advance to ${controller.nextStepLabel()}",
                                StudioKeymap.Default.allShortcutsText(StudioActions.Advance, StudioActions.Continue),
                            )
                        },
                        enabled = !controller.jumpDialogOpen,
                    ) {
                        cardContent()
                    }
                } else {
                    PresenterPreviewFrame(
                        width = nextWidth,
                        height = nextHeight,
                        borderColor = globalColors.borders.normal,
                        testTag = "ciacola-presenter-end-of-deck",
                        modifier = Modifier.background(globalColors.panelBackground),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                key = AllIconsKeys.General.GreenCheckmark,
                                contentDescription = "End of deck",
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "End of Deck",
                                style = JewelTheme.typography.medium.copy(fontWeight = FontWeight.SemiBold),
                                color = globalColors.text.normal,
                            )
                            Text(
                                text = "Final Build Step reached",
                                style = JewelTheme.typography.small,
                                color = globalColors.text.info,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The one frame shared by the Current and Next previews: same corner, same 1dp edge. */
@Composable
private fun PresenterPreviewFrame(
    width: () -> Dp,
    height: () -> Dp,
    borderColor: Color,
    testTag: String,
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit,
) {
    Box(
        modifier = Modifier
            .sizeFrom(width, height)
            .clip(PresenterPreviewShape)
            .then(modifier)
            .border(1.dp, borderColor, PresenterPreviewShape)
            .testTag(testTag),
        contentAlignment = contentAlignment,
        content = content,
    )
}

/**
 * A slide to look at, not to use. Its live controls would change only this preview, not the slide the
 * audience sees, and a control with focus would keep the keys that step the slides.
 */
@Composable
private fun LookOnlySlide(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            // Tab and focus requests pass over the slide's controls.
            .focusProperties { onEnter = { cancelFocusChange() } }
            .focusGroup(),
    ) {
        content()
        // On top of the slide, so its controls get no pointer events.
        Box(Modifier.matchParentSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } })
    }
}

/** The one caption style shared by the Current and Next preview headers. */
@Composable
private fun androidx.compose.foundation.layout.RowScope.PreviewCaption(text: String, testTag: String) {
    Text(
        text = text,
        style = JewelTheme.typography.h4TextStyle,
        color = JewelTheme.globalColors.text.normal,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f, fill = false).testTag(testTag),
    )
}

private val PresenterPreviewShape = RoundedCornerShape(6.dp)

@Composable
private fun PreviewHeader(
    width: () -> Dp,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    Row(
        modifier = Modifier.widthFrom(width).height(PresenterPreviewHeaderHeight - 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        content = content,
    )
}
