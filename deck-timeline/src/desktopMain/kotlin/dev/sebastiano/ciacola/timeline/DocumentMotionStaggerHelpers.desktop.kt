package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.ui.studioInsetFill
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import org.jetbrains.jewel.ui.theme.textFieldStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartDelivery
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DataDelivery
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.CurveEvaluator
import dev.sebastiano.ciacola.document.FragmentProvenance
import dev.sebastiano.ciacola.document.KeyboardTyping
import dev.sebastiano.ciacola.document.PieceSchedule
import dev.sebastiano.ciacola.document.Slot
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.ui.InspectorFieldGridDefaults
import dev.sebastiano.ciacola.ui.InspectorRowDefaults
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.MeasuredMaxWidth
import dev.sebastiano.ciacola.ui.measureMaxWidth
import kotlin.math.max
import kotlin.math.roundToInt
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.GroupHeader
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.typography
import dev.sebastiano.ciacola.ui.EditDrag
import dev.sebastiano.ciacola.ui.EditDrags

/**
 * Human-readable presentation model for a `PieceSchedule` fragment address (`-begins#0` -> `"begins" (exit)`).
 * Raw tokenizer syntax (`address`) is retained strictly for `testTag` and secondary hover metadata.
 */
@Immutable
data class FormattedFragmentLabel(
    val rawAddress: String,
    val cleanToken: String,
    val occurrenceIndex: Int,
    val occurrenceBadge: String?,
    val phaseRole: String,
    val displayLabel: String,
) {
    fun tooltipText(startMs: Int, endMs: Int): String =
        "$displayLabel · ${startMs}–${endMs} ms · id: $rawAddress"
}

/**
 * The text of the piece at [address]. Only a leaving piece of a text morph has a `-` in front that is
 * not part of its text: `->#0` is `>` when [isLeaving], and the arriving `->` when not.
 */
fun extractFragmentBaseToken(address: String, isLeaving: Boolean): String =
    FragmentProvenance.parseAddress(address, allowExitPrefix = isLeaving)?.tokenText ?: address

/** Counts occurrences per base token across a track's fragment slots so `#1`/`#2` only appear on duplicates. */
fun computeFragmentBaseTokenCounts(slots: List<Slot>, leaving: Collection<String>): Map<String, Int> {
    if (slots.isEmpty()) return emptyMap()
    val counts = LinkedHashMap<String, Int>(slots.size)
    for (slot in slots) {
        val base = extractFragmentBaseToken(slot.address, isLeaving = slot.address in leaving)
        counts[base] = (counts[base] ?: 0) + 1
    }
    return counts
}

/**
 * Canonical formatter for intra-text fragment labels:
 * - Strips the `#<index>` suffix, and the leading `-` of a leaving piece ([isLeaving]).
 * - Wraps the clean token in typographic quotes (`"begins"`).
 * - Adds a 1-based `#1`/`#2` occurrence badge only when [duplicateCountForBaseToken] > 1.
 * - Appends explicit lowercase phase role (`(exit)`, `(move)`, `(enter)`).
 */
fun formatHumanFragmentLabel(
    address: String,
    phase: SlotPhase,
    isLeaving: Boolean,
    duplicateCountForBaseToken: Int = 1,
): FormattedFragmentLabel {
    val parsed = FragmentProvenance.parseAddress(address, allowExitPrefix = isLeaving)
    val cleanToken = parsed?.tokenText ?: address
    val occIndex = parsed?.occurrence ?: 0
    val occurrenceBadge = if (duplicateCountForBaseToken > 1) "#${occIndex + 1}" else null
    val phaseRole = when (phase) {
        SlotPhase.Exit -> "exit"
        SlotPhase.Move -> "move"
        SlotPhase.Enter -> "enter"
    }
    val displayLabel = buildString {
        append('"').append(cleanToken).append('"')
        if (occurrenceBadge != null) append(' ').append(occurrenceBadge)
        append(" (").append(phaseRole).append(')')
    }
    return FormattedFragmentLabel(
        rawAddress = address,
        cleanToken = cleanToken,
        occurrenceIndex = occIndex,
        occurrenceBadge = occurrenceBadge,
        phaseRole = phaseRole,
        displayLabel = displayLabel,
    )
}

/** The phase scale ends at the total span (#173), with a floor so an empty span still shows. */
internal fun phaseScaleMaxMs(totalSpanMs: Int): Int = totalSpanMs.coerceAtLeast(100)

internal fun phaseGridStepMs(maxMs: Int): Int = when {
    maxMs <= 1_200 -> 250
    maxMs <= 2_500 -> 500
    else -> 1_000
}

/** Space between two neighbouring labels on the phase ruler. */
private val PHASE_RULER_LABEL_GAP = 6.dp

/**
 * The phase ruler's tick step for a ruler [widthPx] wide: the finest step, never finer than
 * [phaseGridStepMs], at which every label ([labelWidthPx] wide) plus [gapPx] fits before the next
 * tick. Like the master Timeline ruler ([chooseMasterRulerTickStepMs]), a long span or a narrow
 * pane gets a coarser step instead of labels drawn over each other.
 */
internal fun phaseRulerStepMs(
    maxMs: Int,
    widthPx: Float,
    gapPx: Float,
    labelWidthPx: (tickMs: Int, stepMs: Int) -> Float,
): Int {
    val safeMaxMs = maxMs.coerceAtLeast(1)
    val minStep = phaseGridStepMs(safeMaxMs)
    var step = minStep
    for (candidate in MASTER_RULER_TICK_STEPS_MS) {
        if (candidate < minStep) continue
        step = candidate
        val spacingPx = candidate.toFloat() / safeMaxMs * widthPx
        var widestPx = 0f
        var tick = 0
        while (tick <= safeMaxMs) {
            widestPx = max(widestPx, labelWidthPx(tick, candidate))
            tick += candidate
        }
        if (spacingPx >= widestPx + gapPx) return candidate
    }
    return step
}

/**
 * The time labels over the phase lanes, at [stepMs]. A label is left out when it would run past
 * the right edge or into the label before it, so labels never overlap.
 */
@Composable
private fun PhaseRulerLabels(
    maxMs: Int,
    stepMs: Int,
    tagPrefix: String,
    style: TextStyle,
    textMeasurer: TextMeasurer,
    widthPx: Float,
) {
    val gapPx = with(LocalDensity.current) { PHASE_RULER_LABEL_GAP.toPx() }
    val color = JewelTheme.globalColors.text.normal.copy(alpha = 0.7f)
    var lastRightPx = Float.NEGATIVE_INFINITY
    var tick = 0
    while (tick <= maxMs) {
        val label = formatTimelineRulerLabel(tick, stepMs, maxVisibleMs = maxMs)
        val labelWidthPx = textMeasurer.measure(label, style, maxLines = 1).size.width.toFloat()
        val xPx = (tick.toFloat() / maxMs.toFloat()) * widthPx
        val fits = tick == 0 || (xPx + labelWidthPx <= widthPx && xPx >= lastRightPx + gapPx)
        if (fits) {
            Text(
                text = label,
                style = style,
                color = color,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .offset { IntOffset(xPx.roundToInt(), 0) }
                    .testTag("ciacola-$tagPrefix-phase-ruler-label-$tick"),
            )
            lastRightPx = xPx + labelWidthPx
        }
        tick += stepMs
    }
}

/** Where a phase lane's bar sits and how many ms one pixel of drag moves it, for the drag handlers. */
private class PhaseLaneMetrics {
    var msPerPx: Float = 0f
    var barLeftPx: Int = 0
    var barWidthPx: Int = 0
}

/**
 * Places a phase bar in its lane: [delayMs] from the lane's start, [durationMs] wide (at least
 * 18px), on the lane's `0..maxMs` scale. The lane width is the incoming max constraint, so the bar
 * moves in the layout pass and the lane needs no subcomposition (#236). It also records the bar's
 * place and scale in [metrics] for the drag handlers.
 */
private fun Modifier.phaseBarPlacement(
    metrics: PhaseLaneMetrics,
    delayMs: Int,
    durationMs: Int,
    maxMs: Int,
): Modifier = layout { measurable, constraints ->
    val trackWidthPx = constraints.maxWidth.toDp().toPx().coerceAtLeast(1f)
    val barLeftPx = ((delayMs.toFloat() / maxMs.toFloat()) * trackWidthPx).roundToInt()
    val barWidthPx = ((durationMs.toFloat() / maxMs.toFloat()) * trackWidthPx).roundToInt().coerceAtLeast(18)
    metrics.msPerPx = maxMs.toFloat() / trackWidthPx
    metrics.barLeftPx = barLeftPx
    metrics.barWidthPx = barWidthPx
    val width = barWidthPx.toDp().roundToPx().coerceIn(constraints.minWidth, constraints.maxWidth)
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(placeable.width, placeable.height) { placeable.placeRelativeWithLayer(barLeftPx, 0) }
}

internal fun effectiveTimingDurationMs(timing: Timing): Int {
    val curve = timing.curve
    return if (curve is Curve.Spring) {
        CurveEvaluator.springSettleDurationMs(curve.damping, curve.stiffness)
    } else {
        (timing.durationMs ?: 500).coerceAtLeast(0)
    }
}

/**
 * Unified 3-lane **Phase Choreography Card** for `Exit / Move / Enter`:
 * - Shared vertical time gridlines (`0 ms`, `250 ms`, `500 ms`, ...) and live `Total Span: N ms` readout.
 * - An edit sends only the value that changed, and `null` for the others: a value that is only
 *   shown, such as the first animation's own curve, is never written for the whole phase.
 * - A spring takes as long as it needs to settle, so its duration cannot be edited
 *   ([ResolvedPhaseTimings.isSpringTimed]).
 * - Floats a live drag ms readout `6.dp` **above** the active bar so the cursor never covers it.
 */
@Composable
internal fun InteractivePhaseBarsEditor(
    resolvedPhases: ResolvedPhaseTimings,
    tagPrefix: String,
    onBeginGesture: (SlotPhase) -> Unit,
    onCommitGesture: () -> Unit,
    onCancelGesture: () -> Unit,
    onPhaseUpdated: (phase: SlotPhase, delayMs: Int?, durationMs: Int?, curve: Curve?, inGesture: Boolean) -> Unit,
    /** The phase picked in the timeline (or here): its lane shows as selected. */
    selectedPhase: SlotPhase? = null,
    onPhaseSelected: (SlotPhase) -> Unit = {},
    /** Runs after a phase's curve preset was applied through [onPhaseUpdated]. */
    onCurvePresetPicked: () -> Unit = {},
    /** What the number fields edit (see [InspectorNumberField]), when the editor can go from one animation to another. */
    editTarget: Any? = null,
) {
    val globalColors = JewelTheme.globalColors
    val density = LocalDensity.current

    val totalSpanMs = SlotPhase.entries.maxOf { (resolvedPhases.of(it).delayMs ?: 0) + resolvedPhases.durationMsOf(it) }
    val maxMs = phaseScaleMaxMs(totalSpanMs)
    val rulerStyle = studioCaptionStyle().copy(fontSize = 10.sp, fontFeatureSettings = "tnum")
    val textMeasurer = rememberTextMeasurer()
    val labelGapPx = with(density) { PHASE_RULER_LABEL_GAP.toPx() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ciacola-$tagPrefix-phase-bars"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            InfoText(
                "Timing windows for elements exiting, moving or entering",
                modifier = Modifier.weight(1f).padding(start = InspectorRowDefaults.LabelInset).testTag("ciacola-$tagPrefix-phase-subtitle"),
            )
            Text(
                text = "Total $totalSpanMs ms",
                style = studioCaptionStyle().copy(fontFeatureSettings = "tnum"),
                color = globalColors.text.normal.copy(alpha = 0.78f),
                maxLines = 1,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .testTag("ciacola-$tagPrefix-phase-total-span"),
            )
        }

        // The ruler and the lanes share one width, so the tick step that keeps the labels apart is
        // also the step of the lanes' gridlines. The labels that fit depend on that width, which
        // comes from the layout pass (#236): until the first measure there are no labels and no
        // gridlines (step 0), and the lanes and bars are already in place.
        val rulerWidth = remember { MeasuredMaxWidth() }
        val rulerWidthPx = if (rulerWidth.isMeasured) rulerWidth.px.toFloat().coerceAtLeast(1f) else 0f
        val gridStepMs = remember(maxMs, rulerWidthPx, rulerStyle, textMeasurer, labelGapPx) {
            if (rulerWidthPx <= 0f) {
                0
            } else {
                phaseRulerStepMs(maxMs, rulerWidthPx, labelGapPx) { tick, step ->
                    textMeasurer.measure(formatTimelineRulerLabel(tick, step, maxVisibleMs = maxMs), rulerStyle, maxLines = 1)
                        .size.width.toFloat()
                }
            }
        }
        Box(modifier = Modifier.fillMaxWidth().measureMaxWidth(rulerWidth)) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Shared time tick ruler across the top of the choreography card.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(14.dp)
                        .testTag("ciacola-$tagPrefix-phase-ruler"),
                ) {
                    if (gridStepMs > 0) {
                        PhaseRulerLabels(
                            maxMs = maxMs,
                            stepMs = gridStepMs,
                            tagPrefix = tagPrefix,
                            style = rulerStyle,
                            textMeasurer = textMeasurer,
                            widthPx = rulerWidthPx,
                        )
                    }
                }

                for (phase in listOf(SlotPhase.Exit, SlotPhase.Move, SlotPhase.Enter)) {
                    val delayMs = resolvedPhases.of(phase).delayMs ?: 0
                    val durationMs = resolvedPhases.durationMsOf(phase)
                    val accent = phaseAccentColor(phase)

                    var activeDragLabel by remember(tagPrefix, phase) { mutableStateOf<String?>(null) }
                    var activeDragAnchorPx by remember(tagPrefix, phase) { mutableIntStateOf(0) }

                    // Bar placement and drag scale, written in the layout pass from the lane's width.
                    val laneMetrics = remember(tagPrefix, phase) { PhaseLaneMetrics() }

                    Column {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(16.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(studioInsetFill())
                                .border(
                                    width = if (phase == selectedPhase) 2.dp else 1.dp,
                                    color = if (phase == selectedPhase) accent else globalColors.borders.normal.copy(alpha = 0.7f),
                                    shape = RoundedCornerShape(4.dp),
                                )
                                .semantics { selected = phase == selectedPhase }
                                .testTag("ciacola-$tagPrefix-phase-${phase.name.lowercase()}-lane"),
                        ) {
                            // Shared vertical time gridlines behind the lane bar.
                            val gridColor = globalColors.borders.normal.copy(alpha = 0.45f)
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                if (gridStepMs <= 0) return@Canvas
                                var t = gridStepMs
                                while (t < maxMs) {
                                    val gx = (t.toFloat() / maxMs.toFloat()) * size.width
                                    drawLine(
                                        color = gridColor,
                                        start = Offset(gx, 0f),
                                        end = Offset(gx, size.height),
                                        strokeWidth = 1f,
                                    )
                                    t += gridStepMs
                                }
                            }

                            val latestDelayMs by rememberUpdatedState(delayMs)
                            val latestDurationMs by rememberUpdatedState(durationMs)
                            val latestOnBegin by rememberUpdatedState(onBeginGesture)
                            val latestOnCommit by rememberUpdatedState(onCommitGesture)
                            val latestOnCancel by rememberUpdatedState(onCancelGesture)
                            val latestOnPhaseUpdated by rememberUpdatedState(onPhaseUpdated)
                            val latestOnSelected by rememberUpdatedState(onPhaseSelected)

                            Box(
                                modifier = Modifier
                                    .phaseBarPlacement(laneMetrics, delayMs, durationMs, maxMs)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(accent.copy(alpha = 0.80f))
                                    // Keyed ONLY on stable phase identity so growing maxMs never cancels drag.
                                    .pointerInput(tagPrefix, phase) {
                                        var dragBaseDelay = 0
                                        // The scale at the press: the edit itself changes the lane's scale.
                                        var dragMsPerPx = 0f
                                        var dragAccumPx = 0f
                                        var gestureOpen = false
                                        var drag: EditDrag? = null
                                        // Ends the drag; a drag that Esc cancelled leaves its gesture alone: it is gone.
                                        fun endDrag(finish: () -> Unit) {
                                            activeDragLabel = null
                                            gestureOpen = false
                                            val ended = drag?.also(EditDrags::end)
                                            drag = null
                                            if (ended?.cancelled != true) finish()
                                        }
                                        try {
                                            detectHorizontalDragGestures(
                                                onDragStart = {
                                                    dragBaseDelay = latestDelayMs
                                                    dragMsPerPx = laneMetrics.msPerPx
                                                    dragAccumPx = 0f
                                                    activeDragAnchorPx = laneMetrics.barLeftPx
                                                    activeDragLabel = "+${dragBaseDelay}ms"
                                                    gestureOpen = true
                                                    latestOnSelected(phase)
                                                    latestOnBegin(phase)
                                                    drag = EditDrags.begin()
                                                },
                                                // Back where it began: roll back, so the drag pins no value and adds no undo step.
                                                onDragEnd = {
                                                    val moved = dragAccumPx.roundToInt() != 0
                                                    endDrag(if (moved) latestOnCommit else latestOnCancel)
                                                },
                                                onDragCancel = { endDrag(latestOnCancel) },
                                                onHorizontalDrag = { change, dragAmount ->
                                                    change.consume()
                                                    // Esc rolled the gesture back: the rest of this drag changes nothing.
                                                    if (drag?.cancelled == true) {
                                                        activeDragLabel = null
                                                        return@detectHorizontalDragGestures
                                                    }
                                                    dragAccumPx += dragAmount
                                                    val nextDelay = (((dragBaseDelay + (dragAccumPx * dragMsPerPx).roundToInt()) / 5) * 5)
                                                        .coerceAtLeast(0)
                                                    activeDragAnchorPx = laneMetrics.barLeftPx
                                                    activeDragLabel = "+${nextDelay}ms"
                                                    latestOnPhaseUpdated(phase, nextDelay, null, null, true)
                                                },
                                            )
                                        } finally {
                                            if (gestureOpen) endDrag(latestOnCancel)
                                        }
                                    }
                                    .testTag("ciacola-$tagPrefix-phase-${phase.name.lowercase()}-bar"),
                            ) {
                                if (!resolvedPhases.isSpringTimed(phase)) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.CenterEnd)
                                            .width(8.dp)
                                            .fillMaxHeight()
                                            .background(Color.White.copy(alpha = 0.35f))
                                            .pointerInput(tagPrefix, phase) {
                                                var resizeBaseDur = 0
                                                var resizeMsPerPx = 0f
                                                var resizeAccumPx = 0f
                                                var gestureOpen = false
                                                var drag: EditDrag? = null
                                                fun endDrag(finish: () -> Unit) {
                                                    activeDragLabel = null
                                                    gestureOpen = false
                                                    val ended = drag?.also(EditDrags::end)
                                                    drag = null
                                                    if (ended?.cancelled != true) finish()
                                                }
                                                try {
                                                    detectHorizontalDragGestures(
                                                        onDragStart = {
                                                            resizeBaseDur = latestDurationMs
                                                            resizeMsPerPx = laneMetrics.msPerPx
                                                            resizeAccumPx = 0f
                                                            activeDragAnchorPx = laneMetrics.barLeftPx + laneMetrics.barWidthPx
                                                            activeDragLabel = "${resizeBaseDur}ms"
                                                            gestureOpen = true
                                                            latestOnBegin(phase)
                                                            drag = EditDrags.begin()
                                                        },
                                                        onDragEnd = {
                                                            val moved = resizeAccumPx.roundToInt() != 0
                                                            endDrag(if (moved) latestOnCommit else latestOnCancel)
                                                        },
                                                        onDragCancel = { endDrag(latestOnCancel) },
                                                        onHorizontalDrag = { change, dragAmount ->
                                                            change.consume()
                                                            if (drag?.cancelled == true) {
                                                                activeDragLabel = null
                                                                return@detectHorizontalDragGestures
                                                            }
                                                            resizeAccumPx += dragAmount
                                                            val nextDur = (((resizeBaseDur + (resizeAccumPx * resizeMsPerPx).roundToInt()) / 5) * 5)
                                                                .coerceAtLeast(0)
                                                            activeDragAnchorPx = laneMetrics.barLeftPx + laneMetrics.barWidthPx
                                                            activeDragLabel = "${nextDur}ms"
                                                            latestOnPhaseUpdated(phase, null, nextDur, null, true)
                                                        },
                                                    )
                                                } finally {
                                                    if (gestureOpen) endDrag(latestOnCancel)
                                                }
                                            }
                                            .testTag("ciacola-$tagPrefix-phase-${phase.name.lowercase()}-resize"),
                                    )
                                }
                            }

                            // Floating ms readout anchored ABOVE the dragged bar so the cursor never covers it.
                            // Jewel's popup container gives the native popup window rounded corners, border and
                            // shadow; a bare popup opens a square window whose corners show black. The readout
                            // never takes focus, so the drag keeps the pointer and the keys.
                            val liveLabel = activeDragLabel
                            if (liveLabel != null) {
                                val liftPx = with(density) { 26.dp.roundToPx() }
                                PopupContainer(
                                    onDismissRequest = {},
                                    horizontalAlignment = Alignment.Start,
                                    popupProperties = PopupProperties(focusable = false),
                                    popupPositionProvider = AnchorTopStartOffsetPositionProvider(
                                        IntOffset(activeDragAnchorPx.coerceAtLeast(0), -liftPx),
                                    ),
                                    modifier = Modifier.testTag("ciacola-$tagPrefix-phase-${phase.name.lowercase()}-drag-readout"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        // The phase colour marks the phase; the text uses the popup's text colour,
                                        // which reads on both the dark and the light popup background.
                                        Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(accent))
                                        Text(
                                            text = "${phase.name} $liveLabel",
                                            style = JewelTheme.typography.small.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = JewelTheme.globalColors.text.normal,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // One aligned grid of editable timings: phase, delay, duration, curve (#173).
        PhaseTimingGrid(
            phases = resolvedPhases,
            tagPrefix = tagPrefix,
            onBeginGesture = onBeginGesture,
            onCommitGesture = onCommitGesture,
            onPhaseUpdated = onPhaseUpdated,
            onCurvePresetPicked = onCurvePresetPicked,
            editTarget = editTarget,
        )
    }
}

/**
 * Places a popup's top-left corner at [offset] from its anchor's top-left corner, as a Compose
 * `Popup` with `Alignment.TopStart` and that offset does in a left-to-right layout.
 */
private data class AnchorTopStartOffsetPositionProvider(private val offset: IntOffset) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = anchorBounds.topLeft + offset
}

// The phase column fits the dot and `Enter`; each number column fits `28350 ms` (#504).
private val PhaseNameColumn = 52.dp
private val PhaseFieldColumn = InspectorFieldGridDefaults.TimeFieldWidth

/** A number column's header in [PhaseTimingGrid]: right-aligned over the column, as the numbers are. */
@Composable
private fun PhaseColumnHeader(text: String) {
    val padding = JewelTheme.textFieldStyle.metrics.contentPadding
    InfoText(
        text,
        textAlign = TextAlign.End,
        maxLines = 1,
        modifier = Modifier.width(PhaseFieldColumn).padding(end = padding.calculateRightPadding(LayoutDirection.Ltr)),
    )
}

/**
 * The phases' timings as one grid with a fixed phase column, so every delay and duration field
 * lines up whatever the phase name: delay and duration are typed, scrubbed or stepped like any
 * other ms field, and the curve sits in the last column.
 */
@Composable
private fun PhaseTimingGrid(
    phases: ResolvedPhaseTimings,
    tagPrefix: String,
    onBeginGesture: (SlotPhase) -> Unit,
    onCommitGesture: () -> Unit,
    onPhaseUpdated: (phase: SlotPhase, delayMs: Int?, durationMs: Int?, curve: Curve?, inGesture: Boolean) -> Unit,
    onCurvePresetPicked: () -> Unit,
    editTarget: Any?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Spacer(Modifier.width(PhaseNameColumn))
            // Right-aligned like the numbers below them, ending where the field's text ends.
            PhaseColumnHeader("Delay")
            PhaseColumnHeader("Duration")
            InfoText("Curve")
        }
        for (phase in listOf(SlotPhase.Exit, SlotPhase.Move, SlotPhase.Enter)) {
            val timing = phases.of(phase)
            val key = phase.name.lowercase()
            val delayMs = timing.delayMs ?: 0
            val durationMs = phases.durationMsOf(phase)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.width(PhaseNameColumn),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(phaseAccentColor(phase)))
                    Text(phase.name, style = studioLabelStyle(), color = JewelTheme.globalColors.text.normal, maxLines = 1)
                }
                InspectorNumberField(
                    label = "",
                    accessibleName = "Delay, ${phase.name}",
                    value = delayMs,
                    tag = "$tagPrefix-phase-$key-delay",
                    editTarget = editTarget,
                    onValueChange = { v, g -> onPhaseUpdated(phase, v, null, null, g) },
                    onBeginGesture = { onBeginGesture(phase) },
                    onCommitGesture = onCommitGesture,
                    suffix = "ms",
                    modifier = Modifier.width(PhaseFieldColumn),
                    textInputModifier = Modifier.studioTextInputFocus(),
                )
                InspectorNumberField(
                    label = "",
                    accessibleName = "Duration, ${phase.name}",
                    value = durationMs,
                    tag = "$tagPrefix-phase-$key-duration",
                    editTarget = editTarget,
                    enabled = !phases.isSpringTimed(phase),
                    onValueChange = { v, g -> onPhaseUpdated(phase, null, v, null, g) },
                    onBeginGesture = { onBeginGesture(phase) },
                    onCommitGesture = onCommitGesture,
                    suffix = "ms",
                    modifier = Modifier.width(PhaseFieldColumn),
                    textInputModifier = Modifier.studioTextInputFocus(),
                )
                InspectorMenuComboBox(
                    labelContent = { CurveComboLabel(curveShortLabel(timing.curve)) },
                    enabled = LocalInspectorEnabled.current,
                    modifier = Modifier.weight(1f).testTag("ciacola-$tagPrefix-phase-$key-curve"),
                    content = {
                        curvePresetItems(timing.curve) { curve ->
                            onPhaseUpdated(phase, null, null, curve, false)
                            onCurvePresetPicked()
                        }
                    },
                )
            }
        }
    }
}

/**
 * The Enter, Exit or Emphasis build behind [ref] when its plan delivers it in pieces (paragraphs,
 * words, characters, children or chart pieces); `null` for a whole-object build or any other track.
 */
internal fun DocumentTimelineController.pieceDeliveryBuild(ref: DocumentTimelineTrackRef): Build? =
    buildWithPieces(ref)?.takeIf { BuildEffectEdits.byOf(it) != DeliveryBy.Whole }

/** [pieceDeliveryBuild], and also Keyboard on whole text, which the planner types by character. */
internal fun DocumentTimelineController.buildWithPieces(ref: DocumentTimelineTrackRef): Build? {
    if (ref !is DocumentTimelineTrackRef.SlideBuildTrack || ref.trackPlan.pieces == null) return null
    val build = DocumentTimelineMutationSupport.findNodeOnSlide(store.document, ref.slideId, ref.nodeId)
        ?.builds?.getOrNull(ref.buildIndex) ?: return null
    if (build !is Build.Enter && build !is Build.Exit && build !is Build.Emphasis) return null
    return build
}

/** The Pieces line for [build], which plays as [schedule] and shows [slots]. */
internal fun deliverySummaryLabel(build: Build, schedule: PieceSchedule?, slots: List<Slot>, startTogether: Boolean): String {
    val by = BuildEffectEdits.byOf(build)
    val typing = schedule?.typing
    return deliverySummaryLabel(
        slots = slots,
        by = if (typing != null) DeliveryBy.Character else by,
        // Typing that fits a duration scales its gaps to it, so the stagger does not set them.
        stagger = pieceStaggerOf(build).takeUnless { typing?.fitsDuration == true },
        startTogether = startTogether,
        spacesItself = DocumentTimelineAxisEdits.effectOf(build) == KeyboardTyping.EFFECT_ID,
    )
}

/** The piece stagger of an Enter, Exit or Emphasis [build]; `null` when it has none (pieces start together). */
internal fun pieceStaggerOf(build: Build): Stagger? = when (build) {
    is Build.Enter -> build.stagger
    is Build.Exit -> build.stagger
    is Build.Emphasis -> build.stagger
    else -> null
}

/**
 * [deliverySummaryLabel] for the pieces in [slots], as they play. The axes of a chart are not one of its
 * series, sets or values, so they do not count. Pieces that all start at the same time play together,
 * whatever the stagger is: Appear takes no time, so its pieces do not wait for each other.
 */
internal fun deliverySummaryLabel(
    slots: List<Slot>,
    by: DeliveryBy,
    stagger: Stagger?,
    startTogether: Boolean = false,
    spacesItself: Boolean = false,
): String {
    val pieces = if (DataDelivery.isDataUnit(by)) slots.filter { it.address != ChartDelivery.AXES } else slots
    val sameStart = pieces.distinctBy { it.startMs }.size <= 1
    return deliverySummaryLabel(pieces.size, by, stagger, startTogether || sameStart, spacesItself)
}

/**
 * `5 words · together` or `5 words · 40ms cascade` for a build delivered [by] pieces. Chart and
 * table pieces with no stagger each wait for the one before: `5 rows · one after another`.
 * With [startTogether] all pieces have one start, whatever the stagger is. With [spacesItself] the
 * effect sets the gaps when the stagger has no `ms`, as Keyboard does. It does not use `totalMs`.
 */
internal fun deliverySummaryLabel(
    count: Int,
    by: DeliveryBy,
    stagger: Stagger?,
    startTogether: Boolean = false,
    spacesItself: Boolean = false,
): String {
    val one = count == 1
    val unit = when (by) {
        DeliveryBy.Paragraph -> if (one) "paragraph" else "paragraphs"
        DeliveryBy.Word -> if (one) "word" else "words"
        DeliveryBy.Character -> if (one) "character" else "characters"
        DeliveryBy.Child -> if (one) "element" else "elements"
        DeliveryBy.Series -> "series"
        DeliveryBy.Set -> if (one) "set" else "sets"
        DeliveryBy.Row -> if (one) "row" else "rows"
        DeliveryBy.Column -> if (one) "column" else "columns"
        DeliveryBy.Cell -> if (one) "cell" else "cells"
        DeliveryBy.Whole, DeliveryBy.ElementInSeries, DeliveryBy.ElementInSet -> if (one) "piece" else "pieces"
    }
    val ms = if (startTogether) 0 else stagger?.ms ?: 0
    return when {
        ms > 0 -> "$count $unit · ${ms}ms cascade"
        !startTogether && count > 1 && (spacesItself || stagger?.totalMs == null && DataDelivery.isDataUnit(by)) ->
            "$count $unit · one after another"
        else -> "$count $unit · together"
    }
}
