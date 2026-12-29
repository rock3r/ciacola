@file:OptIn(ExperimentalJewelApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.sebastiano.ciacola.ui

import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.icon.IconKey
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import org.jetbrains.jewel.ui.theme.textFieldStyle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.claimKeyEvent
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import org.jetbrains.jewel.foundation.shortcut.shortcut
import dev.sebastiano.ciacola.document.EditBurst
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.releasesHeldKey

/** Result of parsing what the user typed into an [InspectorNumberField]. */
sealed interface NumberFieldInput {
    data class Valid(val value: Double) : NumberFieldInput
    data class OutOfRange(val value: Double) : NumberFieldInput
    data object Invalid : NumberFieldInput
}

/**
 * Accepts [next] only when it is a plausible partial number: digits, a single leading `-` when
 * [allowNegative], and with [decimals] one point followed by at most that many digits. Anything else
 * keeps [previous], so a stray keystroke can never be spliced into the number. The whole part takes at
 * most [maxDigits] digits; the sign does not count.
 */
fun sanitizeNumberEdit(
    previous: String,
    next: String,
    allowNegative: Boolean,
    decimals: Int,
    maxDigits: Int = DEFAULT_NUMBER_FIELD_DIGITS,
): String {
    val body = if (allowNegative && next.startsWith('-')) next.drop(1) else next
    val whole = body.substringBefore('.')
    val fraction = if ('.' in body) body.substringAfter('.') else null
    if (whole.length > maxDigits || !whole.all { it.isDigit() }) return previous
    if (fraction != null && (decimals == 0 || fraction.length > decimals || !fraction.all { it.isDigit() })) return previous
    return next
}

/** Parses typed text against [range]: a number inside it, outside it, or not a number. */
fun parseNumberInput(text: String, range: ClosedFloatingPointRange<Double>): NumberFieldInput {
    val parsed = text.trim().toDoubleOrNull() ?: return NumberFieldInput.Invalid
    return if (parsed in range) NumberFieldInput.Valid(parsed) else NumberFieldInput.OutOfRange(parsed)
}

/** A drag or arrow-key step multiplier: `Shift` ×10, `Alt` ×0.1. */
fun scrubMultiplier(shift: Boolean, alt: Boolean): Double = when {
    shift -> 10.0
    alt -> 0.1
    else -> 1.0
}

/** How many whole-part digits a numeric field accepts unless its caller asks for more. */
const val DEFAULT_NUMBER_FIELD_DIGITS: Int = 7

/** [InspectorNumberField] for whole numbers, such as milliseconds. */
@Composable
fun InspectorNumberField(
    value: Int,
    onValueChange: (value: Int, inGesture: Boolean) -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    label: String = "",
    accessibleName: String = label,
    labelWidth: Dp = InspectorRowDefaults.LabelWidth,
    step: Int = 10,
    range: IntRange = 0..20_000,
    suffix: String = "",
    enabled: Boolean = true,
    mixed: Boolean = false,
    textInputModifier: Modifier = Modifier,
    onBeginGesture: () -> Unit = {},
    onCommitGesture: () -> Unit = {},
    leading: (@Composable () -> Unit)? = InspectorRowDefaults.EmptyLeading,
    editTarget: Any? = null,
    scrubLink: NumberScrubLink? = null,
    format: InspectorNumberFormat = InspectorNumberFormat(unit = suffix),
) = InspectorNumberField(
    value = value.toDouble(),
    onValueChange = { v, inGesture -> onValueChange(v.roundToInt(), inGesture) },
    tag = tag,
    modifier = modifier,
    label = label,
    accessibleName = accessibleName,
    labelWidth = labelWidth,
    step = step.toDouble(),
    range = range.first.toDouble()..range.last.toDouble(),
    enabled = enabled,
    mixed = mixed,
    textInputModifier = textInputModifier,
    onBeginGesture = onBeginGesture,
    onCommitGesture = onCommitGesture,
    leading = leading,
    editTarget = editTarget,
    scrubLink = scrubLink,
    format = format.copy(decimals = 0),
)

/**
 * The Design and Animate panes' one numeric field (#150): a 24dp field with right-aligned tabular
 * digits and an optional unit [suffix], that stretches to the room it gets and never goes below
 * [MIN_FIELD_WIDTH] or the width its widest value and suffix need (up to five digits), so every
 * field in a pane lines up in one column and a five-digit value never clips.
 *
 * - Typing: focusing selects the value, so typing replaces it; `Enter` or focus loss commits, `Esc`
 *   reverts and leaves. An out-of-range or non-numeric entry is never clamped into the document:
 *   `Enter` keeps focus and flags the error, and leaving reverts. A typed entry always goes to the
 *   element it was typed for, also when the selection changes or the field goes away first.
 * - Scrubbing: drag the [label] sideways (it shows a horizontal resize cursor). `Shift` ×10,
 *   `Alt` ×0.1. The speed comes from [scrubUnitsPerDp]: a quarter step per dp, and for a small
 *   whole-number range (a count) about one unit per 8dp. Each drag is one gesture:
 *   [onBeginGesture], changes with `inGesture = true`, then [onCommitGesture], so it undoes in one
 *   step. Esc during the drag cancels it ([NumberFieldScrubs.cancel]): the host rolls the gesture
 *   back, and the rest of the drag changes nothing. A press and drag inside the field selects text,
 *   as in any text field; it never scrubs. A field whose label is drawn by its host (an
 *   [InspectorRow] label, say) scrubs from that label through [scrubLink] and
 *   [Modifier.numberScrubLabel].
 * - Stepping: `Up` / `Down` by [step], with the same modifiers, and at least by [smallestStep]. Each
 *   step is an edit of its own (`inGesture = false`), but a held arrow, or presses less than a second
 *   apart, undo in one step: the field makes them in one [EditBurst].
 * - The host may save another value than the one it gets, for example rounded to half units. After each
 *   typed entry or step the field shows the value that the host has then.
 * - With [mixed] (the value differs across a multi-selection) the field is empty with a `Mixed`
 *   placeholder: leaving it empty changes nothing, and a typed or stepped value applies to all.
 *
 * [textInputModifier] goes on the text input, for hosts that track text focus (such as the timeline,
 * which yields its shortcuts while the user types).
 *
 * For a field that edits several elements at once, [onNudge] takes drags and arrow steps as a change
 * from where the gesture started (`delta`), so each element moves by the same amount and keeps its
 * own value; typed entries still set every element through [onValueChange]. [leading] goes before the
 * label (a modified dot), [onReset] runs on a right-click, [placeholder] replaces `Mixed` and
 * [trimTrailingZeros] shows `12.5` and `100` rather than `12.50` and `100.00`. [maxDigits] caps the
 * whole part of a typed number; raise it only for a field whose [range] needs more digits.
 *
 * [format] says how the value reads: its decimals, its unit and whether trailing zeros go. It
 * defaults to [decimals], [suffix] and [trimTrailingZeros]; the Design tab passes one of the shared
 * [InspectorNumberFormat]s instead, so a value that means the same thing reads the same everywhere.
 *
 * [labelIcon], when set, is drawn in place of the [label] text: a Jewel icon for a field whose short
 * label is a symbol, such as Rotation. The [label] still names the field and is the icon's tooltip
 * when there is no [tooltip]; the icon scrubs as the text label does.
 *
 * [smallestStep] is the smallest change that the host saves, when that is more than the last decimal the
 * field shows. Without it, an `Alt` step would round back to the same value.
 *
 * [accessibleName] is what a screen reader says for the field. It is the [label] unless the caller
 * gives another one, and it is required when the field has no label of its own: a table cell passes
 * its column and row, such as `Delay, Exit`.
 *
 * [editTarget] names what the field edits (a track, a loop, an element). When it changes while the
 * field holds a typed edit, the edit goes to the old target and the field then shows the new one, also
 * when both have the same value. Without it, only a change of [value] or [mixed] tells the field.
 * A label drag in progress changes nothing more while the field shows another target.
 */
@Composable
fun InspectorNumberField(
    value: Double,
    onValueChange: (value: Double, inGesture: Boolean) -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    label: String = "",
    accessibleName: String = label,
    labelWidth: Dp = InspectorRowDefaults.LabelWidth,
    step: Double = 1.0,
    range: ClosedFloatingPointRange<Double> = 0.0..20_000.0,
    decimals: Int = 0,
    suffix: String = "",
    enabled: Boolean = true,
    mixed: Boolean = false,
    textInputModifier: Modifier = Modifier,
    onBeginGesture: () -> Unit = {},
    onCommitGesture: () -> Unit = {},
    onNudge: ((delta: Double, inGesture: Boolean) -> Unit)? = null,
    placeholder: String = "Mixed",
    trimTrailingZeros: Boolean = false,
    tooltip: String? = null,
    leading: (@Composable () -> Unit)? = InspectorRowDefaults.EmptyLeading,
    onReset: (() -> Unit)? = null,
    onFocusChanged: (Boolean) -> Unit = {},
    editTarget: Any? = null,
    scrubLink: NumberScrubLink? = null,
    maxDigits: Int = DEFAULT_NUMBER_FIELD_DIGITS,
    format: InspectorNumberFormat = InspectorNumberFormat(unit = suffix, decimals = decimals, trimTrailingZeros = trimTrailingZeros),
    labelIcon: IconKey? = null,
    smallestStep: Double? = null,
) {
    // A field with an edit target gets callbacks that stay the same while the target does. A host that
    // recomposes with new callbacks but the same value (each move of a drag elsewhere) then recomposes
    // nothing in the field. The callbacks run only on input, so they are read when they run. Each
    // target keeps its own, so a typed entry held across a target change still goes to the old target.
    val callbacks = if (editTarget != null) {
        val held = remember(editTarget) { NumberFieldCallbacks(editTarget, onValueChange, onBeginGesture, onCommitGesture, onNudge, onReset, onFocusChanged) }
        SideEffect { held.update(onValueChange, onBeginGesture, onCommitGesture, onNudge, onReset, onFocusChanged) }
        held
    } else {
        null
    }
    InspectorNumberFieldContent(
        value = value,
        onValueChange = callbacks?.valueChange ?: onValueChange,
        tag = tag,
        modifier = modifier,
        label = label,
        accessibleName = accessibleName,
        labelWidth = labelWidth,
        step = step,
        // The bounds, not the range: a range is compared by identity, and callers often build a new one.
        rangeStart = range.start,
        rangeEnd = range.endInclusive,
        enabled = enabled,
        mixed = mixed,
        textInputModifier = textInputModifier,
        onBeginGesture = callbacks?.beginGesture ?: onBeginGesture,
        onCommitGesture = callbacks?.commitGesture ?: onCommitGesture,
        onNudge = if (onNudge == null) null else callbacks?.nudge ?: onNudge,
        placeholder = placeholder,
        tooltip = tooltip,
        leading = leading,
        onReset = if (onReset == null) null else callbacks?.reset ?: onReset,
        onFocusChanged = callbacks?.focusChanged ?: onFocusChanged,
        editTarget = callbacks?.target ?: editTarget,
        scrubLink = scrubLink,
        maxDigits = maxDigits,
        format = format,
        labelIcon = labelIcon,
        smallestStep = smallestStep,
    )
}

/** The latest callbacks a host gave an [InspectorNumberField] for one edit target, behind stable lambdas. */
private class NumberFieldCallbacks(
    /** The target as first seen: an equal target is passed on as this instance, since `Any?` compares by identity. */
    val target: Any,
    private var onValueChange: (Double, Boolean) -> Unit,
    private var onBeginGesture: () -> Unit,
    private var onCommitGesture: () -> Unit,
    private var onNudge: ((Double, Boolean) -> Unit)?,
    private var onReset: (() -> Unit)?,
    private var onFocusChanged: (Boolean) -> Unit,
) {
    fun update(
        onValueChange: (Double, Boolean) -> Unit,
        onBeginGesture: () -> Unit,
        onCommitGesture: () -> Unit,
        onNudge: ((Double, Boolean) -> Unit)?,
        onReset: (() -> Unit)?,
        onFocusChanged: (Boolean) -> Unit,
    ) {
        this.onValueChange = onValueChange
        this.onBeginGesture = onBeginGesture
        this.onCommitGesture = onCommitGesture
        this.onNudge = onNudge
        this.onReset = onReset
        this.onFocusChanged = onFocusChanged
    }

    val valueChange: (Double, Boolean) -> Unit = { v, inGesture -> onValueChange(v, inGesture) }
    val beginGesture: () -> Unit = { onBeginGesture() }
    val commitGesture: () -> Unit = { onCommitGesture() }
    val nudge: (Double, Boolean) -> Unit = { delta, inGesture -> onNudge?.invoke(delta, inGesture) }
    val reset: () -> Unit = { onReset?.invoke() }
    val focusChanged: (Boolean) -> Unit = { onFocusChanged(it) }
}

@Composable
private fun InspectorNumberFieldContent(
    value: Double,
    onValueChange: (value: Double, inGesture: Boolean) -> Unit,
    tag: String,
    modifier: Modifier,
    label: String,
    accessibleName: String,
    labelWidth: Dp,
    step: Double,
    rangeStart: Double,
    rangeEnd: Double,
    enabled: Boolean,
    mixed: Boolean,
    textInputModifier: Modifier,
    onBeginGesture: () -> Unit,
    onCommitGesture: () -> Unit,
    onNudge: ((delta: Double, inGesture: Boolean) -> Unit)?,
    placeholder: String,
    tooltip: String?,
    leading: (@Composable () -> Unit)?,
    onReset: (() -> Unit)?,
    onFocusChanged: (Boolean) -> Unit,
    editTarget: Any?,
    scrubLink: NumberScrubLink?,
    maxDigits: Int,
    format: InspectorNumberFormat,
    labelIcon: IconKey?,
    smallestStep: Double?,
) {
    require(accessibleName.isNotBlank()) {
        "InspectorNumberField '$tag' has no label, so it needs an accessibleName such as \"Delay, Exit\""
    }
    StudioCompositionProbe.composed(StudioCompositionProbe.InspectorNumberField, tag)
    val range = remember(rangeStart, rangeEnd) { rangeStart..rangeEnd }
    val isEnabled = enabled && LocalInspectorEnabled.current
    val colors = JewelTheme.globalColors
    val focusManager = LocalFocusManager.current
    val latestValue by rememberUpdatedState(value)
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestMixed by rememberUpdatedState(mixed)
    val latestBegin by rememberUpdatedState(onBeginGesture)
    val latestCommit by rememberUpdatedState(onCommitGesture)
    val latestNudge by rememberUpdatedState(onNudge)
    val latestReset by rememberUpdatedState(onReset)
    // The scrub handler outlives recompositions, so it reads the bounds and step through these.
    // The bounds as the field shows them, so typing the shown minimum or maximum is accepted.
    val latestRange by rememberUpdatedState(format.snapRange(range))
    val latestStep by rememberUpdatedState(step)
    val latestEditTarget by rememberUpdatedState(editTarget)
    val unit = 10.0.pow(-format.decimals)
    val latestUnit by rememberUpdatedState(unit)
    val latestUnitText by rememberUpdatedState(format.unit)
    val latestDecimals by rememberUpdatedState(format.decimals)
    val latestMaxDigits by rememberUpdatedState(maxDigits)

    // Divides by a whole power of ten: `3 * 0.1` is 0.30000000000000004, `3 / 10.0` is 0.3.
    fun round(v: Double): Double = (v / latestUnit).roundToLong() / 10.0.pow(latestDecimals)
    fun snap(v: Double): Double = round(v).coerceIn(latestRange.start, latestRange.endInclusive)
    fun format(v: Double): String = format.format(v)
    fun shown(v: Double) = if (latestMixed) "" else format(v)

    val field = remember(tag) { TextFieldState(shown(value)) }
    // Shows [text] with the caret at the end, or all of it selected. This is the field showing a value,
    // not the user typing, so the text field's own undo history starts again from it.
    fun show(text: String, selectAll: Boolean) {
        field.edit {
            if (asCharSequence().toString() != text) replace(0, length, text)
            selection = if (selectAll) TextRange(0, text.length) else TextRange(text.length)
        }
        field.undoState.clearHistory()
    }
    var focused by remember(tag) { mutableStateOf(false) }
    var invalid by remember(tag) { mutableStateOf(false) }
    // The click that focuses the field moves the caret (on press and again on release). Unless the
    // user edits or steps first, that release selects the value again, so typing replaces it.
    var selectAllOnNextCaret by remember(tag) { mutableStateOf(false) }
    // Whether the text holds an edit that is not committed yet. Until it does, the field follows the
    // value (an undo, a stage drag) even while focused, and leaving it commits nothing.
    var edited by remember(tag) { mutableStateOf(false) }
    // Who the pending edit was typed for. The selection can change while the field holds an edit
    // (a stage click, a timeline click), and the field can leave the composition before it hears
    // that it lost focus: the edit still goes, once, to the element it was typed for.
    val pending = remember(tag) { PendingEdit() }
    // Counts the typed entries and steps given to the host. The host can round one to the value it already
    // had. Then `value` does not change, so this makes the field show what was saved.
    var saves by remember(tag) { mutableIntStateOf(0) }
    LaunchedEffect(saves) {
        if (saves > 0 && !edited) {
            val text = shown(value)
            if (!field.text.contentEquals(text)) show(text, selectAll = false)
        }
    }
    LaunchedEffect(value, mixed, focused) {
        if (!focused || !edited) {
            val text = shown(value)
            if (!field.text.contentEquals(text)) show(text, selectAll = focused)
            invalid = false
        }
    }

    fun revert() {
        edited = false
        pending.clear()
        show(shown(latestValue), selectAll = true)
        invalid = false
    }

    fun emit(next: Double, inGesture: Boolean) {
        // Mixed: even the first element's own value must reach the others.
        if (next != latestValue || latestMixed) latestOnChange(next, inGesture)
    }

    // An edit typed for a target the field no longer shows is checked against that target's range.
    fun typedRange() = pending.rangeFor(latestEditTarget) ?: latestRange

    /** The value typed and not committed yet, or `null` when there is none or it is not valid. */
    fun typedValue(): Double? {
        if (!edited) return null
        val input = parseNumberInput(field.text.toString(), typedRange()) as? NumberFieldInput.Valid ?: return null
        return round(input.value).coerceIn(typedRange())
    }

    /** Commits a valid entry; returns `false` (and flags the field) when the entry cannot be committed. */
    fun commitTyped(): Boolean = if (!edited || (latestMixed && field.text.isEmpty())) {
        // Nothing typed: leaving must not round `100.14` to the `100.1` it shows and push an undo step.
        edited = false
        invalid = false
        true
    } else when (val input = parseNumberInput(field.text.toString(), typedRange())) {
        is NumberFieldInput.Valid -> {
            edited = false
            invalid = false
            val next = round(input.value).coerceIn(typedRange())
            show(format(next), selectAll = false)
            val target = pending.onChange
            if (target == null) {
                emit(next, inGesture = false)
            } else if (next != pending.base || pending.mixed) {
                target(next, false)
            }
            pending.clear()
            saves++
            true
        }
        else -> {
            invalid = true
            false
        }
    }

    // Leaving the composition with an edit commits it, as losing focus does; an invalid one is dropped.
    // The effect outlives recompositions, so it calls the latest commit, with the latest range. Each tag has its
    // own: after a row of a list moved, the latest one of the new tag has nothing typed.
    val latestCommitTyped = remember(tag) { mutableStateOf({ commitTyped() }) }
    latestCommitTyped.value = { commitTyped() }
    DisposableEffect(tag) {
        onDispose { if (edited) latestCommitTyped.value() }
    }

    // Undo from the App Bar or a menu while typing here puts the value back, as `⌘Z` in the field
    // does, and adds no undo step. Redo saves the typed value first, as leaving the field would.
    RegisterPendingTextEdit(
        flush = { if (focused && edited && !commitTyped()) revert() },
        revert = {
            val typed = focused && edited
            if (typed) revert()
            typed
        },
    )

    // The value or the edit target changed under a pending edit (the selection moved to another
    // element): the edit goes to the element it was typed for, then the field shows the new value.
    LaunchedEffect(value, mixed, editTarget) {
        val moved = value != pending.base || mixed != pending.mixed || editTarget != pending.target
        if (focused && edited && pending.onChange != null && moved) {
            if (!commitTyped()) revert()
            show(shown(value), selectAll = true)
        }
    }

    val stepClock = LocalNumberStepClock.current
    val stepBurst = remember(tag, stepClock) { NumberStepBurst(stepClock) }

    // One scrub gesture: start from the value at the press, add scrubUnitsPerDp per dp of drag (times
    // the modifier held at each move), snap to the field's precision.
    val focusedNow: () -> Boolean = { focused }
    val latestTypedTexts by rememberUpdatedState(LocalPendingTextEdits.current)
    var scrubBase by remember(tag) { mutableStateOf(0.0) }
    var scrubAccum by remember(tag) { mutableStateOf(0.0) }
    var scrubTarget by remember(tag) { mutableStateOf<Any?>(null) }
    val scrubber = remember(tag, isEnabled) {
        NumberScrubber(
            enabled = isEnabled,
            onStart = {
                // A scrub takes over from typing: leaving the field commits what was typed (or
                // nothing), and the field then follows the scrubbed value.
                val typed = typedValue()
                if (focusedNow()) focusManager.clearFocus()
                // Another field can hold typed text. Save it now: the store refuses it while the scrub's edit is open.
                latestTypedTexts?.flushAll()
                // The host has the typed value now, but `latestValue` waits for the next composition.
                scrubBase = typed ?: latestValue
                scrubAccum = 0.0
                scrubTarget = latestEditTarget
                latestBegin()
            },
            onDrag = { dxDp, multiplier ->
                scrubAccum += dxDp * multiplier * scrubUnitsPerDp(latestStep, latestUnit, latestRange)
                val nudge = latestNudge
                // The target can change with the button down (playback goes to the next slide): the scrub is not for the new one.
                if (latestEditTarget == scrubTarget) {
                    if (nudge != null) nudge(round(scrubAccum), true) else emit(snap(scrubBase + scrubAccum), inGesture = true)
                }
            },
            onEnd = { latestCommit() },
        )
    }
    if (scrubLink != null) {
        DisposableEffect(scrubLink, scrubber) {
            scrubLink.scrubber = scrubber
            onDispose { if (scrubLink.scrubber === scrubber) scrubLink.scrubber = null }
        }
    }

    // The minimum comes first so a narrower width from the caller is raised to it, not the other way round.
    val fieldMinWidth = maxOf(MIN_FIELD_WIDTH, numberFieldNaturalWidth(range, format.decimals, format.unit))
    val minWidth = fieldMinWidth + if (label.isNotEmpty()) {
        labelWidth + InspectorRowDefaults.Gap + if (leading != null) InspectorRowDefaults.LabelInset else 0.dp
    } else {
        0.dp
    }
    Row(
        modifier = Modifier.widthIn(min = minWidth).then(modifier).height(InspectorTokens.RowHeight).testTag("ciacola-scrub-field-$tag"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // A labelled field keeps the dot column, so its label lines up with every other row's.
        if (label.isNotEmpty()) leading?.invoke()
        if (label.isNotEmpty()) {
            val labelModifier = Modifier
                .width(labelWidth)
                .then(if (isEnabled) Modifier.pointerHoverIcon(StudioPointerIcons.HorizontalResize) else Modifier)
                .scrub(key = tag) { scrubber }
                .testTag("ciacola-scrub-label-$tag")
            if (labelIcon != null) {
                Tooltip(tooltip = { Text(tooltip ?: label) }) {
                    Box(labelModifier.height(InspectorTokens.RowHeight), contentAlignment = Alignment.CenterStart) {
                        // The field's accessible name already says what the icon shows.
                        Icon(key = labelIcon, contentDescription = null)
                    }
                }
            } else {
                InspectorRowLabel(
                    label = label,
                    style = inspectorBodyStyle(),
                    color = colors.text.normal,
                    tooltip = tooltip,
                    modifier = labelModifier,
                )
            }
        }
        // The box carries the click handling; the field itself is Jewel's stock text field, with its own
        // background, border, focus ring, error outline and text cursor. Only the label scrubs, so a
        // press and drag in the field selects text.
        Box(
            modifier = Modifier
                .weight(1f)
                .widthIn(min = fieldMinWidth)
                .height(InspectorTokens.RowHeight)
                .pointerInput(tag) {
                    awaitEachGesture {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.type != PointerEventType.Press) return@awaitEachGesture
                        val reset = latestReset
                        if (event.buttons.isSecondaryPressed && reset != null) {
                            event.changes.forEach { it.consume() }
                            // Reset replaces what is being typed: kept, the edit would be committed over it.
                            if (edited) revert()
                            reset()
                        } else {
                            selectAllOnNextCaret = !focused
                            // The press and the release move the caret. Once the field has handled the
                            // release, a click that focused the field selects the value; later
                            // caret-only changes come from the keyboard and stay as they are.
                            while (true) {
                                val next = awaitPointerEvent(PointerEventPass.Final)
                                if (next.type == PointerEventType.Release) break
                            }
                            if (selectAllOnNextCaret && focused && field.selection.collapsed) {
                                show(field.text.toString(), selectAll = true)
                            }
                            selectAllOnNextCaret = false
                        }
                    }
                }
                .testTag("ciacola-scrub-box-$tag"),
            contentAlignment = Alignment.CenterStart,
        ) {
            val numberInput = remember(tag) {
                NumberInputTransformation(
                    allowNegative = { latestRange.start < 0.0 },
                    decimals = { latestDecimals },
                    maxDigits = { latestMaxDigits },
                    unit = { latestUnitText },
                    onEdit = {
                        selectAllOnNextCaret = false
                        invalid = false
                        if (!edited) pending.begin(latestOnChange, latestValue, latestMixed, latestEditTarget, latestRange)
                        edited = true
                    },
                )
            }
            val suffixText = format.unit
            val showSuffix = suffixText.isNotEmpty() && !(mixed && field.text.isEmpty())
            TextField(
                state = field,
                enabled = isEnabled,
                inputTransformation = numberInput,
                textStyle = inspectorBodyStyle().copy(textAlign = TextAlign.End),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                onKeyboardAction = KeyboardActionHandler { commitTyped() },
                outline = if (invalid) Outline.Error else Outline.None,
                placeholder = if (mixed) {
                    {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                            Text(
                                placeholder,
                                style = inspectorCaptionStyle(),
                                color = colors.text.info,
                                maxLines = 1,
                                modifier = Modifier.testTag("ciacola-scrub-placeholder-$tag"),
                            )
                        }
                    }
                } else {
                    null
                },
                trailingIcon = if (showSuffix) {
                    {
                        Text(
                            suffixText,
                            style = inspectorCaptionStyle(),
                            color = if (isEnabled) colors.text.info else colors.text.disabled,
                            maxLines = 1,
                            modifier = Modifier.padding(start = SuffixGap),
                        )
                    }
                } else {
                    null
                },
                modifier = Modifier
                    .fillMaxSize()
                    .then(textInputModifier)
                    .trackAuthoringTextInputFocus()
                    .onFocusChanged { state ->
                        if (!focused && state.isFocused) {
                            show(field.text.toString(), selectAll = true)
                        }
                        if (focused && !state.isFocused && !commitTyped()) revert()
                        if (!state.isFocused) {
                            selectAllOnNextCaret = false
                            stepBurst.end()
                        }
                        if (focused != state.isFocused) onFocusChanged(state.isFocused)
                        focused = state.isFocused
                    }
                    // The field owns Up / Down (stepping, by 10 with Shift) and Enter (commit) while
                    // focused, ahead of keymap commands such as the timeline's track traversal.
                    .releasesHeldKey(stepBurst.held)
                    .claimKeyEvent(matcher = ::isNumberFieldStepKey) { ev ->
                        selectAllOnNextCaret = false
                        val magnitude = max(step * scrubMultiplier(ev.isShiftPressed, ev.isAltPressed), smallestStep ?: unit)
                        val delta = round(if (ev.key == Key.DirectionUp) magnitude else -magnitude)
                        // A step starts from what was typed, and saves both in one change.
                        val typed = typedValue()
                        val next = snap((typed ?: latestValue) + delta)
                        if (!mixed || typed != null) show(format(next), selectAll = false)
                        invalid = false
                        edited = false
                        pending.clear()
                        val nudge = latestNudge
                        // The typed value is saved with this step, so an undo must not go back to before it was typed.
                        if (typed != null) stepBurst.end()
                        EditBurst.join(stepBurst.keyFor(ev, latestEditTarget)) {
                            // A typed value goes to every element, so there is no offset between them to keep.
                            if (nudge != null && typed == null) nudge(delta, false) else emit(next, inGesture = false)
                        }
                        saves++
                    }
                    .claimShortcut(EnterStroke) { commitTyped() }
                    // Esc reverts the edit and leaves the field.
                    .shortcut(StudioActions.Cancel) {
                        revert()
                        focusManager.clearFocus()
                    }
                    .semantics {
                        contentDescription = accessibleName
                        if (invalid) this.error("Enter a number from ${format(range.start)} to ${format(range.endInclusive)}")
                    }
                    .testTag("ciacola-scrub-input-$tag"),
            )
        }
    }
}

/**
 * The narrowest an [InspectorNumberField] gets, so short fields in a pane still line up. A field
 * whose widest value or suffix needs more room is as wide as [numberFieldNaturalWidth] says.
 */
val MIN_FIELD_WIDTH: Dp = 56.dp

/** The most digits [numberFieldNaturalWidth] makes room for; a field with more scrolls its text. */
private const val SIZED_DIGITS = 5

/** How far a label drag must travel to cross the whole range of a small whole-number field. */
private const val SCRUB_FULL_RANGE_DP = 800.0

/**
 * How much one dp of label drag changes a field that steps by [step], shows values to [unit] and
 * accepts [range]. Most fields move a quarter step per dp, so a millisecond field with a step of 10
 * moves 2.5 ms per dp. A whole-number field that steps by one (a count such as `Times`) instead
 * takes its speed from its range, so a short range moves about one unit per 8dp and a drag does
 * not jump from 3 to 63. The speed stays between one unit per 8dp and one unit per dp.
 */
fun scrubUnitsPerDp(step: Double, unit: Double, range: ClosedFloatingPointRange<Double>): Double {
    val countsWholeNumbers = unit >= 1.0 && step <= unit
    if (!countsWholeNumbers) return max(step / 4.0, unit)
    val span = range.endInclusive - range.start
    return (span / SCRUB_FULL_RANGE_DP).coerceIn(unit / 8.0, unit)
}

/**
 * The widest text a field over [range] with [decimals] shows, in zeros (tabular digits all have the
 * same width), with a sign when the range goes below zero. At most [SIZED_DIGITS] digits.
 */
internal fun numberFieldWidthSample(range: ClosedFloatingPointRange<Double>, decimals: Int): String {
    val largest = max(abs(range.start), abs(range.endInclusive))
    val whole = if (largest.isFinite()) largest.roundToLong().toString().length else SIZED_DIGITS
    val digits = (whole + decimals).coerceIn(1, SIZED_DIGITS)
    val shownDecimals = decimals.coerceAtMost(digits - 1)
    val zeros = "0".repeat(digits - shownDecimals) + if (shownDecimals > 0) "." + "0".repeat(shownDecimals) else ""
    return if (range.start < 0.0) "-$zeros" else zeros
}

/**
 * The width a stock Jewel text field needs to show the widest value of [range] and the [suffix]
 * without clipping: Jewel's content padding, the digits, the suffix and its gap, and room for the
 * caret.
 */
@Composable
internal fun numberFieldNaturalWidth(range: ClosedFloatingPointRange<Double>, decimals: Int, suffix: String): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val body = inspectorBodyStyle()
    val caption = inspectorCaptionStyle()
    val padding = JewelTheme.textFieldStyle.metrics.contentPadding
    val sample = numberFieldWidthSample(range, decimals)
    return remember(measurer, density, body, caption, padding, sample, suffix) {
        val digitsPx = measurer.measure(sample, body, maxLines = 1, softWrap = false).size.width
        val suffixPx = if (suffix.isEmpty()) 0 else measurer.measure(suffix, caption, maxLines = 1, softWrap = false).size.width
        val horizontalPadding = padding.calculateLeftPadding(LayoutDirection.Ltr) + padding.calculateRightPadding(LayoutDirection.Ltr)
        with(density) {
            horizontalPadding + digitsPx.toDp() + CaretRoom + if (suffix.isEmpty()) 0.dp else SuffixGap + suffixPx.toDp()
        }
    }
}

/** The gap between the digits and the suffix: the same as a read-only number's ([InspectorNumberText]). */
private val SuffixGap: Dp = InspectorNumberDefaults.UnitGap

/** Room for the caret after the last digit. */
private val CaretRoom: Dp = 2.dp

/**
 * Connects an [InspectorNumberField] to a label its host draws, such as an [InspectorRow] label: pass
 * the link to the field's `scrubLink` and put [numberScrubLabel] on the label, and dragging the label
 * scrubs the field as its own label would.
 */
@Stable
class NumberScrubLink internal constructor() {
    internal var scrubber: NumberScrubber? by mutableStateOf(null)
}

/** A [NumberScrubLink] that lives as long as the composition that remembers it. */
@Composable
fun rememberNumberScrubLink(): NumberScrubLink = remember { NumberScrubLink() }

/**
 * Makes this label scrub the field [link] is passed to: a horizontal drag changes the value (one
 * gesture, one undo step), with a horizontal resize cursor on hover while the field is enabled.
 */
@Composable
fun Modifier.numberScrubLabel(link: NumberScrubLink): Modifier {
    val active = link.scrubber?.enabled == true
    return this
        .then(if (active) Modifier.pointerHoverIcon(StudioPointerIcons.HorizontalResize) else Modifier)
        .then(ScrubElement(key = link, scrubber = link::scrubber))
}

/** The target of a typed edit, taken when the edit starts: the value change, and the value it started from. */
private class PendingEdit {
    var onChange: ((Double, Boolean) -> Unit)? = null
        private set
    var base: Double = 0.0
        private set
    var mixed: Boolean = false
        private set
    var target: Any? = null
        private set
    private var range: ClosedFloatingPointRange<Double>? = null

    fun begin(
        onChange: (Double, Boolean) -> Unit,
        base: Double,
        mixed: Boolean,
        target: Any?,
        range: ClosedFloatingPointRange<Double>,
    ) {
        this.onChange = onChange
        this.base = base
        this.mixed = mixed
        this.target = target
        this.range = range
    }

    /** The range the edit was typed against, when the field now edits another target; else `null`. */
    fun rangeFor(current: Any?): ClosedFloatingPointRange<Double>? =
        if (onChange != null && current != target) range else null

    fun clear() {
        onChange = null
    }
}

/**
 * Lets a typed edit through only when it is a plausible partial number ([sanitizeNumberEdit]), with a
 * comma typed as a decimal point. A pasted number can have the field's unit ([pastedNumber]). Anything
 * else leaves the text as it was. [onEdit] runs when the
 * text changes.
 */
private class NumberInputTransformation(
    private val allowNegative: () -> Boolean,
    private val decimals: () -> Int,
    private val maxDigits: () -> Int,
    private val unit: () -> String,
    private val onEdit: () -> Unit,
) : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        if (changes.changeCount == 0) return
        // A comma is a decimal point in much of the world.
        val typed = asCharSequence().toString()
        val comma = typed.indexOf(',')
        if (comma >= 0) {
            for (i in typed.indices) if (typed[i] == ',') replace(i, i + 1, ".")
        }
        val previous = originalText.toString()
        fun isNumber() = asCharSequence().toString().let { sanitizeNumberEdit(previous, it, allowNegative(), decimals(), maxDigits()) == it }
        if (!isNumber()) {
            val added = changes.getRange(0)
            pastedNumber(asCharSequence().substring(added.min, added.max), unit())?.let { replace(added.min, added.max, it) }
        }
        if (!isNumber()) {
            revertAllChanges()
            return
        }
        val next = asCharSequence().toString()
        if (next != previous) onEdit()
    }
}

/** The callbacks of one field's scrub gestures, for its own label or a linked one. */
internal class NumberScrubber(
    val enabled: Boolean,
    val onStart: () -> Unit,
    val onDrag: (dxDp: Double, multiplier: Double) -> Unit,
    val onEnd: () -> Unit,
)

/**
 * The label scrub in progress, if any, so that Esc can cancel it (step 3 of the Esc rule in the
 * `ciacola-ux` skill). Only one pointer drags at a time, so there is at most one scrub.
 *
 * [cancel] stops the scrub: the drag changes nothing more until the mouse button is released, and
 * the release does not call the field's `onCommitGesture`. The host rolls back the gesture that the
 * field's `onBeginGesture` opened, which puts the value back as it was at the press.
 */
object NumberFieldScrubs {
    private var active: ScrubSession? by mutableStateOf(null)

    /** Whether a label scrub is in progress and not cancelled. */
    val isScrubbing: Boolean
        get() = active?.cancelled == false

    /** Cancels the scrub in progress; returns `false` when there is none. */
    fun cancel(): Boolean {
        val session = active ?: return false
        if (session.cancelled) return false
        session.cancelled = true
        active = null
        return true
    }

    internal fun begin(): ScrubSession = ScrubSession().also { active = it }

    internal fun end(session: ScrubSession) {
        if (active === session) active = null
    }

    internal class ScrubSession {
        var cancelled: Boolean = false
    }
}

/**
 * Horizontal drag-to-scrub that only takes over once the pointer passes the touch slop, so a plain
 * click on the label does nothing. The latest [scrubber] supplier is read at each press, so the
 * handler follows a field that is enabled or disabled after it was first composed, and a disabled
 * field (or a link with no field yet) does not scrub.
 */
private fun Modifier.scrub(key: Any, scrubber: () -> NumberScrubber?): Modifier = this then ScrubElement(key, scrubber)

/** Element of [scrub]: a new [key] restarts the gesture handler, as `pointerInput(key)` did. */
private class ScrubElement(
    private val key: Any,
    private val scrubber: () -> NumberScrubber?,
) : ModifierNodeElement<ScrubNode>() {
    override fun create() = ScrubNode(key, scrubber)

    override fun update(node: ScrubNode) {
        node.update(key, scrubber)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "numberScrub"
        properties["key"] = key
    }

    override fun equals(other: Any?): Boolean =
        other is ScrubElement && other.key == key && other.scrubber == scrubber

    override fun hashCode(): Int = 31 * key.hashCode() + scrubber.hashCode()
}

/** Runs the scrub gestures in one pointer input node, which reads the latest supplier at each press. */
private class ScrubNode(
    private var key: Any,
    private var supplier: () -> NumberScrubber?,
) : DelegatingNode() {
    private val input = delegate(SuspendingPointerInputModifierNode { scrubGestures() })

    fun update(key: Any, scrubber: () -> NumberScrubber?) {
        this.supplier = scrubber
        if (key != this.key) {
            this.key = key
            input.resetPointerInputHandler()
        }
    }

    private suspend fun PointerInputScope.scrubGestures() {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val scrubber = supplier()?.takeIf { it.enabled } ?: return@awaitEachGesture
            if (!currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
            val slop = viewConfiguration.touchSlop
            var session: NumberFieldScrubs.ScrubSession? = null
            var pending = 0f
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    val dx = change.positionChange().x
                    val multiplier = scrubMultiplier(event.keyboardModifiers.isShiftPressed, event.keyboardModifiers.isAltPressed)
                    val current = session
                    if (current == null) {
                        pending += dx
                        if (abs(pending) > slop) {
                            session = NumberFieldScrubs.begin()
                            scrubber.onStart()
                            scrubber.onDrag((pending / density).toDouble(), multiplier)
                            change.consume()
                        }
                    } else {
                        // After Esc the drag still belongs to the label, but it changes nothing.
                        if (dx != 0f && !current.cancelled) scrubber.onDrag((dx / density).toDouble(), multiplier)
                        change.consume()
                    }
                }
            } finally {
                session?.let { started ->
                    NumberFieldScrubs.end(started)
                    if (!started.cancelled) scrubber.onEnd()
                }
            }
        }
    }
}

private val EnterStroke = JewelKeySequence(JewelKeyStroke(Key.Enter))

/** `Up` or `Down` with any of Shift and Alt (they scale the step), not Ctrl or Meta. */
private fun isNumberFieldStepKey(event: KeyEvent): Boolean =
    event.type == KeyEventType.KeyDown && !event.isCtrlPressed && !event.isMetaPressed &&
        (event.key == Key.DirectionUp || event.key == Key.DirectionDown)
