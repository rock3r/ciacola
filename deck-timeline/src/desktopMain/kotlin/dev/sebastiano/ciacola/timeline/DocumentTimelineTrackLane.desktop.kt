package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import java.awt.Cursor
import kotlin.math.abs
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurveEvaluator
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Slot
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.ui.CiacolaContextMenuArea
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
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
    document: DeckDocument,
    surface: TimelineSurface,
    isExpandedText: Boolean,
    onActiveDragCursorChange: (PointerIcon?) -> Unit = {},
    /** The rows the panel shows, in order: the range a `Shift`-click selects from. */
    orderedRowIds: () -> List<String> = { listOf(row.trackId) },
) {
    val globalColors = JewelTheme.globalColors
    val density = LocalDensity.current
    val isSelected = row.trackId in controller.selectedTrackIds
    DisposableEffect(controller, row.trackId) {
        onDispose { if (controller.hoveredTrackId == row.trackId) controller.hoveredTrackId = null }
    }
    val hasManualDelay = hasManualStaggerOverride(document, ref)
    val isExpandable = controller.isExpandableTextTrack(ref)
    val accent = studioAccentColor()
    val isNodeHighlighted = !isSelected && controller.highlightedNodeId != null &&
        ref?.referencedNodeId() == controller.highlightedNodeId
    val latestOrderedRowIds by rememberUpdatedState(orderedRowIds)
    // No Material ripple: the row shows hover, selection and keyboard focus itself, like a Jewel list.
    val rowInteraction = remember(row.trackId) { MutableInteractionSource() }
    val rowFocused by rowInteraction.collectIsFocusedAsState()
    val isHovered = controller.hoveredTrackId == row.trackId
    val focusRingColor = rememberAccessibleFocusRingColor()

    CiacolaContextMenuArea(
        entries = { trackRowMenuEntries(controller, ref) },
    ) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(DOC_TRACK_ROW_HEIGHT_DP)
            .background(
                when {
                    isSelected -> accent.copy(alpha = 0.20f)
                    isHovered -> timelineHoverTint()
                    isNodeHighlighted -> accent.copy(alpha = 0.08f)
                    else -> Color.Transparent
                },
            )
            .accessibleFocusRing(rowFocused, focusRingColor, cornerRadius = 0.dp, strokeWidth = 1.dp)
            .onPointerEvent(PointerEventType.Enter) { controller.hoveredTrackId = row.trackId }
            .onPointerEvent(PointerEventType.Exit) {
                if (controller.hoveredTrackId == row.trackId) controller.hoveredTrackId = null
            }
            .trackRowSpaceBinding(controller)
            .timelineRowMultiSelectClicks(controller, row.trackId) { latestOrderedRowIds() }
            .semantics { selected = isSelected }
            .then(
                if (ref is DocumentTimelineTrackRef.LoopTrackBar) {
                    // A loop row selects on click and opens its own timeline on double-click.
                    Modifier.combinedClickable(
                        interactionSource = rowInteraction,
                        indication = null,
                        onClick = {
                            controller.selectLoop(ref.loopId)
                            controller.onPointerSelection?.invoke()
                        },
                        onDoubleClick = { controller.enterLoopSubComp(ref.loopId) },
                    )
                } else {
                    Modifier.clickable(interactionSource = rowInteraction, indication = null) {
                        controller.selectTrack(row.trackId, row.blocks.firstOrNull()?.id)
                        controller.onPointerSelection?.invoke()
                    }
                },
            )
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
            if (isExpandable) {
                val expandInteraction = remember(row.trackId) { MutableInteractionSource() }
                val expandHovered by expandInteraction.collectIsHoveredAsState()
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(3.dp))
                        .background(if (expandHovered) timelineHoverTint() else Color.Transparent)
                        .clickable(interactionSource = expandInteraction, indication = null) {
                            controller.toggleExpandTextTrack(row.trackId)
                        }
                        .padding(horizontal = 3.dp, vertical = 1.dp)
                        .testTag("ciacola-doc-track-expand-${row.trackId}"),
                ) {
                    Text(
                        text = if (isExpandedText) "▾" else "▸",
                        style = JewelTheme.typography.small,
                        color = globalColors.text.info,
                    )
                }
            }
            Tooltip(tooltip = { Text(trackRowTooltip(row)) }, modifier = Modifier.weight(1f)) {
                TrackRowLabel(row)
            }
            if (hasManualDelay) {
                Tooltip(tooltip = { Text("Manual stagger override active — click track to inspect or reset") }) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color(0x33F5A623))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                            .testTag("ciacola-track-manual-badge-${row.trackId}"),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFF5A623)),
                        )
                        Text(
                            text = "M",
                            style = JewelTheme.typography.small.copy(fontWeight = FontWeight.SemiBold),
                            color = Color(0xFFF5A623),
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
                    modifier = Modifier.testTag("ciacola-timeline-open-loop-${ref.loopId}"),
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
        val block = row.blocks.firstOrNull()
        val pxPerMs = controller.viewport.pxPerMs(surface)
        val barLeftPx = if (block != null) controller.viewport.xForTime(block.startMs.toFloat(), surface) else 0f
        val barWidthPx = if (block != null) (block.durationMs * pxPerMs).coerceAtLeast(18f) else 0f
        val resizeHandleDp = 8.dp
        val resizeHandlePx = with(density) { resizeHandleDp.toPx() }
        val dragSlopPx = with(density) { 3.dp.toPx() }
        val resizeCursor = remember { PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)) }

        var activeDragMode by remember(row.trackId) { mutableIntStateOf(0) }
        val latestBlock by rememberUpdatedState(block)
        val latestRef by rememberUpdatedState(ref)
        val latestRow by rememberUpdatedState(row)
        val latestBarLeftPx by rememberUpdatedState(barLeftPx)
        val latestBarWidthPx by rememberUpdatedState(barWidthPx)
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
                .pointerInput(row.trackId, surface) {
                    var gestureOpen = false
                    try {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            // ⌘/Ctrl- and Shift-clicks change the row selection instead of dragging.
                            if (currentEvent.keyboardModifiers.isMultiSelectClick()) return@awaitEachGesture
                            val b = latestBlock ?: return@awaitEachGesture
                            val r = latestRow
                            val rf = latestRef ?: return@awaitEachGesture
                            // Loop bars span their declaring slide(s); period is edited in Animate or Loop sub-comp.
                            if (rf is DocumentTimelineTrackRef.LoopTrackBar) return@awaitEachGesture
                            val left = latestBarLeftPx
                            val width = latestBarWidthPx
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
                                if (!change.pressed) return@awaitEachGesture
                                lastX = change.position.x
                                if (abs(lastX - down.position.x) >= dragSlopPx) {
                                    change.consume()
                                    started = true
                                }
                            }

                            activeDragMode = dragMode
                            latestOnDragCursorChange(dragCursor)
                            controller.selectTrack(r.trackId, b.id)
                            controller.onPointerSelection?.invoke()
                            gestureOpen = true
                            controller.beginGesture(
                                if (dragMode == 1) "Move ${r.label}" else "Resize ${r.label}",
                            )

                            fun applyAt(pointerX: Float) {
                                val currentRef = latestRef ?: return
                                if (dragMode == 1) {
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
                                if (!change.pressed) {
                                    change.consume()
                                    completed = true
                                    break
                                }
                                change.consume()
                                applyAt(change.position.x)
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
                val barColor = when (row.category) {
                    TrackCategory.MagicText -> Color(0xFF4FB3D9)
                    TrackCategory.WarpCode -> Color(0xFFD59BF6)
                    TrackCategory.SharedElement -> Color(0xFF66C285)
                    TrackCategory.LoopSubComp -> Color(0xFFF5A623)
                    else -> Color(0xFF7B93DB)
                }

                row.blocks.forEachIndexed { idx, b ->
                    val bLeftPx = controller.viewport.xForTime(b.startMs.toFloat(), surface)
                    val bWidthPx = (b.durationMs * pxPerMs).coerceAtLeast(18f)
                    val barTag = if (idx == 0) {
                        "ciacola-doc-track-bar-${row.trackId}"
                    } else {
                        "ciacola-doc-track-bar-${row.trackId}-${b.sceneIndex}"
                    }
                    // Where the bar starts in its step, from the click: the Delay field shows only the build's own delay.
                    Tooltip(
                        tooltip = { Text("${b.label}\nStarts ${b.delayMs} ms after the click · ${b.durationMs} ms") },
                        modifier = Modifier
                            .offset { IntOffset(bLeftPx.roundToInt(), 0) }
                            .width(with(density) { bWidthPx.roundToInt().toDp() })
                            .fillMaxHeight(),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(3.dp))
                                .background(barColor.copy(alpha = if (isSelected) 0.95f else 0.72f))
                                .border(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) Color.White else globalColors.borders.normal,
                                    shape = RoundedCornerShape(3.dp),
                                )
                                .then(if (!isLoopRow) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                                .testTag(barTag),
                        ) {
                            if (!isLoopRow) {
                                val handleWidthDp = with(density) {
                                    resizeHandlePx.coerceAtMost(bWidthPx * 0.35f).toDp()
                                }
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .width(handleWidthDp)
                                        .fillMaxHeight()
                                        .background(Color.White.copy(alpha = 0.3f))
                                        .pointerHoverIcon(resizeCursor, overrideDescendants = true)
                                        .testTag("ciacola-doc-track-resize-${row.trackId}"),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

/**
 * Inline expanded text sub-rows rendered directly beneath an expanded text morph or text delivery
 * track in the Timeline: shows `Exit / Move / Enter` phase sub-bars AND draggable per-fragment
 * ticks (`"token#0"`, `"-old#1"`, etc.) positioned on the master timeline scale.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun InlineExpandedTextTrackSubRows(
    controller: DocumentTimelineController,
    row: TimelineTrackRow,
    ref: DocumentTimelineTrackRef,
    surface: TimelineSurface,
    onActiveDragCursorChange: (PointerIcon?) -> Unit = {},
) {
    val globalColors = JewelTheme.globalColors
    val density = LocalDensity.current
    val slots = controller.fragmentSlotsFor(ref)
    if (slots.isEmpty()) return

    val manualMap = controller.currentFragmentManualDelays(ref)
    val morphSpec = controller.currentTextMorphSpec(ref)
    val resolvedPhases = controller.resolvedTextMorphPhases(ref)
    val trackAbsStartMs = row.blocks.firstOrNull()?.startMs ?: 0
    val pxPerMs = controller.viewport.pxPerMs(surface)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(globalColors.borders.normal.copy(alpha = 0.08f))
            .testTag("ciacola-timeline-expanded-text-${row.trackId}"),
    ) {
        // 1. Inline Exit / Move / Enter phase sub-bars (for text morphs).
        if (morphSpec != null) {
            val phaseEntries = listOf(
                SlotPhase.Exit to resolvedPhases.exit,
                SlotPhase.Move to resolvedPhases.move,
                SlotPhase.Enter to resolvedPhases.enter,
            )
            for ((phase, timing) in phaseEntries) {
                val pDelay = timing.delayMs ?: 0
                val pDur = effectivePhaseDurationMs(timing)
                val accent = phaseAccentColor(phase)
                val leftPx = controller.viewport.xForTime((trackAbsStartMs + pDelay).toFloat(), surface).roundToInt()
                val widthPx = (pDur * pxPerMs).roundToInt().coerceAtLeast(16)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(DOC_SUB_ROW_HEIGHT_DP)
                        .testTag("ciacola-timeline-phase-subrow-${row.trackId}-${phase.name.lowercase()}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .width(controller.viewport.layerColumnWidthDp.dp)
                            .fillMaxHeight()
                            .padding(start = 24.dp, end = 8.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = "${phase.name} (+${pDelay}ms · ${pDur}ms)",
                            style = JewelTheme.typography.small,
                            color = accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Divider(Orientation.Vertical, Modifier.fillMaxHeight().padding(horizontal = 2.dp))
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clipToBounds()
                            .padding(vertical = 4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .offset { IntOffset(leftPx, 0) }
                                .width(with(density) { widthPx.toDp() })
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(3.dp))
                                .background(accent.copy(alpha = 0.55f)),
                        )
                    }
                }
            }
        }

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
            val tickAbsStartMs = trackAbsStartMs + slot.startMs
            val leftPx = controller.viewport.xForTime(tickAbsStartMs.toFloat(), surface)
            val widthPx = (slot.durationMs * pxPerMs).coerceAtLeast(16f)
            val dragSlopPx = with(density) { 3.dp.toPx() }

            val latestRef by rememberUpdatedState(ref)
            val latestSlot by rememberUpdatedState(slot)
            val latestTrackAbsStartMs by rememberUpdatedState(trackAbsStartMs)
            val latestLeftPx by rememberUpdatedState(leftPx)
            val latestWidthPx by rememberUpdatedState(widthPx)
            val latestOnDragCursorChange by rememberUpdatedState(onActiveDragCursorChange)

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
                        color = if (isManual) Color(0xFFF5A623) else accent,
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
                        .pointerInput(row.trackId, slot.address, surface) {
                            var gestureOpen = false
                            try {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val left = latestLeftPx
                                    val right = left + latestWidthPx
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
                                .offset { IntOffset(leftPx.roundToInt(), 0) }
                                .width(with(density) { widthPx.roundToInt().toDp() })
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(3.dp))
                                .background(if (isManual) Color(0xFFF5A623).copy(alpha = 0.85f) else accent.copy(alpha = 0.78f))
                                .pointerHoverIcon(PointerIcon.Hand)
                                .testTag("ciacola-timeline-fragment-tick-${slot.address}"),
                        )
                    }
                }
            }
        }
    }
}

private fun effectivePhaseDurationMs(timing: Timing): Int {
    val curve = timing.curve
    return if (curve is Curve.Spring) {
        CurveEvaluator.springSettleDurationMs(curve.damping, curve.stiffness)
    } else {
        (timing.durationMs ?: 500).coerceAtLeast(0)
    }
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
