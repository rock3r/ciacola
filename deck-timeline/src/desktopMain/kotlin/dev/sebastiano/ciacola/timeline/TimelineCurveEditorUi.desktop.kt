@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.shortcut.HeldKeyLatch
import dev.sebastiano.ciacola.ui.shortcut.plainShortcutText
import dev.sebastiano.ciacola.ui.shortcut.releasesHeldKey
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurveEvaluator
import dev.sebastiano.ciacola.document.CurvePresetCatalog
import dev.sebastiano.ciacola.ui.InspectorChoiceControl
import dev.sebastiano.ciacola.ui.InspectorRowDefaults
import dev.sebastiano.ciacola.ui.rememberInspectorRowSegmentedStyle
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.InspectorFieldGrid
import dev.sebastiano.ciacola.ui.InspectorFieldGridDefaults
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.accessibleFocusRing
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.IconButton
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.Slider
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.theme.colorPalette
import org.jetbrains.jewel.ui.typography
import org.jetbrains.jewel.foundation.shortcut.claimKeyEvent
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isAltPressed
import dev.sebastiano.ciacola.ui.EditDrags

internal fun resolveBezierCoordinates(curve: Curve): Curve.Bezier = when (curve) {
    is Curve.Bezier -> curve
    is Curve.Preset -> CurveEvaluator.PRESET_BEZIERS[curve.name] ?: Curve.Bezier(0.42, 0.0, 0.58, 1.0)
    is Curve.Spring -> Curve.Bezier(0.42, 0.0, 0.58, 1.0)
}

private fun displayNameForDocumentCurve(curve: Curve): String = TimelineDisplayNames.curveName(curve)

/**
 * Interactive Cubic-Bezier & Spring Curve Editor wired directly to [DeckDocumentStore] via
 * explicit gesture transactions (`beginGesture` / `commitActiveGesture` / `cancelActiveGesture`).
 * [onPresetPicked] runs after a quick curve or a Preset entry was applied through [onCurveChanged]
 * (never for a drag or a typed value), so the caller can play the animation with its new curve.
 * [onBeginNudge] opens the gesture of one arrow press on a handle. Presses that belong to one undo step
 * give it the same key.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DocumentTimelineCurveEditor(
    targetKey: Any,
    curve: Curve,
    onBeginGesture: () -> Unit,
    onCommitGesture: () -> Unit,
    onCancelGesture: () -> Unit,
    onCurveChanged: (curve: Curve, inGesture: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onBeginNudge: (burst: Any) -> Unit = { onBeginGesture() },
    onPresetPicked: () -> Unit = {},
) {
    val typing = LocalPendingTextEdits.current
    fun pickPreset(preset: Curve) {
        // A quick curve takes no focus. A value typed for the old curve is saved first: saved later, it
        // would bring that curve back.
        typing?.flushAll()
        onCurveChanged(preset, false)
        onPresetPicked()
    }
    val globalColors = JewelTheme.globalColors

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("ciacola-curve-editor"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "Shape",
            style = studioLabelStyle(),
            color = globalColors.text.normal,
            // In the label column, like the rows below it.
            modifier = Modifier.padding(start = InspectorRowDefaults.LabelInset),
        )

        // Short labels for the quick buttons; the entries come from the one preset catalog.
        val quickLabels = remember {
            listOf("easeInOut" to "Ease", "linear" to "Linear", "keynote.pop" to "Pop", CurvePresetCatalog.SPRING_ID to "Spring")
        }
        val quickPresets = quickLabels.map { (id, _) -> CurvePresetCatalog.find(id) ?: error("No curve preset $id") }
        val currentEntry = CurvePresetCatalog.entryFor(curve)
        // The quick curves are a Jewel segmented control (#152): one Tab stop, and the arrows pick
        // the next or previous curve. A curve that is none of them selects no segment.
        val quickIndices = quickPresets.indices.toList()
        InspectorChoiceControl(
            options = quickIndices,
            selected = quickIndices.firstOrNull { quickPresets[it] == currentEntry },
            label = { quickLabels[it].second },
            onSelect = { pickPreset(quickPresets[it].curve) },
            modifier = Modifier.fillMaxWidth().testTag("ciacola-inspector-curve-quick"),
            controlTag = "ciacola-inspector-curve-quick",
            tag = { "ciacola-inspector-curve-${quickLabels[it].second.lowercase()}" },
            tooltip = { "${quickPresets[it].description} · ${TimelineDisplayNames.curveDetail(quickPresets[it].curve)}" },
            placeholder = CurvePresetCatalog.nameFor(curve),
            textStyle = studioLabelStyle(),
            segmentedButtonStyle = rememberInspectorRowSegmentedStyle(),
        )

        InspectorRow("Preset", labelStyle = studioLabelStyle()) {
            InspectorMenuComboBox(
                labelContent = {
                    // The same name the selected menu item shows, so the field never names a
                    // curve that is not in the list.
                    CurveComboLabel(CurvePresetCatalog.nameFor(curve), style = JewelTheme.typography.small)
                },
                enabled = LocalInspectorEnabled.current,
                modifier = Modifier
                    .weight(1f)
                    .studioActivatableControl()
                    .testTag("ciacola-inspector-curve-preset-dropdown"),
                content = { curvePresetItems(curve) { picked -> pickPreset(picked) } },
            )
        }

        if (curve is Curve.Spring) {
            SpringCurveCanvasPreview(curve = curve)
            DocumentSpringCurveControls(
                targetKey = targetKey,
                curve = curve,
                onBeginGesture = onBeginGesture,
                onCommitGesture = onCommitGesture,
                onCurveChanged = onCurveChanged,
            )
        } else {
            val bezier = resolveBezierCoordinates(curve)
            DocumentBezierCurveCanvas(
                targetKey = targetKey,
                bezier = bezier,
                label = displayNameForDocumentCurve(curve),
                onBeginGesture = onBeginGesture,
                onBeginNudge = onBeginNudge,
                onCommitGesture = onCommitGesture,
                onCancelGesture = onCancelGesture,
                onBezierChanged = { updated -> onCurveChanged(updated, true) },
            )
            DocumentBezierNumericInputsRow(
                targetKey = targetKey,
                bezier = bezier,
                onBeginGesture = onBeginGesture,
                onCommitGesture = onCommitGesture,
                onBezierChanged = { updated, inGesture -> onCurveChanged(updated, inGesture) },
            )
        }
    }
}

@Composable
private fun SpringCurveCanvasPreview(curve: Curve.Spring) {
    val globalColors = JewelTheme.globalColors
    val palette = JewelTheme.colorPalette
    val isDark = JewelTheme.isDark
    val lineColor = palette.tealOrNull(if (isDark) 6 else 5) ?: JewelTheme.globalColors.outlines.focused

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(84.dp)
            .border(1.dp, globalColors.borders.normal, RoundedCornerShape(6.dp))
            .padding(8.dp),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp)
                .testTag("ciacola-spring-curve-preview"),
        ) {
            val w = size.width.coerceAtLeast(1f)
            val h = size.height.coerceAtLeast(1f)
            val yZero = h * 0.85f
            val yOne = h * 0.22f
            val spanY = yZero - yOne

            drawLine(globalColors.borders.normal.copy(alpha = 0.45f), Offset(0f, yOne), Offset(w, yOne), strokeWidth = 1f)
            drawLine(globalColors.borders.normal.copy(alpha = 0.35f), Offset(0f, yZero), Offset(w, yZero), strokeWidth = 1f)

            val path = Path()
            val samples = 64
            for (i in 0..samples) {
                val frac = i.toFloat() / samples.toFloat()
                val v = CurveEvaluator.evaluateFraction(curve, frac)
                val px = frac * w
                val py = (yZero - v * spanY).coerceIn(0f, h)
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(path, color = lineColor, style = Stroke(width = 2.2f))
        }
    }
}

@Composable
private fun DocumentSpringCurveControls(
    targetKey: Any,
    curve: Curve.Spring,
    onBeginGesture: () -> Unit,
    onCommitGesture: () -> Unit,
    onCurveChanged: (Curve, Boolean) -> Unit,
) {
    val clampedDamping = curve.damping.coerceIn(CurveEvaluator.SPRING_MIN_DAMPING, CurveEvaluator.SPRING_MAX_DAMPING)
    val clampedStiffness = curve.stiffness.coerceIn(CurveEvaluator.SPRING_MIN_STIFFNESS, CurveEvaluator.SPRING_MAX_STIFFNESS)
    val dampingDrag = rememberSliderGesture(targetKey, onBeginGesture, onCommitGesture)
    val stiffnessDrag = rememberSliderGesture(targetKey, onBeginGesture, onCommitGesture)

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        InspectorNumberField(
            label = "Damping",
            value = clampedDamping,
            onValueChange = { next, inGesture -> onCurveChanged(curve.copy(damping = next), inGesture) },
            tag = "spring-damping",
            editTarget = targetKey,
            range = CurveEvaluator.SPRING_MIN_DAMPING..CurveEvaluator.SPRING_MAX_DAMPING,
            step = 0.05,
            decimals = 2,
            onBeginGesture = onBeginGesture,
            onCommitGesture = onCommitGesture,
            textInputModifier = Modifier.studioTextInputFocus(),
            modifier = Modifier.fillMaxWidth(),
        )
        Slider(
            enabled = LocalInspectorEnabled.current,
            value = clampedDamping.toFloat(),
            valueRange = CurveEvaluator.SPRING_MIN_DAMPING.toFloat()..CurveEvaluator.SPRING_MAX_DAMPING.toFloat(),
            onValueChange = { raw ->
                if (!dampingDrag.onChange()) return@Slider
                val snapped = (raw * 100f).roundToInt() / 100.0
                onCurveChanged(
                    curve.copy(damping = snapped.coerceIn(CurveEvaluator.SPRING_MIN_DAMPING, CurveEvaluator.SPRING_MAX_DAMPING)),
                    true,
                )
            },
            onValueChangeFinished = dampingDrag::finish,
            modifier = Modifier.fillMaxWidth().endsWithKeyFocus(dampingDrag).testTag("ciacola-inspector-damping-slider"),
        )

        InspectorNumberField(
            label = "Stiffness",
            value = clampedStiffness,
            onValueChange = { next, inGesture -> onCurveChanged(curve.copy(stiffness = next), inGesture) },
            tag = "spring-stiffness",
            editTarget = targetKey,
            range = CurveEvaluator.SPRING_MIN_STIFFNESS..CurveEvaluator.SPRING_MAX_STIFFNESS,
            step = 10.0,
            onBeginGesture = onBeginGesture,
            onCommitGesture = onCommitGesture,
            textInputModifier = Modifier.studioTextInputFocus(),
            modifier = Modifier.fillMaxWidth(),
        )
        Slider(
            enabled = LocalInspectorEnabled.current,
            value = clampedStiffness.toFloat(),
            valueRange = CurveEvaluator.SPRING_MIN_STIFFNESS.toFloat()..CurveEvaluator.SPRING_MAX_STIFFNESS.toFloat(),
            onValueChange = { raw ->
                if (!stiffnessDrag.onChange()) return@Slider
                val snapped = ((raw / 10f).roundToInt() * 10.0)
                    .coerceIn(CurveEvaluator.SPRING_MIN_STIFFNESS, CurveEvaluator.SPRING_MAX_STIFFNESS)
                onCurveChanged(curve.copy(stiffness = snapped), true)
            },
            onValueChangeFinished = stiffnessDrag::finish,
            modifier = Modifier.fillMaxWidth().endsWithKeyFocus(stiffnessDrag).testTag("ciacola-inspector-stiffness-slider"),
        )
        val settleMs = CurveEvaluator.springSettleDurationMs(clampedDamping, clampedStiffness)
        InfoText("Estimated settle: ~${settleMs}ms")
    }
}

@Composable
private fun DocumentBezierCurveCanvas(
    targetKey: Any,
    bezier: Curve.Bezier,
    label: String,
    onBeginGesture: () -> Unit,
    onBeginNudge: (burst: Any) -> Unit,
    onCommitGesture: () -> Unit,
    onCancelGesture: () -> Unit,
    onBezierChanged: (Curve.Bezier) -> Unit,
) {
    val editable = LocalInspectorEnabled.current
    val globalColors = JewelTheme.globalColors
    val palette = JewelTheme.colorPalette
    val isDark = JewelTheme.isDark
    // Grey handles on a read-only deck: they cannot be dragged there.
    val p1Color = if (editable) palette.tealOrNull(if (isDark) 6 else 5) ?: JewelTheme.globalColors.outlines.focused else globalColors.text.disabled
    val p2Color = if (editable) palette.orangeOrNull(if (isDark) 6 else 5) ?: JewelTheme.globalColors.outlines.warning else globalColors.text.disabled

    val latestBezier by rememberUpdatedState(bezier)
    val latestOnBegin by rememberUpdatedState(onBeginGesture)
    val latestOnBeginNudge by rememberUpdatedState(onBeginNudge)
    val latestOnCommit by rememberUpdatedState(onCommitGesture)
    val latestOnCancel by rememberUpdatedState(onCancelGesture)
    val latestOnChanged by rememberUpdatedState(onBezierChanged)

    // Both handles are one Tab stop (#182): the arrows nudge the active handle, Space or Enter
    // switches between P1 and P2, and Shift makes the step finer.
    var activeHandle by remember { mutableIntStateOf(0) }
    var handlesFocused by remember { mutableStateOf(false) }
    // A held arrow keeps nudging, but a held Space or Enter switches the handle only once.
    val heldKey = remember { HeldKeyLatch() }
    val nudgeBurst = remember { CurveNudgeBurst() }
    fun nudge(dx: Double, dy: Double) {
        val cur = latestBezier
        // An arrow moves one axis and keeps the other as it is. The limits are the number fields' own.
        fun moved(v: Double, by: Double, range: ClosedFloatingPointRange<Double>) =
            if (by == 0.0) v else ((v + by).coerceIn(range) * 100.0).roundToInt() / 100.0
        fun x(v: Double) = moved(v, dx, BEZIER_X_RANGE)
        fun y(v: Double) = moved(v, dy, BEZIER_Y_RANGE)
        latestOnBeginNudge(nudgeBurst.keyFor(targetKey to activeHandle))
        latestOnChanged(if (activeHandle == 0) cur.copy(x1 = x(cur.x1), y1 = y(cur.y1)) else cur.copy(x2 = x(cur.x2), y2 = y(cur.y2)))
        latestOnCommit()
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(112.dp)
            .border(1.dp, globalColors.borders.normal, RoundedCornerShape(6.dp))
            .studioActivatableFocus(Color.Transparent, onFocusedChanged = { handlesFocused = it })
            // The handles own the arrows (and Shift+arrows for finer steps), Space and Enter while
            // focused, ahead of the timeline's track traversal and play / pause.
            .releasesHeldKey(heldKey)
            .claimKeyEvent(matcher = ::isBezierHandleKey) { event ->
                val isRepeat = heldKey.isRepeat(event)
                val step = if (event.isShiftPressed) 0.01 else 0.05
                when (event.key) {
                    Key.DirectionLeft -> if (editable) nudge(-step, 0.0)
                    Key.DirectionRight -> if (editable) nudge(+step, 0.0)
                    Key.DirectionUp -> if (editable) nudge(0.0, +step)
                    Key.DirectionDown -> if (editable) nudge(0.0, -step)
                    else -> if (!isRepeat) activeHandle = 1 - activeHandle
                }
            }
            .focusable()
            .semantics {
                contentDescription = "Bezier control points, $label"
                stateDescription = "P${activeHandle + 1} active; ${plainShortcutText(Key.Spacebar)} switches"
            }
            .testTag("ciacola-bezier-handles"),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .testTag("ciacola-bezier-editor")
                .semantics {
                    contentDescription = "Cubic Bezier curve editor, $label"
                    stateDescription = "P1(${"%.2f".format(Locale.US, latestBezier.x1)}, ${"%.2f".format(Locale.US, latestBezier.y1)}), " +
                        "P2(${"%.2f".format(Locale.US, latestBezier.x2)}, ${"%.2f".format(Locale.US, latestBezier.y2)})"
                }
                // Keyed ONLY on stable targetKey (never curve coordinates) so dragging handles
                // survives recomposition and cancels cleanly on coroutine interruption.
                .pointerInput(targetKey, editable) {
                    if (!editable) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val start = latestBezier
                        // The padding belongs to the handles at the edges: they can be grabbed there too.
                        val inset = BEZIER_CANVAS_PADDING.toPx()
                        val w = (size.width - 2 * inset).coerceAtLeast(1f)
                        val h = (size.height - 2 * inset).coerceAtLeast(1f)
                        val p1Px = Offset(inset + bezierXFraction(start.x1) * w, inset + bezierYFraction(start.y1) * h)
                        val p2Px = Offset(inset + bezierXFraction(start.x2) * w, inset + bezierYFraction(start.y2) * h)
                        val dragP1 = hypot(down.position.x - p1Px.x, down.position.y - p1Px.y) <=
                            hypot(down.position.x - p2Px.x, down.position.y - p2Px.y)
                        val grabbed = if (dragP1) p1Px else p2Px
                        val startX = if (dragP1) start.x1 else start.x2
                        val startY = if (dragP1) start.y1 else start.y2
                        // The handle keeps its distance to the pointer, so it does not jump when the drag
                        // starts. Handles are placed on whole pixels.
                        val grip = down.position - Offset(grabbed.x.roundToInt().toFloat(), grabbed.y.roundToInt().toFloat())

                        var current = start
                        var completedNormally = false
                        latestOnBegin()
                        val drag = EditDrags.begin()
                        try {
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull() ?: break
                                if (!ch.pressed) {
                                    completedNormally = true
                                    break
                                }
                                ch.consume()
                                // Esc rolled the gesture back: the rest of this drag changes nothing.
                                if (drag.cancelled) continue
                                val at = ch.position - grip
                                // An axis that the pointer has not moved on keeps its exact value.
                                val nx = if (ch.position.x == down.position.x) {
                                    startX
                                } else {
                                    (((at.x - inset) / w).coerceIn(0f, 1f) * 100f).roundToInt() / 100.0
                                }
                                val ny = if (ch.position.y == down.position.y) startY else draggedBezierY(startY, (at.y - inset) / h)
                                val next = if (dragP1) start.copy(x1 = nx, y1 = ny) else start.copy(x2 = nx, y2 = ny)
                                if (next == current) continue
                                current = next
                                latestOnChanged(current)
                            }
                        } finally {
                            EditDrags.end(drag)
                            when {
                                drag.cancelled -> Unit
                                completedNormally -> latestOnCommit()
                                else -> latestOnCancel()
                            }
                        }
                    }
                }
                .padding(BEZIER_CANVAS_PADDING),
        ) {
            val active = latestBezier
            val w = size.width
            val h = size.height
            val origin = Offset(0f, bezierYFraction(0.0) * h)
            val dest = Offset(w, bezierYFraction(1.0) * h)
            val p1 = Offset(bezierXFraction(active.x1) * w, bezierYFraction(active.y1) * h)
            val p2 = Offset(bezierXFraction(active.x2) * w, bezierYFraction(active.y2) * h)

            drawLine(globalColors.borders.normal.copy(alpha = 0.45f), origin, dest, strokeWidth = 1f)
            drawLine(p1Color.copy(alpha = 0.65f), origin, p1, strokeWidth = 1.5f)
            drawLine(p2Color.copy(alpha = 0.65f), dest, p2, strokeWidth = 1.5f)

            val path = Path().apply {
                moveTo(origin.x, origin.y)
                cubicTo(p1.x, p1.y, p2.x, p2.y, dest.x, dest.y)
            }
            drawPath(path, color = globalColors.text.normal, style = Stroke(width = 2.2f))
            drawCircle(color = p1Color, radius = 5.5f, center = p1)
            drawCircle(color = p2Color, radius = 5.5f, center = p2)
        }
        BezierHandleTarget(
            tag = "ciacola-bezier-handle-p1",
            description = "Bezier control point P1, $label",
            x = latestBezier.x1,
            y = latestBezier.y1,
            accentColor = p1Color,
            ringed = handlesFocused && activeHandle == 0,
        )
        BezierHandleTarget(
            tag = "ciacola-bezier-handle-p2",
            description = "Bezier control point P2, $label",
            x = latestBezier.x2,
            y = latestBezier.y2,
            accentColor = p2Color,
            ringed = handlesFocused && activeHandle == 1,
        )
    }
}

private val BezierArrowKeys = setOf(Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown)
private val BezierSwitchKeys = setOf(Key.Spacebar, Key.Enter, Key.NumPadEnter)

/** Unmodified arrows, Shift+arrows, and unmodified Space or Enter. */
private fun isBezierHandleKey(event: KeyEvent): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    if (event.isCtrlPressed || event.isMetaPressed || event.isAltPressed) return false
    return event.key in BezierArrowKeys || (event.key in BezierSwitchKeys && !event.isShiftPressed)
}

/** One handle of the Bezier canvas: its position for assistive tech and its ring while active. */
@Composable
private fun BezierHandleTarget(
    tag: String,
    description: String,
    x: Double,
    y: Double,
    accentColor: Color,
    ringed: Boolean,
) {
    Box(
        modifier = Modifier
            .padding(BEZIER_CANVAS_PADDING)
            .bezierHandleOffset(x, y)
            .size(20.dp)
            .accessibleFocusRing(ringed, accentColor, cornerRadius = 10.dp)
            .semantics {
                contentDescription = description
                stateDescription = "X ${"%.2f".format(Locale.US, x)}, Y ${"%.2f".format(Locale.US, y)}"
            }
            .testTag(tag),
    )
}

/**
 * Centres a 20dp handle on the control point ([x], [y]) of the canvas that holds it. The canvas
 * size is the incoming max constraint, so the handle is placed in the layout pass and the editor
 * needs no subcomposition to know its size (#236).
 */
private fun Modifier.bezierHandleOffset(x: Double, y: Double): Modifier = layout { measurable, constraints ->
    val half = 10.dp
    val cx = constraints.maxWidth.toDp() * bezierXFraction(x)
    val cy = constraints.maxHeight.toDp() * bezierYFraction(y)
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) {
        placeable.placeRelative((cx - half).roundToPx(), (cy - half).roundToPx())
    }
}

/** The four control points as one aligned 2×2 grid of shared number fields (#150). */
@Composable
private fun DocumentBezierNumericInputsRow(
    /** What the curve belongs to: a typed point goes to the curve it was typed for. */
    targetKey: Any,
    bezier: Curve.Bezier,
    onBeginGesture: () -> Unit,
    onCommitGesture: () -> Unit,
    onBezierChanged: (Curve.Bezier, inGesture: Boolean) -> Unit,
) {
    val cellWidth = InspectorFieldGridDefaults.cellWidth(
        InspectorFieldGridDefaults.ShortLabelWidth,
        InspectorFieldGridDefaults.DecimalFieldWidth,
    )
    // In reading order: x1 y1 x2 y2, so two columns keep each control point on its own row.
    InspectorFieldGrid(cellCount = 4, cellWidth = cellWidth, tag = "ciacola-bezier-grid") { index ->
        val name = listOf("x1", "y1", "x2", "y2")[index]
        val value = when (index) { 0 -> bezier.x1; 1 -> bezier.y1; 2 -> bezier.x2; else -> bezier.y2 }
        InspectorNumberField(
            label = name,
            // `x1` reads as a letter and a digit; say which control point and which axis.
            accessibleName = "Control point ${index / 2 + 1} ${if (index % 2 == 0) "X" else "Y"}",
            labelWidth = InspectorFieldGridDefaults.ShortLabelWidth,
            value = value,
            onValueChange = { next, inGesture ->
                val updated = when (index) {
                    0 -> bezier.copy(x1 = next)
                    1 -> bezier.copy(y1 = next)
                    2 -> bezier.copy(x2 = next)
                    else -> bezier.copy(y2 = next)
                }
                onBezierChanged(updated, inGesture)
            },
            tag = "bezier-$name",
            editTarget = targetKey,
            range = if (index % 2 == 0) BEZIER_X_RANGE else BEZIER_Y_RANGE,
            step = 0.01,
            decimals = 2,
            onBeginGesture = onBeginGesture,
            onCommitGesture = onCommitGesture,
            textInputModifier = Modifier.studioTextInputFocus(),
            leading = null,
            modifier = Modifier.width(cellWidth),
        )
    }
}

private val BEZIER_CANVAS_PADDING = 8.dp

/** The Y values the canvas shows, from its bottom edge to its top edge. A handle beyond them stays at the edge. */
private val BEZIER_SHOWN_Y = -0.2f..1.2f

/** Where a control point's X and Y are on the canvas, as fractions from its top left. */
private fun bezierXFraction(x: Double): Float = x.toFloat().coerceIn(0f, 1f)

private fun bezierYFraction(y: Double): Float =
    (BEZIER_SHOWN_Y.endInclusive - y.toFloat().coerceIn(BEZIER_SHOWN_Y)) / (BEZIER_SHOWN_Y.endInclusive - BEZIER_SHOWN_Y.start)

/** The Y value at [fraction] of the canvas height: the inverse of [bezierYFraction]. */
private fun bezierYAt(fraction: Float): Float =
    BEZIER_SHOWN_Y.endInclusive - fraction * (BEZIER_SHOWN_Y.endInclusive - BEZIER_SHOWN_Y.start)

/**
 * The Y of a handle dragged from [start] to [fraction] of the canvas height. A handle beyond the shown
 * values is drawn at the edge: a drag that goes on past that edge does not bring its value back.
 */
private fun draggedBezierY(start: Double, fraction: Float): Double {
    val y = (bezierYAt(fraction).coerceIn(-0.4f, 1.4f) * 100f).roundToInt() / 100.0
    return when {
        start > BEZIER_SHOWN_Y.endInclusive && fraction <= 0f -> maxOf(start, y)
        start < BEZIER_SHOWN_Y.start && fraction >= 1f -> minOf(start, y)
        else -> y
    }
}

private val BEZIER_X_RANGE = 0.0..1.0
private val BEZIER_Y_RANGE = -0.6..1.6
