package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.ciacola.ui.StudioPointerIcons
import dev.sebastiano.ciacola.ui.studioInsetFill
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurveEvaluator
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Slot
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.review.LocalReviewAgentRequester
import dev.sebastiano.ciacola.ui.CiacolaContextMenuArea
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.GroupHeader
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Slider
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography

/** The drag mode of a press on a bar that the timeline cannot move: it only selects the bar. */
private const val BAR_SELECT_ONLY = 3

@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun DocumentTrackRowItem(
    controller: DocumentTimelineController,
    /** What the row shows that does not move. Its bars' times come from [liveRows]. */
    view: TimelineRowView,
    /** The planned rows with their times, read in the layout and draw phases and in event handlers. */
    liveRows: TimelineLiveRows,
    surface: TimelineSurface,
    onActiveDragCursorChange: (PointerIcon?) -> Unit = {},
    /** Makes the row an item of the track list's single Tab stop ([trackListFocusGroup]) and draws its ring. */
    focusItem: Modifier = Modifier,
) {
    val globalColors = JewelTheme.globalColors
    val density = LocalDensity.current
    val rowId = view.trackId
    // A merged row (see groupTrackRowsByElement) is selected when any of its bars is.
    val selectedIds = controller.selectedTrackIds
    val isSelected = view.memberTrackIds.any { it in selectedIds }
    // Worked out with the panel model, and free of times, so the row reads no plan or document
    // state: a re-plan that only moves bars, such as each move of a drag, recomposes no row (#229).
    val hasPhaseLanes = view.hasPhaseLanes
    val loopId = view.loopId
    val isLoopRow = loopId != null
    DisposableEffect(controller, rowId) {
        onDispose { if (controller.hoveredTrackId == rowId) controller.hoveredTrackId = null }
    }
    val accent = studioAccentColor()
    val isNodeHighlighted = !isSelected && controller.highlightedNodeId != null &&
        view.nodeId == controller.highlightedNodeId
    // The bar under the last right-click: a merged row's menu acts on that build, not the row's first.
    var menuBarTrackId by remember(rowId) { mutableStateOf<String?>(null) }
    val askAgent = LocalReviewAgentRequester.current
    val menuAnchors = rememberTimelineRowAnchorTracker(rowId)
    // No Material ripple: the row shows hover, selection and keyboard focus itself, like a Jewel list.
    val rowInteraction = remember(rowId) { MutableInteractionSource() }
    /** Selects the row as a click on its label does, with the row and track as planned now. */
    fun activate() {
        val row = liveRows.row(rowId) ?: return
        controller.activateTrackRow(row, controller.snapshot.trackRefsByTrackId[rowId])
    }
    val hoverTint = timelineHoverTint()
    val restFill = when {
        isSelected -> accent.copy(alpha = 0.20f)
        isNodeHighlighted -> accent.copy(alpha = 0.08f)
        else -> Color.Transparent
    }

    val rowMenu = remember(rowId) { ContextMenuState() }
    val menuTarget = rememberOpenRowMenuTarget(controller, rowMenu) {
        val refs = controller.snapshot.trackRefsByTrackId
        val target = liveRows.row(rowId)?.menuTargetTrackId(menuBarTrackId, controller.selectedTrackIds) ?: rowId
        refs[target] ?: refs[rowId]
    }
    CiacolaContextMenuArea(
        state = rowMenu,
        entries = {
            // An empty menu closes, so the menu of an animation that is gone does too.
            menuTarget()?.let { trackRowMenuEntries(controller, it, askAgent, view.name, menuAnchors.anchor()) }.orEmpty()
        },
    ) {
    StudioCompositionProbe.composed(StudioCompositionProbe.TimelineTrackRowContent)
    StudioCompositionProbe.composed(StudioCompositionProbe.TimelineTrackRowContent, rowId)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (hasPhaseLanes) DOC_PHASE_ROW_HEIGHT_DP else DOC_TRACK_ROW_HEIGHT_DP)
            // The hover is read when the row draws, so a pointer sweep repaints rows without recomposing them (#226).
            .drawBehind {
                val fill = if (!isSelected && controller.hoveredTrackId == rowId) hoverTint else restFill
                if (fill != Color.Transparent) drawRect(fill)
            }
            .then(focusItem)
            // Runs before the lane's handler below, which sets the bar when the click is on one.
            .onPointerEvent(PointerEventType.Press, PointerEventPass.Initial) {
                if (it.buttons.isSecondaryPressed) {
                    menuBarTrackId = null
                    menuAnchors.onSecondaryPress(null, null)
                }
            }
            .onPointerEvent(PointerEventType.Enter) { controller.hoveredTrackId = rowId }
            .onPointerEvent(PointerEventType.Exit) {
                if (controller.hoveredTrackId == rowId) controller.hoveredTrackId = null
            }
            .timelineRowMultiSelectClicks(controller, rowId) { liveRows.rows }
            .semantics { selected = isSelected }
            .then(
                if (loopId != null) {
                    // A loop row selects on click and opens its own timeline on double-click.
                    Modifier.combinedClickable(
                        interactionSource = rowInteraction,
                        indication = null,
                        onClick = { activate() },
                        onDoubleClick = { controller.enterLoopSubComp(loopId) },
                    )
                } else {
                    Modifier.clickable(interactionSource = rowInteraction, indication = null) { activate() }
                },
            )
            .onPlaced { menuAnchors.rowCoordinates = it }
            .testTag("ciacola-doc-track-row-$rowId"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Track Header cell.
        Row(
            modifier = Modifier
                .width(controller.viewport.layerColumnWidthDp.dp)
                .fillMaxHeight()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Tooltip(tooltip = { Text(trackRowTooltip(view.label, view.kind)) }, modifier = Modifier.weight(1f)) {
                TrackRowLabel(view)
            }
            if (view.hasManualDelay) {
                Tooltip(tooltip = { Text("Manual stagger override active — click track to inspect or reset") }) {
                    TimelineManualOverrideIcon(rowId)
                }
            }
            if (loopId != null) {
                IconActionButton(
                    key = AllIconsKeys.Actions.Forward,
                    contentDescription = "Open loop timeline",
                    onClick = { controller.enterLoopSubComp(loopId) },
                    // Not a Tab stop: from the keyboard, Enter selects the loop and its Animate pane opens it.
                    modifier = Modifier.focusProperties { canFocus = false }.testTag("ciacola-timeline-open-loop-$loopId").clipDisabledFilter(),
                    tooltip = { Text("Open loop timeline (or double-click the loop)") },
                )
            }
        }

        Divider(Orientation.Vertical, Modifier.fillMaxHeight().padding(horizontal = 2.dp))

        // Draggable Track Bar area (clipped cleanly without clamping scrolled-off bars to x=0).
        // Pointer drag is attached to this STATIONARY lane Box (keyed ONLY on the controller and the
        // stable `row.trackId`, NEVER `pxPerMs` or `totalDurationMs`) so moving/resizing a bar past
        // `segmentMs` never self-cancels or suffers layout-shift coordinate feedback. The controller is a
        // key because another deck can have a track with the same ID, and its row then stays composed.
        val resizeHandleDp = 8.dp
        val resizeHandlePx = with(density) { resizeHandleDp.toPx() }
        val dragSlopPx = with(density) { 3.dp.toPx() }
        val resizeCursor = StudioPointerIcons.HorizontalResize

        var activeDragMode by remember(rowId) { mutableIntStateOf(0) }
        val latestOnDragCursorChange by rememberUpdatedState(onActiveDragCursorChange)

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clipToBounds()
                .padding(vertical = 4.dp)
                .pointerHoverIcon(
                    icon = when (activeDragMode) {
                        2 -> resizeCursor
                        1 -> PointerIcon.Hand
                        else -> PointerIcon.Default
                    },
                    overrideDescendants = activeDragMode != 0,
                )
                .onPlaced { menuAnchors.laneCoordinates = it }
                .onPointerEvent(PointerEventType.Press) { event ->
                    if (event.buttons.isSecondaryPressed) {
                        val x = event.changes.firstOrNull()?.position?.x ?: return@onPointerEvent
                        val hit = liveRows.row(rowId)?.hitBar(controller, surface, x)
                        menuBarTrackId = hit?.first?.trackId
                        menuAnchors.onSecondaryPress(hit?.second, hit?.third)
                    }
                }
                .pointerInput(controller, rowId, surface) {
                    var gestureOpen = false
                    try {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            // ⌘/Ctrl- and Shift-clicks change the row selection instead of dragging.
                            if (currentEvent.keyboardModifiers.isMultiSelectClick()) return@awaitEachGesture
                            // A phase bar of a text morph handles its own press.
                            if (down.isConsumed) return@awaitEachGesture
                            val r = liveRows.row(rowId) ?: return@awaitEachGesture
                            val (b, left, width) = r.hitBar(controller, surface, down.position.x) ?: return@awaitEachGesture
                            val rf = controller.snapshot.trackRefsByTrackId[b.trackId] ?: return@awaitEachGesture
                            // Loop bars span their declaring slide(s); period is edited in Animate or Loop sub-comp.
                            if (rf is DocumentTimelineTrackRef.LoopTrackBar) return@awaitEachGesture
                            val right = left + width
                            val document = controller.store.document
                            val resizable = rf.takesOwnLength(document)
                            val movable = rf.takesOwnStart(document, controller.activeThemeName)
                            val effectiveHandleW = if (resizable) resizeHandlePx.coerceAtMost(width * 0.35f) else 0f
                            val resizeStart = right - effectiveHandleW
                            val dragMode = when {
                                resizable && down.position.x in resizeStart..(right + 4f) -> 2
                                down.position.x in (left - 4f)..(if (resizable) resizeStart else right + 4f) -> if (movable) 1 else BAR_SELECT_ONLY
                                else -> 0
                            }
                            if (dragMode == 0) return@awaitEachGesture

                            val dragCursor = if (dragMode == 2) resizeCursor else PointerIcon.Hand

                            // Wait for a small desktop threshold (3dp) without discarding the initial travel.
                            var started = false
                            var lastX = down.position.x
                            while (!started) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: event.changes.firstOrNull()
                                    ?: return@awaitEachGesture
                                if (!change.pressed) {
                                    // A click on a bar selects that bar's build or move, not the row's first.
                                    change.consume()
                                    controller.selectTrack(b.trackId, b.id)
                                    controller.selectedMorphPhase = null
                                    controller.onPointerSelection?.invoke()
                                    return@awaitEachGesture
                                }
                                lastX = change.position.x
                                if (abs(lastX - down.position.x) >= dragSlopPx) {
                                    change.consume()
                                    started = true
                                }
                            }

                            // A bar whose start playback ignores is selected, and its drag does nothing more.
                            val drags = dragMode != BAR_SELECT_ONLY && controller.saveTypingBeforeBarDrag(b.trackId)
                            // The saved text can move the bar away from the pointer. The offsets are taken from
                            // where it is now, so the bar moves by the pointer's travel and does not jump.
                            val base = liveRows.row(rowId)?.blocks?.firstOrNull { it.id == b.id } ?: b
                            val baseStartMs = base.startMs
                            val baseBeatOriginMs = base.startMs - base.delayMs
                            val grabOffsetFromLeftPx = down.position.x - controller.viewport.xForTime(base.startMs.toFloat(), surface)
                            val grabOffsetFromRightPx =
                                controller.viewport.xForTime((base.startMs + base.durationMs).toFloat(), surface) - down.position.x
                            if (drags) {
                                activeDragMode = dragMode
                                latestOnDragCursorChange(dragCursor)
                            }
                            // A bar of a multi-row selection drags every selected bar by the same delta.
                            val group = if (!drags) null else controller.groupBarEditFor(
                                b.trackId,
                                if (dragMode == 1) TimelineBarEdge.Move else TimelineBarEdge.End,
                            ) { id -> liveRows.rows.rowIdShowing(id) }
                            if (group == null) controller.selectTrack(b.trackId, b.id)
                            controller.onPointerSelection?.invoke()
                            gestureOpen = drags && controller.beginGesture(
                                group?.label() ?: if (dragMode == 1) "Move ${r.label}" else "Resize ${r.label}",
                            )

                            fun applyAt(pointerX: Float) {
                                val currentRef = controller.snapshot.trackRefsByTrackId[b.trackId] ?: return
                                if (group != null) {
                                    val deltaMs = if (dragMode == 1) {
                                        controller.viewport.timeForX(pointerX - grabOffsetFromLeftPx, surface).roundToInt() - baseStartMs
                                    } else {
                                        controller.viewport.timeForX(pointerX + grabOffsetFromRightPx, surface).roundToInt() -
                                            (baseStartMs + base.durationMs)
                                    }
                                    group.apply(controller, deltaMs)
                                } else if (dragMode == 1) {
                                    val targetLeftPx = pointerX - grabOffsetFromLeftPx
                                    val targetAbsMs = controller.viewport.timeForX(targetLeftPx, surface).roundToInt()
                                    val newRelStartMs = (targetAbsMs - baseBeatOriginMs).coerceAtLeast(0)
                                    controller.dragTrackBarStart(
                                        ref = currentRef,
                                        newRelativeStartMs = newRelStartMs,
                                        useActiveGesture = true,
                                    )
                                } else {
                                    val targetRightPx = pointerX + grabOffsetFromRightPx
                                    val targetEndMs = controller.viewport.timeForX(targetRightPx, surface).roundToInt()
                                    val newDurationMs = (targetEndMs - baseStartMs).coerceAtLeast(0)
                                    controller.resizeTrackBarDuration(
                                        ref = currentRef,
                                        newDurationMs = newDurationMs,
                                        useActiveGesture = true,
                                    )
                                }
                            }

                            if (gestureOpen) applyAt(lastX)
                            var completed = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: event.changes.firstOrNull()
                                    ?: break
                                change.consume()
                                // Esc cancelled the gesture: the rest of this drag does nothing. Without an
                                // open gesture each move would be saved as an undo step of its own.
                                if (gestureOpen && !controller.hasActiveGesture) {
                                    gestureOpen = false
                                    activeDragMode = 0
                                    latestOnDragCursorChange(null)
                                }
                                // The release can carry the last bit of movement: apply it before committing.
                                if (gestureOpen) applyAt(change.position.x)
                                if (!change.pressed) {
                                    completed = true
                                    break
                                }
                            }
                            activeDragMode = 0
                            latestOnDragCursorChange(null)
                            if (gestureOpen) {
                                gestureOpen = false
                                if (completed) controller.commitActiveGesture() else controller.cancelActiveGesture()
                            }
                        }
                    } finally {
                        activeDragMode = 0
                        latestOnDragCursorChange(null)
                        if (gestureOpen) {
                            gestureOpen = false
                            controller.cancelActiveGesture()
                        }
                    }
                },
        ) {
            // The bars' times are read in the layout and draw phases only, so a re-plan that moves
            // them (a drag on this row or an earlier one, a scroll, a zoom) does not recompose the row.
            val viewport = controller.viewport
            val taggedBars = HashSet<String>()
            view.bars.forEachIndexed { barIndex, b ->
                val barSelected = b.trackId in selectedIds
                val barColor = timelineTrackBarColor(b.category)
                fun live(): TimelineBlockBar? = liveRows.bar(rowId, barIndex, b.id)
                val barLeftPx = { live()?.let { viewport.xForTime(it.startMs.toFloat(), surface) } ?: 0f }
                val barWidthPx = { ((live()?.durationMs ?: 0) * viewport.pxPerMs(surface)).coerceAtLeast(18f) }
                // A loop bar repeats its track id on every slide it spans.
                val firstBarOfTrack = taggedBars.add(b.trackId)
                val barTag = if (firstBarOfTrack) "ciacola-doc-track-bar-${b.trackId}" else "ciacola-doc-track-bar-${b.trackId}-${b.sceneIndex}"
                val barModifier = Modifier
                    .timelineSpanPx(leftPx = { barLeftPx().roundToInt().toFloat() }, widthPx = { barWidthPx().roundToInt().toFloat() })
                    .then(if (hasPhaseLanes) Modifier.height(DOC_PHASE_ROW_BAR_HEIGHT_DP) else Modifier.fillMaxHeight())
                // How long the bar waits after its trigger, from every source (the Delay field shows only the build's own delay).
                Tooltip(
                    tooltip = {
                        live()?.let { bar ->
                            val waitMs = bar.startMs - (bar.leadAnchorMs ?: bar.startMs)
                            TimelineBarTooltipContent(bar.label, bar.autoReverse, "${bar.startTrigger.describe(waitMs)} · ${bar.durationMs} ms")
                        }
                    },
                    modifier = barModifier,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(3.dp))
                            .background(barColor.copy(alpha = if (barSelected) 0.95f else 0.72f))
                            .border(
                                width = if (barSelected) 1.5.dp else 1.dp,
                                color = if (barSelected) timelineSelectedBarOutline(JewelTheme.isDark) else globalColors.borders.normal,
                                shape = RoundedCornerShape(3.dp),
                            )
                            .then(if (b.isMovable) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                            .testTag(barTag),
                    ) {
                        if (b.autoReverse) {
                            TimelineAutoReverseIcon(
                                modifier = Modifier.align(Alignment.CenterStart).padding(start = 3.dp),
                                testTag = if (firstBarOfTrack) "ciacola-doc-track-autoreverse-${b.trackId}" else null,
                            )
                        }
                        if (!isLoopRow && b.isResizable) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .timelineWidthPx { resizeHandlePx.coerceAtMost(barWidthPx() * 0.35f) }
                                    .fillMaxHeight()
                                    .background(Color.White.copy(alpha = 0.3f))
                                    .pointerHoverIcon(resizeCursor, overrideDescendants = true)
                                    .then(if (firstBarOfTrack) Modifier.testTag("ciacola-doc-track-resize-${b.trackId}") else Modifier),
                            )
                        }
                    }
                }
                if (b.hasLeadLine) {
                    TimelineLeadLine(
                        anchorPx = { live()?.let { viewport.xForTime((it.leadAnchorMs ?: it.startMs).toFloat(), surface) } ?: 0f },
                        barLeftPx = barLeftPx,
                        chained = b.isChained,
                        modifier = if (hasPhaseLanes) Modifier.height(DOC_PHASE_ROW_BAR_HEIGHT_DP) else Modifier.fillMaxHeight(),
                        testTag = if (firstBarOfTrack) "ciacola-doc-track-lead-${b.trackId}" else null,
                    )
                }
                if (b.isPhaseHost) {
                    TextMorphPhaseLanes(
                        controller = controller,
                        trackId = b.trackId,
                        trackAbsStartMs = { live()?.startMs ?: 0 },
                        surface = surface,
                        originPx = barLeftPx,
                        modifier = Modifier
                            .timelineSpanPx(leftPx = { barLeftPx().roundToInt().toFloat() }, widthPx = { barWidthPx().roundToInt().toFloat() })
                            .padding(top = DOC_PHASE_ROW_BAR_HEIGHT_DP + 2.dp),
                    )
                }
            }
        }
    }
    }
}

/**
 * Per-word rows under a text morph or text delivery bar, on the master timeline scale. They list
 * only the words placed by hand (`stagger.manual`), or every word when [showAll] is set (the
 * Animate pane's "Show fragment bars"). Each word bar drags to place that word by hand.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TextFragmentSubRows(
    controller: DocumentTimelineController,
    /** The row the text bar is on. */
    rowId: String,
    block: TimelineExpandableBlock,
    /** The planned rows with their times, read in the layout phase and in the gesture. */
    liveRows: TimelineLiveRows,
    showAll: Boolean,
    surface: TimelineSurface,
    onActiveDragCursorChange: (PointerIcon?) -> Unit = {},
) {
    val globalColors = JewelTheme.globalColors
    val density = LocalDensity.current
    val trackId = block.trackId
    // The words and their hand-placed delays, relative to the bar: a re-plan that only moves the bar
    // leaves them equal, so it does not recompose these rows.
    val words by remember(controller, trackId) {
        derivedStateOf(structuralEqualityPolicy()) {
            controller.snapshot.trackRefsByTrackId[trackId]?.let { ref ->
                Triple(
                    controller.fragmentSlotsFor(ref),
                    controller.currentFragmentManualDelays(ref),
                    DocumentTimelineMutationSupport.leavingFragmentsFor(ref),
                )
            }
        }
    }
    val (allSlots, manualMap, leaving) = words ?: return
    val slots = allSlots.filter { showAll || it.address in manualMap }
    if (slots.isEmpty()) return
    val viewport = controller.viewport
    val trackAbsStartMs = { liveRows.bar(rowId, block.barIndex, block.barId)?.startMs ?: 0 }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(studioInsetFill())
            .testTag("ciacola-timeline-expanded-text-$trackId"),
    ) {
        // 2. Draggable per-fragment ticks inline on the master timeline scale.
        val baseTokenCounts = remember(slots, leaving) { computeFragmentBaseTokenCounts(slots, leaving) }
        for (slot in slots) {
            val isManual = slot.address in manualMap
            val manualMs = manualMap[slot.address]
            val accent = phaseAccentColor(slot.phase)
            val isLeaving = slot.address in leaving
            val baseToken = extractFragmentBaseToken(slot.address, isLeaving)
            val formatted = formatHumanFragmentLabel(
                address = slot.address,
                phase = slot.phase,
                isLeaving = isLeaving,
                duplicateCountForBaseToken = baseTokenCounts[baseToken] ?: 1,
            )
            val dragSlopPx = with(density) { 3.dp.toPx() }

            val latestSlot by rememberUpdatedState(slot)
            val latestOnDragCursorChange by rememberUpdatedState(onActiveDragCursorChange)
            // Read in the layout phase and in the gesture only, so a re-plan that moves the bar, the
            // scroll and the zoom do not recompose the rows (#226).
            val leftPx = { viewport.xForTime((trackAbsStartMs() + latestSlot.startMs).toFloat(), surface) }
            val widthPx = { (latestSlot.durationMs * viewport.pxPerMs(surface)).coerceAtLeast(16f) }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(DOC_SUB_ROW_HEIGHT_DP)
                    .testTag("ciacola-timeline-fragment-subrow-${slot.address}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .width(controller.viewport.layerColumnWidthDp.dp)
                        .fillMaxHeight()
                        .padding(start = 24.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = formatted.displayLabel,
                        style = JewelTheme.typography.small,
                        color = if (isManual) timelineManualOverrideInk(JewelTheme.isDark) else accent,
                        fontWeight = if (isManual) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { contentDescription = formatted.tooltipText(slot.startMs, slot.endMs) },
                    )
                    Text(
                        text = "${slot.startMs}ms",
                        style = JewelTheme.typography.small.copy(fontFamily = FontFamily.Monospace),
                        color = globalColors.text.info,
                        maxLines = 1,
                    )
                }
                Divider(Orientation.Vertical, Modifier.fillMaxHeight().padding(horizontal = 2.dp))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clipToBounds()
                        .padding(vertical = 4.dp)
                        // Stationary lane drag keyed ONLY on stable (controller, trackId, address, surface).
                        .pointerInput(controller, trackId, slot.address, surface) {
                            var gestureOpen = false
                            try {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val left = leftPx()
                                    val right = left + widthPx()
                                    if (down.position.x !in (left - 4f)..(right + 4f)) return@awaitEachGesture

                                    var started = false
                                    var lastX = down.position.x
                                    while (!started) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id }
                                            ?: event.changes.firstOrNull()
                                            ?: return@awaitEachGesture
                                        if (!change.pressed) return@awaitEachGesture
                                        lastX = change.position.x
                                        if (abs(lastX - down.position.x) >= dragSlopPx) {
                                            change.consume()
                                            started = true
                                        }
                                    }

                                    latestOnDragCursorChange(PointerIcon.Hand)
                                    controller.selectedFragmentAddress = latestSlot.address
                                    val saved = controller.saveTypingBeforeBarDrag(trackId)
                                    val s = words?.first?.firstOrNull { it.address == latestSlot.address } ?: latestSlot
                                    val baseOriginMs = trackAbsStartMs()
                                    val grabOffsetFromLeftPx =
                                        down.position.x - viewport.xForTime((baseOriginMs + s.startMs).toFloat(), surface)
                                    gestureOpen = saved && controller.beginGesture("Drag text fragment")

                                    fun applyAt(pointerX: Float) {
                                        val targetLeftPx = pointerX - grabOffsetFromLeftPx
                                        val targetAbsMs = controller.viewport.timeForX(targetLeftPx, surface).roundToInt()
                                        val nextMs = (targetAbsMs - baseOriginMs).coerceAtLeast(0)
                                        val ref = controller.snapshot.trackRefsByTrackId[trackId] ?: return
                                        if (nextMs == s.startMs) {
                                            controller.restoreGestureStart()
                                            return
                                        }
                                        controller.setFragmentManualDelay(
                                            ref = ref,
                                            fragmentAddress = latestSlot.address,
                                            delayMs = nextMs,
                                            useActiveGesture = true,
                                        )
                                    }

                                    if (gestureOpen) applyAt(lastX)
                                    var completed = false
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id }
                                            ?: event.changes.firstOrNull()
                                            ?: break
                                        change.consume()
                                        // Esc cancelled the gesture: the rest of this drag does nothing.
                                        if (gestureOpen && !controller.hasActiveGesture) {
                                            gestureOpen = false
                                            latestOnDragCursorChange(null)
                                        }
                                        // The release can carry the last bit of movement: apply it before committing.
                                        if (gestureOpen) applyAt(change.position.x)
                                        if (!change.pressed) {
                                            completed = true
                                            break
                                        }
                                    }
                                    latestOnDragCursorChange(null)
                                    if (gestureOpen) {
                                        gestureOpen = false
                                        if (completed) controller.commitActiveGesture() else controller.cancelActiveGesture()
                                    }
                                }
                            } finally {
                                latestOnDragCursorChange(null)
                                if (gestureOpen) {
                                    gestureOpen = false
                                    controller.cancelActiveGesture()
                                }
                            }
                        },
                ) {
                    Tooltip(tooltip = { Text(formatted.tooltipText(slot.startMs, slot.endMs)) }) {
                        Box(
                            modifier = Modifier
                                .timelineSpanPx(leftPx = { leftPx().roundToInt().toFloat() }, widthPx = { widthPx().roundToInt().toFloat() })
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(3.dp))
                                .background(if (isManual) TimelineManualOverrideColor.copy(alpha = 0.85f) else accent.copy(alpha = 0.78f))
                                .pointerHoverIcon(PointerIcon.Hand)
                                .testTag("ciacola-timeline-fragment-tick-${slot.address}"),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Gives the content a width of [widthPx] pixels, but reads [widthPx] in the layout phase. A zoom then
 * resizes a bar without recomposing its row (#226). The content can be wider than its parent: a bar in
 * a zoomed-in timeline often is, and its later part must still be there once the view scrolls to it.
 */
internal fun Modifier.timelineWidthPx(widthPx: () -> Float): Modifier = layout { measurable, constraints ->
    val width = timelineSpanWidthPx(widthPx())
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.constrainWidth(width), placeable.height) { placeable.placeRelative(0, 0) }
}

/** [widthPx] as a layout width, limited to what [Constraints] can hold. */
private fun timelineSpanWidthPx(widthPx: Float): Int = widthPx.roundToInt().coerceIn(0, MAX_TIMELINE_SPAN_PX)

/** Below the largest width that [Constraints] can hold together with a height (262,142 px). */
private const val MAX_TIMELINE_SPAN_PX = 200_000

/**
 * Places the content [leftPx] pixels from the start of its parent and gives it a width of [widthPx]
 * pixels, as `offset { }` followed by [timelineWidthPx] does, in one layout node. Both are read in
 * the layout phase: a re-plan, a scroll or a zoom that moves a bar relays it out without recomposing
 * its row.
 */
internal fun Modifier.timelineSpanPx(leftPx: () -> Float, widthPx: () -> Float): Modifier =
    this then TimelineSpanElement(leftPx, widthPx)

private data class TimelineSpanElement(
    val leftPx: () -> Float,
    val widthPx: () -> Float,
) : ModifierNodeElement<TimelineSpanNode>() {
    override fun create(): TimelineSpanNode = TimelineSpanNode(leftPx, widthPx)

    override fun update(node: TimelineSpanNode) {
        node.leftPx = leftPx
        node.widthPx = widthPx
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "timelineSpanPx"
    }
}

private class TimelineSpanNode(var leftPx: () -> Float, var widthPx: () -> Float) : Modifier.Node(), LayoutModifierNode {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val width = timelineSpanWidthPx(widthPx())
        val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
        return layout(constraints.constrainWidth(width), placeable.height) {
            placeable.placeRelative(leftPx().roundToInt(), 0)
        }
    }
}

/** Whether a start that the author gave by hand moves [ref]. A build that waits for another one ignores it. */
internal fun hasManualStaggerOverride(
    document: DeckDocument,
    ref: DocumentTimelineTrackRef?,
): Boolean = when (ref) {
    is DocumentTimelineTrackRef.SlideBuildTrack -> {
        val slide = document.slides.firstOrNull { it.id == ref.slideId }
        val beat = slide?.beats?.getOrNull(ref.beatIndex)
        ref.isUnsequenced && ref.nodeId in beat?.stagger?.manual.orEmpty()
    }
    is DocumentTimelineTrackRef.TransitionTrackBar -> {
        val slide = document.slides.firstOrNull { it.id == ref.fromSlideId }
        ref.nodeId in slide?.transition?.stagger?.manual.orEmpty()
    }
    else -> false
}

/**
 * A track row's label: the element's name, then the build type in the secondary text colour.
 * Only the name is shortened, so the type always shows.
 */
@Composable
private fun TrackRowLabel(row: TimelineRowView) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = row.name,
            style = studioLabelStyle(),
            color = JewelTheme.globalColors.text.normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).testTag("ciacola-doc-track-label-${row.trackId}"),
        )
        row.kind?.let { kind ->
            Text(
                text = kind,
                style = studioLabelStyle(),
                color = JewelTheme.globalColors.text.info,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.testTag("ciacola-doc-track-kind-${row.trackId}"),
            )
        }
    }
}

/** The full description of [row] for its tooltip, ending with its type. */
internal fun trackRowTooltip(row: TimelineTrackRow): String = trackRowTooltip(row.label, row.kind)

/** The full description [label] of a row of type [kind], for its tooltip, ending with its type. */
internal fun trackRowTooltip(label: String, kind: String?): String {
    if (kind == null) return label
    return if (label.endsWith(kind)) label else "$label · $kind"
}
