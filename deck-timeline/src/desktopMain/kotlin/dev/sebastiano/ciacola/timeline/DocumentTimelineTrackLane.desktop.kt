package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.ui.StudioCompositionProbe
import dev.sebastiano.ciacola.ui.StudioPointerIcons
import dev.sebastiano.ciacola.ui.studioInsetFill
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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.layout.layout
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
import androidx.compose.ui.unit.IntOffset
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

@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
internal fun DocumentTrackRowItem(
    controller: DocumentTimelineController,
    row: TimelineTrackRow,
    ref: DocumentTimelineTrackRef?,
    surface: TimelineSurface,
    onActiveDragCursorChange: (PointerIcon?) -> Unit = {},
    /** The rows the panel shows, in order: the range a `Shift`-click selects from. */
    orderedRows: () -> List<TimelineTrackRow> = { listOf(row) },
    /** Makes the row an item of the track list's single Tab stop ([trackListFocusGroup]) and draws its ring. */
    focusItem: Modifier = Modifier,
) {
    val globalColors = JewelTheme.globalColors
    val density = LocalDensity.current
    // A merged row (see groupTrackRowsByElement) is selected when any of its bars is.
    val memberIds = row.memberTrackIds()
    val selectedIds = controller.selectedTrackIds
    val isSelected = memberIds.any { it in selectedIds }
    // Derived from the plan and the document, so a re-plan that keeps them recomposes no row (#229).
    val planFacts by remember(controller, row) {
        derivedStateOf(structuralEqualityPolicy()) {
            val all = controller.snapshot.trackRefsByTrackId
            val document = controller.store.document
            val rowRefs = (memberIds + row.blocks.map { it.trackId }).distinct().associateWith { all[it] }
            rowRefs to memberIds.any { hasManualStaggerOverride(document, rowRefs[it]) }
        }
    }
    // This row's bars only: the rest of the plan is not read here.
    val (refs, hasManualDelay) = planFacts
    val hasPhaseLanes = row.blocks.any { isTextMorphPhaseHost(refs[it.trackId]) }
    DisposableEffect(controller, row.trackId) {
        onDispose { if (controller.hoveredTrackId == row.trackId) controller.hoveredTrackId = null }
    }
    val accent = studioAccentColor()
    val isNodeHighlighted = !isSelected && controller.highlightedNodeId != null &&
        ref?.referencedNodeId() == controller.highlightedNodeId
    val latestOrderedRows by rememberUpdatedState(orderedRows)
    // The bar under the last right-click: a merged row's menu acts on that build, not the row's first.
    var menuBarTrackId by remember(row.trackId) { mutableStateOf<String?>(null) }
    val askAgent = LocalReviewAgentRequester.current
    val menuAnchors = rememberTimelineRowAnchorTracker(row.trackId)
    // No Material ripple: the row shows hover, selection and keyboard focus itself, like a Jewel list.
    val rowInteraction = remember(row.trackId) { MutableInteractionSource() }
    val hoverTint = timelineHoverTint()
    val restFill = when {
        isSelected -> accent.copy(alpha = 0.20f)
        isNodeHighlighted -> accent.copy(alpha = 0.08f)
        else -> Color.Transparent
    }

    CiacolaContextMenuArea(
        entries = {
            val target = row.menuTargetTrackId(menuBarTrackId, controller.selectedTrackIds)
            trackRowMenuEntries(controller, controller.snapshot.trackRefsByTrackId[target] ?: ref, askAgent, row.name, menuAnchors.anchor())
        },
    ) {
    StudioCompositionProbe.composed(StudioCompositionProbe.TimelineTrackRowContent)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (hasPhaseLanes) DOC_PHASE_ROW_HEIGHT_DP else DOC_TRACK_ROW_HEIGHT_DP)
            // The hover is read when the row draws, so a pointer sweep repaints rows without recomposing them (#226).
            .drawBehind {
                val fill = if (!isSelected && controller.hoveredTrackId == row.trackId) hoverTint else restFill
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
            .onPointerEvent(PointerEventType.Enter) { controller.hoveredTrackId = row.trackId }
            .onPointerEvent(PointerEventType.Exit) {
                if (controller.hoveredTrackId == row.trackId) controller.hoveredTrackId = null
            }
            .timelineRowMultiSelectClicks(controller, row.trackId) { latestOrderedRows() }
            .semantics { selected = isSelected }
            .then(
                if (ref is DocumentTimelineTrackRef.LoopTrackBar) {
                    // A loop row selects on click and opens its own timeline on double-click.
                    Modifier.combinedClickable(
                        interactionSource = rowInteraction,
                        indication = null,
                        onClick = { controller.activateTrackRow(row, ref) },
                        onDoubleClick = { controller.enterLoopSubComp(ref.loopId) },
                    )
                } else {
                    Modifier.clickable(interactionSource = rowInteraction, indication = null) {
                        controller.activateTrackRow(row, ref)
                    }
                },
            )
            .onPlaced { menuAnchors.rowCoordinates = it }
            .testTag("ciacola-doc-track-row-${row.trackId}"),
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
            Tooltip(tooltip = { Text(trackRowTooltip(row)) }, modifier = Modifier.weight(1f)) {
                TrackRowLabel(row)
            }
            if (hasManualDelay) {
                Tooltip(tooltip = { Text("Manual stagger override active — click track to inspect or reset") }) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .background(TimelineManualOverrideColor.copy(alpha = 0.2f))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                            .testTag("ciacola-track-manual-badge-${row.trackId}"),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(TimelineManualOverrideColor),
                        )
                        Text(
                            text = "M",
                            style = JewelTheme.typography.small.copy(fontWeight = FontWeight.SemiBold),
                            color = timelineManualOverrideInk(JewelTheme.isDark),
                            maxLines = 1,
                        )
                    }
                }
            }
            if (ref is DocumentTimelineTrackRef.LoopTrackBar) {
                IconActionButton(
                    key = AllIconsKeys.Actions.Forward,
                    contentDescription = "Open loop timeline",
                    onClick = { controller.enterLoopSubComp(ref.loopId) },
                    // Not a Tab stop: from the keyboard, Enter selects the loop and its Animate pane opens it.
                    modifier = Modifier.focusProperties { canFocus = false }.testTag("ciacola-timeline-open-loop-${ref.loopId}"),
                    tooltip = { Text("Open loop timeline (or double-click the loop)") },
                )
            }
        }

        Divider(Orientation.Vertical, Modifier.fillMaxHeight().padding(horizontal = 2.dp))

        // Draggable Track Bar area (clipped cleanly without clamping scrolled-off bars to x=0).
        // Pointer drag is attached to this STATIONARY lane Box (keyed ONLY on stable `row.trackId`,
        // NEVER `pxPerMs` or `totalDurationMs`) so moving/resizing a bar past `segmentMs` never
        // self-cancels or suffers layout-shift coordinate feedback.
        val isLoopRow = ref is DocumentTimelineTrackRef.LoopTrackBar
        val resizeHandleDp = 8.dp
        val resizeHandlePx = with(density) { resizeHandleDp.toPx() }
        val dragSlopPx = with(density) { 3.dp.toPx() }
        val resizeCursor = StudioPointerIcons.HorizontalResize

        var activeDragMode by remember(row.trackId) { mutableIntStateOf(0) }
        val latestRow by rememberUpdatedState(row)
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
                        val hit = latestRow.hitBar(controller, surface, x)
                        menuBarTrackId = hit?.first?.trackId
                        menuAnchors.onSecondaryPress(hit?.second, hit?.third)
                    }
                }
                .pointerInput(row.trackId, surface) {
                    var gestureOpen = false
                    try {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            // ⌘/Ctrl- and Shift-clicks change the row selection instead of dragging.
                            if (currentEvent.keyboardModifiers.isMultiSelectClick()) return@awaitEachGesture
                            // A phase bar of a text morph handles its own press.
                            if (down.isConsumed) return@awaitEachGesture
                            val r = latestRow
                            val (b, left, width) = r.hitBar(controller, surface, down.position.x) ?: return@awaitEachGesture
                            val rf = controller.snapshot.trackRefsByTrackId[b.trackId] ?: return@awaitEachGesture
                            // Loop bars span their declaring slide(s); period is edited in Animate or Loop sub-comp.
                            if (rf is DocumentTimelineTrackRef.LoopTrackBar) return@awaitEachGesture
                            val right = left + width
                            val effectiveHandleW = resizeHandlePx.coerceAtMost(width * 0.35f)
                            val resizeStart = right - effectiveHandleW
                            val dragMode = when {
                                down.position.x in resizeStart..(right + 4f) -> 2
                                down.position.x in (left - 4f)..resizeStart -> 1
                                else -> 0
                            }
                            if (dragMode == 0) return@awaitEachGesture

                            val baseStartMs = b.startMs
                            val baseBeatOriginMs = b.startMs - b.delayMs
                            val actualRightPx = controller.viewport.xForTime((b.startMs + b.durationMs).toFloat(), surface)
                            val grabOffsetFromLeftPx = down.position.x - left
                            val grabOffsetFromRightPx = actualRightPx - down.position.x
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

                            activeDragMode = dragMode
                            latestOnDragCursorChange(dragCursor)
                            // A bar of a multi-row selection drags every selected bar by the same delta.
                            val group = controller.groupBarEditFor(
                                b.trackId,
                                if (dragMode == 1) TimelineBarEdge.Move else TimelineBarEdge.End,
                            ) { id -> latestOrderedRows().rowIdShowing(id) }
                            if (group == null) controller.selectTrack(b.trackId, b.id)
                            controller.onPointerSelection?.invoke()
                            gestureOpen = true
                            controller.beginGesture(
                                group?.label() ?: if (dragMode == 1) "Move ${r.label}" else "Resize ${r.label}",
                            )

                            fun applyAt(pointerX: Float) {
                                val currentRef = controller.snapshot.trackRefsByTrackId[b.trackId] ?: return
                                if (group != null) {
                                    val deltaMs = if (dragMode == 1) {
                                        controller.viewport.timeForX(pointerX - grabOffsetFromLeftPx, surface).roundToInt() - baseStartMs
                                    } else {
                                        controller.viewport.timeForX(pointerX + grabOffsetFromRightPx, surface).roundToInt() -
                                            (baseStartMs + b.durationMs)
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

                            applyAt(lastX)
                            var completed = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: event.changes.firstOrNull()
                                    ?: break
                                change.consume()
                                // The release can carry the last bit of movement: apply it before committing.
                                applyAt(change.position.x)
                                if (!change.pressed) {
                                    completed = true
                                    break
                                }
                            }
                            activeDragMode = 0
                            latestOnDragCursorChange(null)
                            if (completed) {
                                gestureOpen = false
                                controller.commitActiveGesture()
                            } else {
                                gestureOpen = false
                                controller.cancelActiveGesture()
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
            if (ref != null && row.blocks.isNotEmpty()) {
                val taggedBars = HashSet<String>()
                row.blocks.forEach { b ->
                    val barRef = refs[b.trackId]
                    val barSelected = b.trackId in selectedIds
                    val barColor = timelineTrackBarColor(b.category)
                    // The scroll and the zoom are read in the layout phase only, so they move and size the
                    // bars without recomposing the row (#226).
                    val viewport = controller.viewport
                    val barLeftPx = { viewport.xForTime(b.startMs.toFloat(), surface) }
                    val barWidthPx = { (b.durationMs * viewport.pxPerMs(surface)).coerceAtLeast(18f) }
                    // A loop bar repeats its track id on every slide it spans.
                    val firstBarOfTrack = taggedBars.add(b.trackId)
                    val barTag = if (firstBarOfTrack) "ciacola-doc-track-bar-${b.trackId}" else "ciacola-doc-track-bar-${b.trackId}-${b.sceneIndex}"
                    val barModifier = Modifier
                        .offset { IntOffset(barLeftPx().roundToInt(), 0) }
                        .timelineWidthPx { barWidthPx().roundToInt().toFloat() }
                        .then(if (hasPhaseLanes) Modifier.height(DOC_PHASE_ROW_BAR_HEIGHT_DP) else Modifier.fillMaxHeight())
                    // How long the bar waits after its trigger, from every source (the Delay field shows only the build's own delay).
                    Tooltip(
                        tooltip = {
                            val waitMs = b.startMs - (b.leadAnchorMs ?: b.startMs)
                            Text("${b.label}\n${b.startTrigger.describe(waitMs)} · ${b.durationMs} ms")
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
                                .then(if (!isLoopRow) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                                .testTag(barTag),
                        ) {
                            if (!isLoopRow) {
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
                    b.leadAnchorMs?.let { anchorMs ->
                        TimelineLeadLine(
                            anchorPx = { viewport.xForTime(anchorMs.toFloat(), surface) },
                            barLeftPx = barLeftPx,
                            chained = b.isChained,
                            modifier = if (hasPhaseLanes) Modifier.height(DOC_PHASE_ROW_BAR_HEIGHT_DP) else Modifier.fillMaxHeight(),
                            testTag = if (firstBarOfTrack) "ciacola-doc-track-lead-${b.trackId}" else null,
                        )
                    }
                    if (barRef != null && isTextMorphPhaseHost(barRef)) {
                        TextMorphPhaseLanes(
                            controller = controller,
                            ref = barRef,
                            trackAbsStartMs = b.startMs,
                            surface = surface,
                            originPx = barLeftPx,
                            modifier = Modifier
                                .offset { IntOffset(barLeftPx().roundToInt(), 0) }
                                .timelineWidthPx { barWidthPx().roundToInt().toFloat() }
                                .padding(top = DOC_PHASE_ROW_BAR_HEIGHT_DP + 2.dp),
                        )
                    }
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
    ref: DocumentTimelineTrackRef,
    trackAbsStartMs: Int,
    showAll: Boolean,
    surface: TimelineSurface,
    onActiveDragCursorChange: (PointerIcon?) -> Unit = {},
) {
    val globalColors = JewelTheme.globalColors
    val density = LocalDensity.current
    val manualMap = controller.currentFragmentManualDelays(ref)
    val slots = controller.fragmentSlotsFor(ref).filter { showAll || it.address in manualMap }
    if (slots.isEmpty()) return
    val viewport = controller.viewport

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(studioInsetFill())
            .testTag("ciacola-timeline-expanded-text-${ref.trackId}"),
    ) {
        // 2. Draggable per-fragment ticks inline on the master timeline scale.
        val baseTokenCounts = remember(slots) { computeFragmentBaseTokenCounts(slots) }
        for (slot in slots) {
            val isManual = slot.address in manualMap
            val manualMs = manualMap[slot.address]
            val accent = phaseAccentColor(slot.phase)
            val baseToken = extractFragmentBaseToken(slot.address)
            val formatted = formatHumanFragmentLabel(
                address = slot.address,
                phase = slot.phase,
                duplicateCountForBaseToken = baseTokenCounts[baseToken] ?: 1,
            )
            val dragSlopPx = with(density) { 3.dp.toPx() }

            val latestRef by rememberUpdatedState(ref)
            val latestSlot by rememberUpdatedState(slot)
            val latestTrackAbsStartMs by rememberUpdatedState(trackAbsStartMs)
            val latestOnDragCursorChange by rememberUpdatedState(onActiveDragCursorChange)
            // Read in the layout phase and in the gesture only, so the scroll and the zoom do not recompose the rows (#226).
            val leftPx = { viewport.xForTime((latestTrackAbsStartMs + latestSlot.startMs).toFloat(), surface) }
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
                        // Stationary lane drag keyed ONLY on stable (trackId, address, surface).
                        .pointerInput(ref.trackId, slot.address, surface) {
                            var gestureOpen = false
                            try {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val left = leftPx()
                                    val right = left + widthPx()
                                    if (down.position.x !in (left - 4f)..(right + 4f)) return@awaitEachGesture

                                    val s = latestSlot
                                    val baseOriginMs = latestTrackAbsStartMs
                                    val grabOffsetFromLeftPx = down.position.x - left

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
                                    controller.selectedFragmentAddress = s.address
                                    gestureOpen = true
                                    controller.beginGesture("Drag text fragment")

                                    fun applyAt(pointerX: Float) {
                                        val targetLeftPx = pointerX - grabOffsetFromLeftPx
                                        val targetAbsMs = controller.viewport.timeForX(targetLeftPx, surface).roundToInt()
                                        val nextMs = (targetAbsMs - baseOriginMs).coerceAtLeast(0)
                                        controller.setFragmentManualDelay(
                                            ref = latestRef,
                                            fragmentAddress = latestSlot.address,
                                            delayMs = nextMs,
                                            useActiveGesture = true,
                                        )
                                    }

                                    applyAt(lastX)
                                    var completed = false
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id }
                                            ?: event.changes.firstOrNull()
                                            ?: break
                                        if (!change.pressed) {
                                            change.consume()
                                            completed = true
                                            break
                                        }
                                        change.consume()
                                        applyAt(change.position.x)
                                    }
                                    latestOnDragCursorChange(null)
                                    if (completed) {
                                        gestureOpen = false
                                        controller.commitActiveGesture()
                                    } else {
                                        gestureOpen = false
                                        controller.cancelActiveGesture()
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
                                .offset { IntOffset(leftPx().roundToInt(), 0) }
                                .timelineWidthPx { widthPx().roundToInt().toFloat() }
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
 * Gives the content a width of [widthPx] pixels, as `Modifier.width(widthPx.toDp())` does, but reads
 * [widthPx] in the layout phase. A zoom then resizes a bar without recomposing its row (#226).
 */
internal fun Modifier.timelineWidthPx(widthPx: () -> Float): Modifier = layout { measurable, constraints ->
    val width = constraints.constrainWidth(widthPx().toDp().roundToPx().coerceAtLeast(0))
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
}

internal fun hasManualStaggerOverride(
    document: DeckDocument,
    ref: DocumentTimelineTrackRef?,
): Boolean = when (ref) {
    is DocumentTimelineTrackRef.SlideBuildTrack -> {
        val slide = document.slides.firstOrNull { it.id == ref.slideId }
        val beat = slide?.beats?.getOrNull(ref.beatIndex)
        ref.nodeId in beat?.stagger?.manual.orEmpty()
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
private fun TrackRowLabel(row: TimelineTrackRow) {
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
internal fun trackRowTooltip(row: TimelineTrackRow): String {
    val kind = row.kind ?: return row.label
    return if (row.label.endsWith(kind)) row.label else "${row.label} · $kind"
}
