package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.rememberInspectorSectionExpanded
import java.awt.Cursor
import kotlin.math.roundToInt
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.styling.SegmentedControlButtonMetrics
import org.jetbrains.jewel.ui.component.styling.SegmentedControlButtonStyle
import org.jetbrains.jewel.ui.theme.segmentedControlButtonStyle
import org.jetbrains.jewel.ui.typography

/** Shared Studio control metrics: 24dp controls, 4dp radius, 11/12/13sp type scale. */
internal val STUDIO_CONTROL_HEIGHT: Dp = 24.dp
internal val STUDIO_CONTROL_SHAPE = RoundedCornerShape(4.dp)

@Composable
internal fun studioCaptionStyle(): TextStyle = JewelTheme.typography.regular.copy(fontSize = 11.sp)

@Composable
internal fun studioLabelStyle(): TextStyle = JewelTheme.typography.regular.copy(fontSize = 12.sp)

@Composable
internal fun studioTitleStyle(): TextStyle =
    JewelTheme.typography.regular.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold)

/** Accent shared by selection everywhere in the timeline (Jewel focus outline colour). */
@Composable
internal fun studioAccentColor(): Color = JewelTheme.globalColors.outlines.focused

/**
 * Flat collapsible section matching the `Design` inspector: 1dp rule above, 24dp header with a
 * chevron and 13sp semibold title, optional trailing actions (e.g. an overflow `…` menu).
 */
@Composable
internal fun TimelineFlatSection(
    title: String,
    tag: String,
    initiallyExpanded: Boolean = true,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    // Kept by section id in the host's shared state, the same store the Design tab uses.
    var expanded by rememberInspectorSectionExpanded("ciacola-animate-section-$tag", initiallyExpanded)
    val colors = JewelTheme.globalColors
    Column(modifier = Modifier.fillMaxWidth().testTag("ciacola-animate-section-$tag")) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.borders.normal))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(STUDIO_CONTROL_HEIGHT + 4.dp)
                .clickable { expanded = !expanded }
                .testTag("ciacola-animate-section-header-$tag"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(if (expanded) "▾" else "▸", style = studioCaptionStyle(), color = colors.text.normal)
            Text(
                text = title,
                style = studioTitleStyle(),
                color = colors.text.normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            trailing?.invoke(this)
        }
        if (expanded) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                content()
            }
        }
    }
}

/**
 * Selection chip/segment: tinted fill + 1dp accent border when selected (never a solid primary
 * button fill), 1dp neutral border otherwise. 24dp tall, 4dp radius.
 */
@Composable
internal fun CompactToggleChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** `false` for chips that only navigate or change the view, which stay usable on a read-only deck. */
    editsDeck: Boolean = true,
) {
    val isEnabled = enabled && (!editsDeck || LocalInspectorEnabled.current)
    val colors = JewelTheme.globalColors
    val accent = studioAccentColor()
    Box(
        modifier = modifier
            .height(STUDIO_CONTROL_HEIGHT)
            .clip(STUDIO_CONTROL_SHAPE)
            .background(if (selected) accent.copy(alpha = 0.16f) else Color.Transparent)
            .border(1.dp, if (selected) accent else colors.borders.normal, STUDIO_CONTROL_SHAPE)
            .clickable(enabled = isEnabled, onClick = onClick)
            .padding(horizontal = 8.dp)
            .semantics { contentDescription = if (selected) "$label (selected)" else label }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = studioLabelStyle(),
            color = if (isEnabled) colors.text.normal else colors.text.disabled,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Neutral 24dp text button with a 1dp border and 4dp radius. */
@Composable
internal fun CompactTextButton(
    label: String,
    onClick: () -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    editsDeck: Boolean = true,
) = CompactToggleChip(
    label = label,
    selected = false,
    onClick = onClick,
    tag = tag,
    modifier = modifier,
    enabled = enabled,
    editsDeck = editsDeck,
)

/** Result of parsing what the user typed into a [ScrubbableMsField]. */
internal sealed interface MsFieldInput {
    data class Valid(val value: Int) : MsFieldInput
    data class OutOfRange(val value: Long) : MsFieldInput
    data object Invalid : MsFieldInput
}

/**
 * Accepts [next] only when it is a plausible partial integer: digits, plus a single leading `-` when
 * [allowNegative]. Anything else (letters, a decimal point, a second sign) keeps [previous], so a
 * stray keystroke can never be spliced into the number.
 */
internal fun sanitizeMsFieldEdit(previous: String, next: String, allowNegative: Boolean, maxDigits: Int = 7): String {
    val body = if (allowNegative && next.startsWith('-')) next.drop(1) else next
    if (!body.all { it.isDigit() } || body.length > maxDigits) return previous
    return next
}

/** Parses typed text against [range]: a whole number inside it, outside it, or not a number. */
internal fun parseMsFieldInput(text: String, range: IntRange): MsFieldInput {
    val parsed = text.trim().toLongOrNull() ?: return MsFieldInput.Invalid
    return if (parsed in range.first.toLong()..range.last.toLong()) MsFieldInput.Valid(parsed.toInt()) else MsFieldInput.OutOfRange(parsed)
}

/**
 * Compact numeric field (24dp): typed entry (Enter or focus loss commits), drag on the label to
 * scrub (Shift ×10), and Up/Down arrow keys to step (Shift ×10). Tabular, right-aligned digits.
 *
 * Focusing the field selects its value, so typing replaces it. `Esc` reverts and leaves the field.
 * An out-of-range or non-numeric entry is never clamped into the document: `Enter` keeps focus and
 * flags the field with the error outline, and leaving the field reverts it.
 *
 * With [mixed] (the value differs across a multi-selection) the field is empty with a `Mixed`
 * placeholder: leaving it empty changes nothing, and a typed or stepped value applies to all.
 */
@Composable
internal fun ScrubbableMsField(
    label: String,
    value: Int,
    onValueChange: (value: Int, inGesture: Boolean) -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    step: Int = 10,
    range: IntRange = 0..20_000,
    suffix: String = "ms",
    labelWidth: Dp = 72.dp,
    fieldWidth: Dp = 64.dp,
    enabled: Boolean = true,
    onBeginGesture: () -> Unit = {},
    onCommitGesture: () -> Unit = {},
    mixed: Boolean = false,
) {
    val isEnabled = enabled && LocalInspectorEnabled.current
    val colors = JewelTheme.globalColors
    val focusManager = LocalFocusManager.current
    val latestValue by rememberUpdatedState(value)
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestMixed by rememberUpdatedState(mixed)
    fun shown(v: Int) = if (latestMixed) "" else v.toString()
    var field by remember(tag) { mutableStateOf(TextFieldValue(shown(value))) }
    var focused by remember(tag) { mutableStateOf(false) }
    var invalid by remember(tag) { mutableStateOf(false) }
    // The click that focuses the field moves the caret (on press and again on release); until the next
    // press, key or edit, a caret-only change after a pointer focus is turned back into select-all.
    var selectAllOnNextCaret by remember(tag) { mutableStateOf(false) }
    LaunchedEffect(value, mixed, focused) {
        if (!focused) {
            field = TextFieldValue(shown(value))
            invalid = false
        }
    }

    fun revert() {
        val text = shown(latestValue)
        field = TextFieldValue(text, selection = TextRange(0, text.length))
        invalid = false
    }

    /** Commits a valid entry; returns `false` (and flags the field) when the entry cannot be committed. */
    fun commitTyped(): Boolean = if (latestMixed && field.text.isEmpty()) {
        invalid = false
        true
    } else when (val input = parseMsFieldInput(field.text, range)) {
        is MsFieldInput.Valid -> {
            invalid = false
            field = field.copy(text = input.value.toString(), selection = TextRange(input.value.toString().length))
            // Mixed: even the first element's own value must reach the others.
            if (input.value != latestValue || latestMixed) latestOnChange(input.value, false)
            true
        }
        else -> {
            invalid = true
            false
        }
    }

    Row(
        modifier = modifier.height(STUDIO_CONTROL_HEIGHT).testTag("ciacola-scrub-field-$tag"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (label.isNotEmpty()) Text(
            text = label,
            style = studioLabelStyle(),
            color = colors.text.normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .width(labelWidth)
                .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)))
                .pointerInput(tag, isEnabled) {
                    if (!isEnabled) return@pointerInput
                    var base = 0
                    var accum = 0f
                    var open = false
                    try {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                base = latestValue
                                accum = 0f
                                open = true
                                onBeginGesture()
                            },
                            onDragEnd = {
                                open = false
                                onCommitGesture()
                            },
                            onDragCancel = {
                                open = false
                                onCommitGesture()
                            },
                            onHorizontalDrag = { change, dx ->
                                change.consume()
                                // Accumulate in dp so scrubbing feels identical on 1x and 2x displays.
                                accum += dx / density
                                val perPx = (step / 4f).coerceAtLeast(1f)
                                val next = (base + (accum * perPx).roundToInt()).coerceIn(range)
                                if (next != latestValue) latestOnChange(next, true)
                            },
                        )
                    } finally {
                        if (open) onCommitGesture()
                    }
                }
                .testTag("ciacola-scrub-label-$tag"),
        )
        Row(
            modifier = Modifier
                .width(fieldWidth)
                .height(STUDIO_CONTROL_HEIGHT)
                .clip(STUDIO_CONTROL_SHAPE)
                .border(
                    1.dp,
                    when {
                        !isEnabled -> colors.borders.disabled
                        invalid -> colors.outlines.error
                        focused -> studioAccentColor()
                        else -> colors.borders.normal
                    },
                    STUDIO_CONTROL_SHAPE,
                )
                .pointerInput(tag) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        selectAllOnNextCaret = !focused
                    }
                }
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value = field,
                onValueChange = { next ->
                    if (selectAllOnNextCaret && next.text == field.text && next.selection.collapsed) {
                        field = next.copy(selection = TextRange(0, next.text.length))
                        return@BasicTextField
                    }
                    selectAllOnNextCaret = false
                    val text = sanitizeMsFieldEdit(field.text, next.text, allowNegative = range.first < 0)
                    if (text != next.text) return@BasicTextField
                    if (text != field.text) invalid = false
                    field = next
                },
                enabled = isEnabled,
                singleLine = true,
                textStyle = studioLabelStyle().copy(
                    color = if (isEnabled) colors.text.normal else colors.text.disabled,
                    textAlign = TextAlign.End,
                    fontFeatureSettings = "tnum",
                ),
                cursorBrush = SolidColor(colors.text.normal),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterEnd) {
                        if (mixed && field.text.isEmpty()) {
                            Text(
                                "Mixed",
                                style = studioCaptionStyle(),
                                color = colors.text.info,
                                maxLines = 1,
                                modifier = Modifier.testTag("ciacola-scrub-placeholder-$tag"),
                            )
                        }
                        inner()
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { commitTyped() }),
                modifier = Modifier
                    .weight(1f)
                    .studioTextInputFocus()
                    .onFocusChanged { state ->
                        if (!focused && state.isFocused) {
                            field = field.copy(selection = TextRange(0, field.text.length))
                        }
                        if (focused && !state.isFocused && !commitTyped()) revert()
                        if (!state.isFocused) selectAllOnNextCaret = false
                        focused = state.isFocused
                    }
                    .onPreviewKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        selectAllOnNextCaret = false
                        val mult = if (ev.isShiftPressed) 10 else 1
                        when (ev.key) {
                            Key.DirectionUp, Key.DirectionDown -> {
                                val delta = if (ev.key == Key.DirectionUp) step * mult else -step * mult
                                val next = (latestValue + delta).coerceIn(range)
                                field = TextFieldValue(next.toString(), selection = TextRange(next.toString().length))
                                invalid = false
                                if (next != latestValue || latestMixed) latestOnChange(next, false)
                                true
                            }
                            Key.Enter, Key.NumPadEnter -> {
                                commitTyped()
                                true
                            }
                            Key.Escape -> {
                                revert()
                                focusManager.clearFocus()
                                true
                            }
                            else -> false
                        }
                    }
                    .semantics { if (invalid) this.error("Enter a whole number from ${range.first} to ${range.last}") }
                    .testTag("ciacola-scrub-input-$tag"),
            )
            if (suffix.isNotEmpty() && !(mixed && field.text.isEmpty())) {
                Text(suffix, style = studioCaptionStyle(), color = if (isEnabled) colors.text.info else colors.text.disabled, modifier = Modifier.padding(start = 2.dp))
            }
        }
    }
}

/** Jewel's own segmented style with tighter segments, so a segmented row fits the narrowest pane. */
@Composable
internal fun rememberCompactSegmentedStyle(): SegmentedControlButtonStyle {
    val baseStyle = JewelTheme.segmentedControlButtonStyle
    return remember(baseStyle) {
        val padding = baseStyle.metrics.segmentedButtonPadding
        SegmentedControlButtonStyle(
            colors = baseStyle.colors,
            metrics = SegmentedControlButtonMetrics(
                cornerSize = baseStyle.metrics.cornerSize,
                segmentedButtonPadding = PaddingValues(
                    start = 8.dp,
                    top = padding.calculateTopPadding(),
                    end = 8.dp,
                    bottom = padding.calculateBottomPadding(),
                ),
                minSize = baseStyle.metrics.minSize,
                borderWidth = baseStyle.metrics.borderWidth,
            ),
        )
    }
}
