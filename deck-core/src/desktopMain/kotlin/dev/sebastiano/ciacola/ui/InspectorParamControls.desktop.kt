@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.DeckDisplayNames
import dev.sebastiano.ciacola.document.ParamResolver
import dev.sebastiano.ciacola.document.ParamSpec
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonElement
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Slider
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.component.TriStateCheckboxRow
import org.jetbrains.jewel.ui.typography

// Compact inspector controls shared by the Design and Animate panes, and the rows generated from
// a [ParamSpec] list (specimen parameters in Design, effect arguments in Animate).

/** Shared metrics for the flat, compact inspector chrome (Design, Theme, Issues). */
object InspectorTokens {
    val RowHeight: Dp = 24.dp
    val RowGap: Dp = 4.dp
    val Corner: Dp = 4.dp
    val SectionHorizontalPadding: Dp = 12.dp
    val SectionHeaderHeight: Dp = 30.dp
    val Caption = 11.sp
    val Body = 12.sp
    val Title = 13.sp
}

/** Unified Jewel focus/accent colour used for every selection and active state. */
@Composable
fun inspectorAccent(): Color = JewelTheme.globalColors.outlines.focused

/** WCAG AA secondary chrome label colour (≥ 4.5:1 on both dark and light inspector panels). */
fun inspectorSecondaryTextColor(isDark: Boolean): Color = studioSecondaryTextColor(isDark)

@Composable
fun inspectorSecondaryTextColor(): Color =
    inspectorSecondaryTextColor(JewelTheme.isDark)

/** Caption text style (11sp, secondary). */
@Composable
fun inspectorCaptionStyle(): TextStyle =
    JewelTheme.typography.small.copy(fontSize = InspectorTokens.Caption, fontFeatureSettings = "tnum")

/** Label / value text style (12sp, tabular figures). */
@Composable
fun inspectorBodyStyle(): TextStyle =
    JewelTheme.typography.regular.copy(fontSize = InspectorTokens.Body, fontFeatureSettings = "tnum")

/** Jewel [Tooltip] wrapper. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun InspectorTooltip(text: String, content: @Composable () -> Unit) {
    Tooltip(tooltip = { Text(text) }, content = content)
}

/**
 * 6dp modified indicator drawn before a property label. Click it to reset. When unmodified it
 * reserves the same width so value columns never shift.
 */
@Composable
fun ModifiedDot(
    modified: Boolean,
    label: String,
    tag: String,
    resolvedTestTag: String = "$tag-modified-dot",
    onReset: (() -> Unit)?,
) {
    if (!modified) {
        Spacer(Modifier.width(InspectorRowDefaults.DotColumnWidth))
        return
    }
    InspectorTooltip("$label differs from its default. Click to reset.") {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(inspectorAccent())
                .then(if (onReset != null) Modifier.clickable(enabled = LocalInspectorEnabled.current) { onReset() } else Modifier)
                .semantics {
                    role = Role.Button
                    contentDescription = "Reset $label"
                }
                .testTag(resolvedTestTag),
        )
    }
}

/**
 * One 24dp row pairing a small, tactile slider with its numeric readout (opacity, font axes).
 * Slider drags are coalesced into one gesture by the caller. The readout is [valueText] followed by
 * [valueUnit], drawn as [InspectorNumberText] so it reads like every number field: format both with
 * an [InspectorNumberFormat]. While a drag runs, [dragValueText], when given, formats the dragged value.
 *
 * Esc or Undo can roll the gesture back while the button is still down ([EditDrags]). The slider
 * then shows the caller's value again, the rest of the drag changes nothing, and the release does
 * not call [onGestureEnd].
 *
 * A key edit also ends when the slider or its window loses focus ([endsKeyEditOnFocusLoss]), and an
 * open edit ends when [editTarget], what the row edits, changes: a key held while another element is
 * selected must not write the first element's value to the second.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CompactSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueText: String,
    tagPrefix: String,
    modified: Boolean,
    onReset: (() -> Unit)?,
    onGestureStart: () -> Unit,
    onChange: (Float) -> Unit,
    onGestureEnd: () -> Unit,
    labelWidth: Dp = 72.dp,
    valueUnit: String = "",
    dragValueText: ((Float) -> String)? = null,
    editTarget: Any? = null,
) {
    val clampedExternal = value.coerceIn(valueRange.start, valueRange.endInclusive)
    var drag by remember(tagPrefix, editTarget) { mutableStateOf<EditDrag?>(null) }
    var pointerPressed by remember(tagPrefix, editTarget) { mutableStateOf(false) }
    val keys = remember { SliderKeys() }
    val interactions = remember(tagPrefix) { DragTrackingInteractionSource() }
    // The drag's own value. At rest the slider shows the caller's value, read here and in the
    // change callback, so composition never writes this state back (#228).
    var local by remember(tagPrefix, editTarget) { mutableFloatStateOf(clampedExternal) }
    val latestExternal by rememberUpdatedState(clampedExternal)
    StudioCompositionProbe.composed(StudioCompositionProbe.CompactSliderRow)
    val latestStart by rememberUpdatedState(onGestureStart)
    val latestEnd by rememberUpdatedState(onGestureEnd)
    // A cancelled drag's gesture is already gone: it ends without committing.
    fun endDrag() {
        val ended = drag ?: return
        drag = null
        EditDrags.end(ended)
        if (!ended.cancelled) latestEnd()
    }
    DisposableEffect(tagPrefix, editTarget) {
        onDispose { endDrag() }
    }
    val live = drag?.takeUnless { it.cancelled } != null
    InspectorRow(
        label = label,
        modifier = Modifier.height(InspectorTokens.RowHeight),
        labelStyle = inspectorBodyStyle(),
        labelWidth = labelWidth,
        leading = { ModifiedDot(modified = modified, label = label, tag = "ciacola-$tagPrefix", onReset = onReset) },
    ) {
        Slider(
            enabled = LocalInspectorEnabled.current,
            value = if (live) local else clampedExternal,
            valueRange = valueRange,
            onValueChange = { raw ->
                val current = drag
                if (current == null && !pointerPressed && abs(raw - latestExternal) < 1e-5f) return@Slider
                if (current == null) {
                    latestStart()
                    drag = EditDrags.begin()
                } else if (current.cancelled) {
                    return@Slider
                }
                local = raw
                onChange(raw)
            },
            onValueChangeFinished = {
                // Keep a single transaction open for the entire physical pointer press even if
                // Slider internally hands off between its tap and drag modifiers mid-press.
                if (!pointerPressed) endDrag()
            },
            interactionSource = interactions,
            modifier = Modifier
                .weight(1f)
                .height(InspectorTokens.RowHeight)
                .pointerInput(tagPrefix, editTarget) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        pointerPressed = true
                        try {
                            do {
                                val event = awaitPointerEvent(pass = PointerEventPass.Final)
                            } while (event.changes.any { it.pressed })
                        } finally {
                            pointerPressed = false
                            // A slider drag still applies its last moves after the release, then
                            // ends itself in `onValueChangeFinished`. Ending here would open a
                            // second gesture for those moves: one drag, two undo steps.
                            if (!interactions.dragging) endDrag()
                        }
                    }
                }
                .endsKeyEditOnFocusLoss(keys) { if (!pointerPressed) endDrag() }
                .testTag("ciacola-$tagPrefix-slider"),
        )
        InspectorNumberText(
            text = if (live && dragValueText != null) dragValueText(local) else valueText,
            unit = valueUnit,
            enabled = LocalInspectorEnabled.current,
            modifier = Modifier.width(48.dp),
            tag = "ciacola-$tagPrefix-value",
        )
    }
}

/**
 * The slider's interaction source, which also knows whether the slider's drag is running. It learns
 * it when the drag starts or stops, not one frame later as a collected flow would.
 */
private class DragTrackingInteractionSource(
    private val delegate: MutableInteractionSource = MutableInteractionSource(),
) : MutableInteractionSource by delegate {
    var dragging: Boolean = false
        private set

    override suspend fun emit(interaction: Interaction) {
        track(interaction)
        delegate.emit(interaction)
    }

    override fun tryEmit(interaction: Interaction): Boolean {
        track(interaction)
        return delegate.tryEmit(interaction)
    }

    private fun track(interaction: Interaction) {
        when (interaction) {
            is DragInteraction.Start -> dragging = true
            is DragInteraction.Stop, is DragInteraction.Cancel -> dragging = false
        }
    }
}

fun snapSliderValue(
    raw: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    step: Float?,
): Float {
    val clamped = raw.coerceIn(valueRange.start, valueRange.endInclusive)
    if (step == null || step <= 0f) return clamped
    val steps = ((clamped - valueRange.start) / step).roundToInt()
    return (valueRange.start + steps * step).coerceIn(valueRange.start, valueRange.endInclusive)
}

fun formatSteppedFloatLabel(value: Float, step: Float?): String {
    if (step != null && step >= 1f && step % 1f == 0f) {
        return "%.0f".format(java.util.Locale.US, value)
    }
    return "%.2f".format(java.util.Locale.US, value)
}

/**
 * Compact 24dp slider row (label · slider · readout) backed by one coalesced gesture: a drag opens
 * it with [onBeginGesture], emits each snapped value once with `inGesture = true`, and closes it
 * with [onCommitGesture]. `Reset` is the modified dot.
 */
@Composable
fun SteppedSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueLabel: String,
    tagPrefix: String,
    onChanged: (value: Float, inGesture: Boolean) -> Unit,
    onReset: (() -> Unit)?,
    onBeginGesture: () -> Unit,
    onCommitGesture: () -> Unit,
    step: Float? = null,
    formatValue: ((Float) -> String)? = null,
    modified: Boolean = false,
) {
    val clampedExternal = snapSliderValue(value, valueRange, step)
    var lastEmitted by remember(tagPrefix) { mutableStateOf(clampedExternal) }
    CompactSliderRow(
        label = label,
        value = clampedExternal,
        valueRange = valueRange,
        valueText = valueLabel,
        dragValueText = formatValue?.let { format -> { raw: Float -> format(snapSliderValue(raw, valueRange, step)) } },
        tagPrefix = tagPrefix,
        modified = modified,
        onReset = onReset,
        onGestureStart = {
            lastEmitted = clampedExternal
            onBeginGesture()
        },
        onChange = { raw ->
            val snapped = snapSliderValue(raw, valueRange, step)
            if (snapped != lastEmitted) {
                lastEmitted = snapped
                onChanged(snapped, true)
            }
        },
        onGestureEnd = onCommitGesture,
    )
}

/** What a row shows when the edited elements have different values. */
private const val MIXED = "Mixed"

/** Where [ParamSpecRows] reads modified state and writes edits: a specimen's params, a build's args. */
interface ParamRowEditor {
    fun isModified(name: String): Boolean
    fun setFloat(spec: ParamSpec.FloatParam, value: Float, inGesture: Boolean)
    fun setInt(spec: ParamSpec.IntParam, value: Int, inGesture: Boolean)
    fun setBoolean(spec: ParamSpec.BooleanParam, value: Boolean)
    fun setChoice(spec: ParamSpec.ChoiceParam, value: String)
    fun setString(spec: ParamSpec.StringParam, value: String)
    fun reset(name: String)
    fun beginGesture(label: String)
    fun commitGesture()

    /** A text parameter's field gained or lost focus (so shortcuts stay out of typing). */
    fun onTextFocusChanged(focused: Boolean) {}
}

/**
 * One row per [specs] entry, reading the current values from [values]: sliders for numbers (uniform
 * scale first), a checkbox, a choice dropdown and a text field. Colour parameters use [colorRow]
 * and are skipped without one. [resetKey] identifies what the values belong to, so a text field
 * picks up a new value when the selection changes. Test tags are `ciacola-<tagPrefix>-<name>`.
 *
 * With [numericFields], numbers are typed fields instead of sliders ([NumericParamRow]): drag the
 * label to scrub, with the unit after the value (field tags are `ciacola-scrub-*-<tagPrefix>-<name>`).
 * [textInputModifier] goes on those fields' text input, for hosts that track text focus.
 *
 * [mixed] names the parameters whose value differs between the edited elements: those rows (sliders
 * aside) show `Mixed` in place of the value, and an edit replaces it for all of them.
 */
@Composable
fun ParamSpecRows(
    specs: List<ParamSpec<*>>,
    values: Map<String, JsonElement>,
    editor: ParamRowEditor,
    tagPrefix: String,
    resetKey: Any?,
    colorRow: (@Composable (spec: ParamSpec.ColorParam, raw: JsonElement?, modified: Boolean) -> Unit)? = null,
    numericFields: Boolean = false,
    textInputModifier: Modifier = Modifier,
    mixed: Set<String> = emptySet(),
) {
    val ordered = specs.sortedBy { if (it is ParamSpec.FloatParam && it.isUniform) 0 else 1 }
    for (spec in ordered) {
        val isMixed = spec.name in mixed
        if (numericFields && (spec is ParamSpec.FloatParam || spec is ParamSpec.IntParam)) {
            NumericParamRow(spec, values[spec.name], editor, "$tagPrefix-${spec.name}", resetKey, textInputModifier, isMixed)
            continue
        }
        when (spec) {
            is ParamSpec.FloatParam -> {
                val resolved = ParamResolver.resolve(spec, values[spec.name]).value
                SteppedSliderRow(
                    label = spec.label,
                    value = resolved,
                    valueRange = spec.range,
                    valueLabel = formatSteppedFloatLabel(resolved, spec.step),
                    tagPrefix = "$tagPrefix-${spec.name}",
                    step = spec.step,
                    formatValue = { formatSteppedFloatLabel(it, spec.step) },
                    onChanged = { v, inTx -> editor.setFloat(spec, v, inTx) },
                    onReset = { editor.reset(spec.name) },
                    onBeginGesture = { editor.beginGesture("Adjust ${spec.label}") },
                    onCommitGesture = editor::commitGesture,
                    modified = editor.isModified(spec.name),
                )
            }
            is ParamSpec.IntParam -> {
                val resolved = ParamResolver.resolve(spec, values[spec.name]).value
                SteppedSliderRow(
                    label = spec.label,
                    value = resolved.toFloat(),
                    valueRange = spec.range.first.toFloat()..spec.range.last.toFloat(),
                    valueLabel = "$resolved",
                    tagPrefix = "$tagPrefix-${spec.name}",
                    step = spec.step.coerceAtLeast(1).toFloat(),
                    formatValue = { "${it.roundToInt()}" },
                    onChanged = { v, inTx -> editor.setInt(spec, v.roundToInt(), inTx) },
                    onReset = { editor.reset(spec.name) },
                    onBeginGesture = { editor.beginGesture("Adjust ${spec.label}") },
                    onCommitGesture = editor::commitGesture,
                    modified = editor.isModified(spec.name),
                )
            }
            is ParamSpec.BooleanParam -> {
                val resolved = ParamResolver.resolve(spec, values[spec.name]).value
                // The checkbox starts in the label column, like every other row's label.
                Row(
                    modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(InspectorRowDefaults.Gap),
                ) {
                    ModifiedDot(editor.isModified(spec.name), spec.label, "ciacola-$tagPrefix-${spec.name}") { editor.reset(spec.name) }
                    TriStateCheckboxRow(
                        text = spec.label,
                        state = if (isMixed) ToggleableState.Indeterminate else ToggleableState(resolved),
                        onClick = { editor.setBoolean(spec, isMixed || !resolved) },
                        enabled = LocalInspectorEnabled.current,
                        textStyle = inspectorBodyStyle(),
                        modifier = Modifier.testTag("ciacola-$tagPrefix-${spec.name}"),
                    )
                }
            }
            is ParamSpec.ColorParam -> {
                colorRow?.invoke(spec, values[spec.name], editor.isModified(spec.name))
            }
            is ParamSpec.ChoiceParam -> {
                val resolved = ParamResolver.resolve(spec, values[spec.name]).value
                // The shared row: label in the label column, control from the same x as every other row (#516).
                InspectorRow(
                    label = spec.label,
                    labelStyle = inspectorBodyStyle(),
                    modifier = Modifier.height(InspectorTokens.RowHeight),
                    leading = { ModifiedDot(editor.isModified(spec.name), spec.label, "ciacola-$tagPrefix-${spec.name}") { editor.reset(spec.name) } },
                ) {
                    InspectorMenuComboBox(
                        labelContent = { Text(if (isMixed) MIXED else DeckDisplayNames.tokenDisplayName(resolved), style = inspectorBodyStyle()) },
                        enabled = LocalInspectorEnabled.current,
                        modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-$tagPrefix-${spec.name}"),
                        content = {
                            for (choice in spec.choices) {
                                selectableItem(
                                    selected = !isMixed && resolved == choice,
                                    onClick = { editor.setChoice(spec, choice) },
                                ) { Text(DeckDisplayNames.tokenDisplayName(choice), style = inspectorBodyStyle()) }
                            }
                        },
                    )
                }
            }
            is ParamSpec.StringParam -> {
                // Each [resetKey] has its own field, which saves its text to its own [editor] when it goes.
                key(resetKey) { StringParamRow(spec, values[spec.name], editor, "$tagPrefix-${spec.name}", isMixed) }
            }
        }
    }
}

/**
 * A text parameter's row. Leaving the field, or removing it (the selection moved), saves what was
 * typed, and Esc puts the value back. Until something is typed the field follows the value, also while
 * it has the focus. With
 * [mixed] there is no one value: the field is empty over a `Mixed` placeholder.
 */
@Composable
private fun StringParamRow(spec: ParamSpec.StringParam, raw: JsonElement?, editor: ParamRowEditor, tagPrefix: String, mixed: Boolean) {
    val resolved = if (mixed) "" else ParamResolver.resolve(spec, raw).value
    val tfState = rememberTextFieldState(initialText = resolved)
    var fieldFocused by remember { mutableStateOf(false) }
    // The value the field last showed or saved: any other text was typed since.
    var shown by remember { mutableStateOf(resolved) }
    fun typed(): Boolean = tfState.text.toString().let { it != shown && it != resolved }
    fun show() {
        if (tfState.text.toString() != resolved) tfState.setTextAndPlaceCursorAtEnd(resolved)
        shown = resolved
    }
    fun save() {
        if (!typed()) return
        val text = tfState.text.toString()
        shown = text
        editor.setString(spec, text)
    }
    // While the author is typing, an outside change to the value waits until the field loses focus
    // instead of replacing the text (#202).
    LaunchedEffect(resolved, fieldFocused) { if (!fieldFocused || !typed()) show() }
    val latestDispose by rememberUpdatedState({
        if (fieldFocused) editor.onTextFocusChanged(false)
        save()
    })
    DisposableEffect(Unit) { onDispose { latestDispose() } }
    // Undo from the App Bar or a menu while typing here puts the value back, as `⌘Z` in the
    // field does. Redo and leaving the deck save the typed value first, as leaving the field would.
    RegisterPendingTextEdit(
        flush = { if (fieldFocused) save() },
        revert = {
            val typed = fieldFocused && typed()
            if (typed) show()
            typed
        },
    )
    InspectorRow(
        label = spec.label,
        labelStyle = inspectorBodyStyle(),
        leading = { ModifiedDot(editor.isModified(spec.name), spec.label, "ciacola-$tagPrefix") { editor.reset(spec.name) } },
    ) {
        TextField(
            enabled = LocalInspectorEnabled.current,
            state = tfState,
            placeholder = if (mixed) ({ Text(MIXED, modifier = Modifier.testTag("ciacola-$tagPrefix-placeholder")) }) else null,
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { st ->
                    fieldFocused = st.isFocused
                    editor.onTextFocusChanged(st.isFocused)
                    if (!st.isFocused) save()
                }
                // With nothing typed, the pane keeps Esc. A held Esc does not go on to the pane.
                .shortcut(StudioActions.Cancel, enabled = typed(), repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { show() }
                .trackAuthoringTextInputFocus()
                .semantics { contentDescription = spec.label }
                .testTag("ciacola-$tagPrefix"),
        )
    }
}
