package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.ui.StudioPointerIcons
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.Timing
import kotlin.math.abs
import kotlin.math.roundToInt
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.Tooltip

/** Height of a timeline row that shows a text morph's Exit, Move and Enter bars. */
internal val DOC_PHASE_ROW_HEIGHT_DP = 56.dp

/** Height of the build or move bars at the top of such a row; the phase bars sit under them. */
internal val DOC_PHASE_ROW_BAR_HEIGHT_DP = 14.dp

private val PHASE_LANE_HEIGHT_DP = 10.dp
private val PHASE_LANE_GAP_DP = 1.dp

/** Where a layout is now. It is read in gestures only, so it is no state. */
private class PlacedLayout {
    var coordinates: LayoutCoordinates? = null
}

private fun ResolvedPhaseTimings.timingOf(phase: SlotPhase): Timing = when (phase) {
    SlotPhase.Exit -> exit
    SlotPhase.Move -> move
    SlotPhase.Enter -> enter
}

/** Whether [ref] is a text morph whose Exit, Move and Enter bars the timeline row shows. */
internal fun isTextMorphPhaseHost(ref: DocumentTimelineTrackRef?): Boolean = when (ref) {
    is DocumentTimelineTrackRef.SlideBuildTrack -> ref.isTextMorph && ref.trackPlan.pieces != null
    is DocumentTimelineTrackRef.TransitionTrackBar -> ref.isTextMorph && ref.trackPlan.pieces != null
    else -> false
}

/** The bar of [this] row under the lane x position [x], with its left edge and width in pixels. */
internal fun TimelineTrackRow.hitBar(
    controller: DocumentTimelineController,
    surface: TimelineSurface,
    x: Float,
): Triple<TimelineBlockBar, Float, Float>? {
    val pxPerMs = controller.viewport.pxPerMs(surface)
    // The last bar drawn is on top, so it wins where two bars overlap.
    return blocks.asReversed().firstNotNullOfOrNull { b ->
        val left = controller.viewport.xForTime(b.startMs.toFloat(), surface)
        val width = (b.durationMs * pxPerMs).coerceAtLeast(18f)
        if (x in (left - 4f)..(left + width + 4f)) Triple(b, left, width) else null
    }
}

/**
 * The Exit, Move and Enter bars of a text morph, one lane each, under its bar in the timeline row.
 * The lanes span the morph's bar only, so two morphs in one row (a Change and its Magic Move)
 * never cover each other's bars.
 * The bars sit on the master timeline scale and follow the sequence the planner plays (see
 * `TextMorphPhaseDefaults`). A click selects the phase, here and in the Animate pane. Dragging a
 * bar moves that phase's start; dragging its right edge changes its length. Each edit writes only
 * that one field, through [DocumentTimelineController.updateTextMorphPhaseTiming].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TextMorphPhaseLanes(
    controller: DocumentTimelineController,
    /** The text morph's track. */
    trackId: String,
    /**
     * Where the morph's bar starts, in timeline ms. It is read in the layout phase and in gestures
     * only, so a re-plan that moves the bar does not recompose the lanes.
     */
    trackAbsStartMs: () -> Int,
    surface: TimelineSurface,
    /**
     * The lane x position where [modifier] places this block of lanes (the morph bar's left edge).
     * It is read in the layout phase and in gestures only, so a scroll or a zoom does not recompose the lanes (#226).
     */
    originPx: () -> Float,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    // The phases and their timings, relative to the morph: equal while a re-plan only moves the bar.
    val lanes by remember(controller, trackId) {
        derivedStateOf(structuralEqualityPolicy()) {
            controller.snapshot.trackRefsByTrackId[trackId]?.let { ref -> ref.phaseSlots() to controller.resolvedTextMorphPhases(ref) }
        }
    }
    val (slots, phases) = lanes ?: return
    val viewport = controller.viewport
    val latestOriginPx by rememberUpdatedState(originPx)
    val latestTrackAbsStartMs by rememberUpdatedState(trackAbsStartMs)
    fun phaseLeftPx(delayMs: Int): Float =
        viewport.xForTime((latestTrackAbsStartMs() + delayMs).toFloat(), surface) - latestOriginPx()
    fun phaseWidthPx(durationMs: Int): Float = (durationMs * viewport.pxPerMs(surface)).coerceAtLeast(10f)
    val selectedPhase = controller.selectedMorphPhase?.takeIf { it.first == trackId }?.second
    val dragSlopPx = with(density) { 3.dp.toPx() }
    val handlePx = with(density) { 6.dp.toPx() }
    val resizeCursor = StudioPointerIcons.HorizontalResize

    // [modifier] puts the lanes where the bar is. What is outside it stays in place when the bar moves.
    val rowArea = remember { PlacedLayout() }
    Column(modifier = Modifier.onPlaced { rowArea.coordinates = it }.then(modifier).fillMaxWidth()) {
        for (phase in SlotPhase.entries) {
            if (phase != SlotPhase.Exit) Spacer(Modifier.height(PHASE_LANE_GAP_DP))
            if (slots.none { it == phase }) {
                Spacer(Modifier.height(PHASE_LANE_HEIGHT_DP))
                continue
            }
            val timing = phases.timingOf(phase)
            val delayMs = timing.delayMs ?: 0
            val durationMs = effectiveTimingDurationMs(timing)
            val resizable = timing.curve !is Curve.Spring
            val isSelected = phase == selectedPhase
            val accent = phaseAccentColor(phase)
            val latestDelayMs by rememberUpdatedState(delayMs)
            val latestDurationMs by rememberUpdatedState(durationMs)
            val latestResizable by rememberUpdatedState(resizable)

            // The drag sits on the lane, which stays in place while the phase bar moves. The lane itself moves with
            // the morph's bar, for example when text typed for that bar is saved, so the drag measures in the row.
            val lane = remember { PlacedLayout() }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(PHASE_LANE_HEIGHT_DP)
                    .onPlaced { lane.coordinates = it }
                    // The controller too: another deck can have a track with the same ID, and its row stays composed.
                    .pointerInput(controller, trackId, phase, surface) {
                        /** The time under the pointer, on the scale of the whole row. */
                        fun timeAt(position: Offset): Float? {
                            val from = lane.coordinates?.takeIf { it.isAttached } ?: return null
                            val row = rowArea.coordinates?.takeIf { it.isAttached } ?: return null
                            return controller.viewport.timeForX(row.localPositionOf(from, position).x, surface)
                        }
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (currentEvent.keyboardModifiers.isMultiSelectClick()) return@awaitEachGesture
                            val left = phaseLeftPx(latestDelayMs)
                            val right = left + phaseWidthPx(latestDurationMs)
                            if (down.position.x !in (left - 3f)..(right + 3f)) return@awaitEachGesture
                            down.consume()
                            val downMs = timeAt(down.position) ?: return@awaitEachGesture
                            val resize = latestResizable && down.position.x >= right - handlePx

                            fun select() {
                                controller.selectTrack(trackId)
                                controller.selectedMorphPhase = trackId to phase
                                controller.onPointerSelection?.invoke()
                            }

                            var started = false
                            var start = down.position
                            while (!started) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                                change.consume()
                                if (!change.pressed) {
                                    select()
                                    return@awaitEachGesture
                                }
                                start = change.position
                                started = abs(start.x - down.position.x) >= dragSlopPx
                            }
                            select()
                            if (!controller.saveTypingBeforeBarDrag(trackId)) return@awaitEachGesture
                            val base = lanes?.second?.timingOf(phase) ?: return@awaitEachGesture
                            val baseDelay = base.delayMs ?: 0
                            val baseDuration = effectiveTimingDurationMs(base)
                            if (!controller.beginGesture("Adjust text morph ${phase.name.lowercase()} phase")) return@awaitEachGesture

                            /** Writes the phase timing for the pointer at [position] in the lane; `false` when the track is gone. */
                            fun applyAt(position: Offset): Boolean {
                                val deltaMs = ((timeAt(position) ?: return false) - downMs).roundToInt()
                                val current = controller.snapshot.trackRefsByTrackId[trackId] ?: return false
                                if (deltaMs == 0) {
                                    controller.restoreGestureStart()
                                } else if (resize) {
                                    controller.updateTextMorphPhaseTiming(
                                        ref = current,
                                        phase = phase,
                                        durationMs = (baseDuration + deltaMs).coerceAtLeast(0),
                                        useActiveGesture = true,
                                    )
                                } else {
                                    controller.updateTextMorphPhaseTiming(
                                        ref = current,
                                        phase = phase,
                                        delayMs = (baseDelay + deltaMs).coerceAtLeast(0),
                                        useActiveGesture = true,
                                    )
                                }
                                return true
                            }

                            var completed = false
                            var abandoned = false
                            try {
                                // The move that crossed the drag threshold already counts.
                                var last = start
                                if (applyAt(last)) {
                                    while (true) {
                                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                        change.consume()
                                        // Esc cancelled the gesture: the rest of this drag does nothing. Without an
                                        // open gesture each move would be saved as an undo step of its own.
                                        if (!abandoned && !controller.hasActiveGesture) abandoned = true
                                        // The release can carry the last bit of movement: apply it before committing.
                                        if (!abandoned && change.position.x != last.x) {
                                            last = change.position
                                            if (!applyAt(last)) break
                                        }
                                        if (!change.pressed) {
                                            completed = true
                                            break
                                        }
                                    }
                                }
                            } finally {
                                when {
                                    abandoned -> Unit
                                    completed -> controller.commitActiveGesture()
                                    else -> controller.cancelActiveGesture()
                                }
                            }
                        }
                    }
                    .testTag("ciacola-timeline-phase-lane-$trackId-${phase.name.lowercase()}"),
            ) {
                Tooltip(
                    tooltip = { Text("${phase.name} · starts +$delayMs ms · $durationMs ms") },
                    modifier = Modifier
                        .timelineSpanPx(
                            leftPx = { phaseLeftPx(delayMs).roundToInt().toFloat() },
                            widthPx = { phaseWidthPx(durationMs).roundToInt().toFloat() },
                        )
                        .fillMaxHeight(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(2.dp))
                            .background(accent.copy(alpha = if (isSelected) 0.95f else 0.6f))
                            .then(
                                if (isSelected) Modifier.border(1.dp, Color.White, RoundedCornerShape(2.dp)) else Modifier,
                            )
                            .semantics {
                                selected = isSelected
                                contentDescription = "${phase.name} phase, starts $delayMs ms after the morph, lasts $durationMs ms"
                            }
                            .testTag("ciacola-timeline-phase-bar-$trackId-${phase.name.lowercase()}"),
                    ) {
                        if (resizable) {
                            Box(
                                modifier = Modifier
                                    .align(androidx.compose.ui.Alignment.CenterEnd)
                                    .timelineWidthPx { handlePx.coerceAtMost(phaseWidthPx(durationMs) * 0.35f) }
                                    .fillMaxHeight()
                                    .pointerHoverIcon(resizeCursor, overrideDescendants = true),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The phases that have pieces in [this] text morph's plan (`@size` counts for Move). */
private fun DocumentTimelineTrackRef.phaseSlots(): Set<SlotPhase> {
    val slots = when (this) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> trackPlan.pieces?.slots
        is DocumentTimelineTrackRef.TransitionTrackBar -> trackPlan.pieces?.slots
        else -> null
    }.orEmpty()
    return slots.mapTo(HashSet()) { it.phase }
}
