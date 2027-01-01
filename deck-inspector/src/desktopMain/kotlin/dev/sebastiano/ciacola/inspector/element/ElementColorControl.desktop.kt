@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.ui.studioSwatchOutlineColor
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.inspector.design.CheckerboardBackground
import dev.sebastiano.ciacola.inspector.design.HsvChannelPickers
import dev.sebastiano.ciacola.inspector.design.HsvColor
import dev.sebastiano.ciacola.inspector.design.hsvToColor
import dev.sebastiano.ciacola.inspector.design.humanizeTokenKey
import dev.sebastiano.ciacola.inspector.design.normalizeHexColorOrNull
import dev.sebastiano.ciacola.inspector.design.toArgbLong
import dev.sebastiano.ciacola.inspector.design.toHexString
import dev.sebastiano.ciacola.inspector.design.toHsv
import dev.sebastiano.ciacola.inspector.document.DOCUMENT_THEME_COLOR_KEYS
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.InspectorPickerButton
import dev.sebastiano.ciacola.ui.InspectorRow
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.ModifiedDot
import dev.sebastiano.ciacola.ui.inspectorAccent
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import dev.sebastiano.ciacola.ui.RegisterPendingTextEdit
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.Icon
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.PopupContainer
import org.jetbrains.jewel.ui.component.VerticallyScrollableContainer
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import dev.sebastiano.ciacola.ui.shortcut.StudioPopupShortcutRoot

/** Readable name for a colour value: humanized token, uppercase hex, or `None` when unset. */
internal fun colorValueDisplayName(value: String?): String = when {
    value.isNullOrBlank() -> "None"
    value.trim().startsWith("#") -> value.trim().uppercase()
    else -> humanizeTokenKey(value.trim())
}

/** `Gradient` or `Image` for a fill that is not one colour, else `null`. */
private fun Fill.kindName(): String? = when (this) {
    is Fill.Solid -> null
    is Fill.Gradient -> "Gradient"
    is Fill.Image -> "Image"
}

/**
 * The swatch of a [fill] that is not one colour: an image icon, or the colours of a gradient from left
 * to right. The swatch does not show the type or the angle of the gradient.
 */
@Composable
private fun FillSwatch(fill: Fill, size: androidx.compose.ui.unit.Dp, tag: String, color: (String) -> Color?) {
    if (fill !is Fill.Gradient) {
        Icon(AllIconsKeys.FileTypes.Image, contentDescription = null, modifier = Modifier.size(size).testTag(tag))
        return
    }
    val shape = RoundedCornerShape(InspectorTokens.Corner)
    val stops = fill.gradient.stops.sortedBy { it.at }.map { it.at.toFloat().coerceIn(0f, 1f) to (color(it.color) ?: Color.Transparent) }
    Box(Modifier.size(size).clip(shape).testTag(tag)) {
        if (stops.any { it.second.alpha < 0.999f }) CheckerboardBackground(Modifier.fillMaxSize())
        when (stops.size) {
            0 -> Unit
            // A gradient brush needs two colours.
            1 -> Box(Modifier.fillMaxSize().background(stops.single().second))
            else -> Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(colorStops = stops.toTypedArray())))
        }
        Box(Modifier.fillMaxSize().border(1.dp, studioSwatchOutlineColor(JewelTheme.isDark), shape))
    }
}

/**
 * Colour swatch. An unset colour draws a diagonal slash so it never reads as a checkbox; a
 * translucent colour sits on a checkerboard.
 */
@Composable
internal fun ColorSwatch(color: Color?, size: androidx.compose.ui.unit.Dp, tag: String? = null) {
    val colors = JewelTheme.globalColors
    val shape = RoundedCornerShape(InspectorTokens.Corner)
    val swatchBorder = studioSwatchOutlineColor(JewelTheme.isDark)
    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier),
    ) {
        if (color == null) {
            val slash = colors.outlines.error
            Canvas(Modifier.fillMaxSize().testTag("${tag ?: "swatch"}-unset")) {
                drawLine(slash, Offset(this.size.width * 0.15f, this.size.height * 0.85f), Offset(this.size.width * 0.85f, this.size.height * 0.15f), strokeWidth = 1.5.dp.toPx())
            }
        } else {
            if (color.alpha < 0.999f) CheckerboardBackground(Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(color, shape))
        }
        Box(Modifier.fillMaxSize().border(1.dp, swatchBorder, shape))
    }
}

/**
 * One-row colour control: `[20dp swatch] Fill   TokenName ▾`. Clicking opens one popover with
 * theme tokens (real swatches beside every name), a hex field, the visual picker and `Clear`.
 *
 * [onChanged] receives the new token / hex (or `null` to clear) and whether it is part of a
 * coalesced picker drag gesture. With [mixed] the selected elements have different colours: the row
 * reads `Mixed`, and the picker starts from [currentValue], the primary element's colour. A [fill]
 * that is a gradient or an image has no single colour either: the row then names its kind, and a
 * picked colour replaces it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun InspectorColorRow(
    label: String,
    currentValue: String?,
    controller: DocumentElementInspectorController,
    tagPrefix: String,
    modified: Boolean,
    onChanged: (value: String?, inGesture: Boolean) -> Unit,
    onReset: (() -> Unit)?,
    allowClear: Boolean = true,
    mixed: Boolean = false,
    fill: Fill? = null,
) {
    val editable = LocalInspectorEnabled.current
    val colors = JewelTheme.globalColors
    val fillKind = if (mixed) null else fill?.kindName()
    val sharedValue = currentValue.takeUnless { mixed }
    val valueName = if (mixed) MIXED_VALUE_PLACEHOLDER else fillKind ?: colorValueDisplayName(sharedValue)
    val doc = controller.store.document
    val themeSpec = DocumentThemeResolver.resolveThemeSpec(doc, controller.stageThemeName())
    val slidePalette = controller.activeSlide()?.let { ZoomNavigation.drawnPalette(it, doc) }
    val resolved = DocumentThemeResolver.resolveColor(currentValue, slidePalette, themeSpec)
    var open by remember(tagPrefix) { mutableStateOf(false) }

    Box {
        // The whole row (swatch, label and value) opens the popover. A raw tap detector covers the
        // gaps without merging semantics, so the swatch / value test tags stay addressable.
        // Label in the shared column, then one outlined picker (swatch and value) like Style, Font and
        // Weight (#149). Tapping anywhere on the row opens the popover too.
        InspectorRow(
            label = label,
            modifier = Modifier
                .height(InspectorTokens.RowHeight)
                .pointerInput(tagPrefix, editable) { if (editable) detectTapGestures { open = !open } }
                .testTag("ciacola-$tagPrefix-row"),
            labelStyle = inspectorBodyStyle(),
            leading = { ModifiedDot(modified = modified, label = label, tag = "ciacola-$tagPrefix", onReset = onReset) },
        ) {
            InspectorPickerButton(
                onClick = { open = !open },
                enabled = editable,
                contentDescription = "Choose $label color ($valueName)",
                modifier = Modifier.weight(1f).testTag("ciacola-$tagPrefix-token-dropdown"),
            ) {
                // The slash of an empty swatch means "no colour", which is not true for a mixed value.
                if (fill != null && fillKind != null) {
                    FillSwatch(fill, 16.dp, tag = "ciacola-$tagPrefix-swatch") { DocumentThemeResolver.resolveColor(it, slidePalette, themeSpec) }
                } else if (!mixed) {
                    ColorSwatch(resolved, 16.dp, tag = "ciacola-$tagPrefix-swatch")
                }
                Text(
                    text = valueName,
                    style = inspectorBodyStyle(),
                    color = if (sharedValue.isNullOrBlank() && fillKind == null) colors.text.info else colors.text.normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).testTag("ciacola-$tagPrefix-value-name"),
                )
            }
        }
        if (open) {
            ColorPopover(onClose = { open = false }) { dropsHex ->
                ColorPopoverContent(
                    label = label,
                    currentValue = sharedValue,
                    resolved = resolved.takeUnless { mixed },
                    pickerStart = resolved,
                    tagPrefix = tagPrefix,
                    allowClear = allowClear,
                    tokenColor = { token -> DocumentThemeResolver.resolveColor(token, slidePalette, themeSpec) },
                    onFocusChanged = { controller.textInputHasFocus = it },
                    onGestureStart = { controller.beginGesture("Adjust $label") },
                    onGestureEnd = { controller.commitGesture() },
                    onPick = { value, inGesture -> onChanged(value, inGesture) },
                    onClose = { open = false },
                    dropsHex = dropsHex,
                )
            }
        }
    }
}

/**
 * The popup of a colour popover, under the control that opens it. A click outside closes it and saves
 * a hex that is typed but not confirmed yet. `Esc` closes it and drops that hex. Colours that were
 * already picked stay in both cases. [content] is a [ColorPopoverContent], and passes its `dropsHex` on.
 */
@Composable
internal fun ColorPopover(onClose: () -> Unit, content: @Composable (dropsHex: () -> Boolean) -> Unit) {
    val density = LocalDensity.current
    val positionProvider = remember(density) {
        ColorPopoverPositionProvider(
            gapPx = with(density) { 4.dp.roundToPx() },
            marginPx = with(density) { 8.dp.roundToPx() },
        )
    }
    var escaped by remember { mutableStateOf(false) }
    val escapeLatch = remember { EscapeHoldLatch() }
    // Jewel's popup container gives the popover the native popup window's rounded corners,
    // border and shadow. A bare Popup opens a square, opaque window whose corners show black
    // around a rounded background.
    PopupContainer(
        onDismissRequest = { onClose() },
        horizontalAlignment = Alignment.End,
        popupProperties = PopupProperties(focusable = true),
        popupPositionProvider = positionProvider,
        // The popup's own Esc calls onDismissRequest, the same as a click outside, so it cannot drop the
        // hex. This one closes on the key-up, so a held Esc does not go on to the window under it.
        onPreviewKeyEvent = { event ->
            escapeLatch.closeOnRelease(event) {
                escaped = true
                onClose()
            }
        },
    ) {
        // A popup is a scene of its own: its pickers' keys need a shortcut root.
        StudioPopupShortcutRoot { content { escaped } }
    }
}

/**
 * The popover of a colour. The picker starts from [pickerStart], also when there is no one colour
 * ([resolved]) to show. While [dropsHex] is `true`, a hex in the field is not saved when the field
 * loses the focus: see [ColorPopover].
 */
@Composable
internal fun ColorPopoverContent(
    label: String,
    currentValue: String?,
    resolved: Color?,
    pickerStart: Color? = resolved,
    tagPrefix: String,
    allowClear: Boolean,
    tokenColor: (String) -> Color?,
    onFocusChanged: (Boolean) -> Unit,
    onGestureStart: () -> Unit,
    onGestureEnd: () -> Unit,
    onPick: (String?, Boolean) -> Unit,
    onClose: () -> Unit,
    dropsHex: () -> Boolean,
) {
    val accent = inspectorAccent()
    val baseColor = pickerStart ?: Color.White
    // Black, white and greys have no hue of their own. While the colour is still the one picked here,
    // the picker keeps the picked hue and saturation instead of reading them back from the hex value.
    var picked by remember(tagPrefix) { mutableStateOf<HsvColor?>(null) }
    var hsv by remember(tagPrefix, currentValue) {
        val kept = picked?.takeIf { hsvToColor(it.hue, it.saturation, it.value, it.alpha).toArgbLong() == baseColor.toArgbLong() }
        mutableStateOf(kept ?: baseColor.toHsv())
    }
    val hexText = resolved?.toHexString(includeAlpha = resolved.alpha < 0.999f) ?: ""
    val hexState = rememberTextFieldState(if (currentValue?.trim()?.startsWith("#") == true) currentValue.trim() else hexText)
    var hexFocused by remember { mutableStateOf(false) }
    // The last text that was not typed, or that was saved. Undo from the App Bar or a menu puts it back.
    var hexShown by remember { mutableStateOf(hexState.text.toString()) }
    // Outside the field, the text is always the real colour: also after a text that is not a colour. In the
    // field too while nothing is typed: another program can change the colour, and leaving must not undo that.
    LaunchedEffect(hexText, hexFocused) {
        if (hexFocused && hexState.text.toString() != hexShown) return@LaunchedEffect
        if (hexState.text.toString() != hexText) hexState.setTextAndPlaceCursorAtEnd(hexText)
        hexShown = hexText
    }
    val hexInvalid = hexFocused && hexState.text.isNotBlank() && normalizeHexColorOrNull(hexState.text.toString()) == null

    fun commitHex() {
        // The field loses the focus as the popover goes away: after Esc that changes nothing.
        if (dropsHex()) return
        val text = hexState.text.toString()
        if (text == hexShown) return
        // The stage reads only `#` spellings: a pasted `0xFFRRGGBB` is written as `#FFRRGGBB`.
        val normalized = normalizeHexColorOrNull(text) ?: return
        hexShown = text
        // The field shows a token's own colour as hex: leaving it unchanged keeps the token.
        if (normalized.equals(hexText, ignoreCase = true)) return
        if (!normalized.equals(currentValue, ignoreCase = true)) onPick(normalized, false)
    }
    // A hex typed but not yet committed (no blur or Enter) is saved when Studio leaves the deck.
    // While Studio is leaving the deck the field is read-only: its text was already flushed.
    val leaving = RegisterPendingTextEdit(
        flush = { if (hexFocused) commitHex() },
        revert = {
            val typed = hexFocused && hexState.text.toString() != hexShown
            if (typed) hexState.setTextAndPlaceCursorAtEnd(hexText)
            if (typed) hexShown = hexText
            typed
        },
    )

    Column(
        modifier = Modifier
            .width(268.dp)
            .padding(10.dp)
            .testTag("ciacola-$tagPrefix-popover"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = inspectorBodyStyle(), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (allowClear) {
                OutlinedButton(
                    enabled = LocalInspectorEnabled.current,
                    onClick = {
                        onPick(null, false)
                        onClose()
                    },
                    modifier = Modifier.testTag("ciacola-$tagPrefix-clear"),
                ) { Text("Clear", style = inspectorBodyStyle()) }
            }
        }
        Text("Theme colors", style = inspectorCaptionStyle(), color = inspectorSecondaryTextColor())
        // The list is taller than its box. The selected colour scrolls into view when the popover
        // opens, and Jewel's scrollbar follows the platform rules (on macOS it shows while scrolling).
        val listScroll = rememberScrollState()
        val selectedInView = remember { BringIntoViewRequester() }
        // Once the list has a viewport: Jewel 0.43 composes a native popup's content before it lays
        // the popup window out, and a request made before then scrolls nothing.
        val hasViewport = listScroll.viewportSize > 0
        LaunchedEffect(hasViewport) { if (hasViewport) selectedInView.bringIntoView() }
        VerticallyScrollableContainer(
            scrollState = listScroll,
            modifier = Modifier.fillMaxWidth().heightIn(max = 216.dp).testTag("ciacola-$tagPrefix-token-list"),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // One column so every token name (`Elevated Surface`, `Chip Background`) reads in full.
                for (pair in DOCUMENT_THEME_COLOR_KEYS.chunked(1)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (token in pair) {
                            val selected = token == currentValue?.trim()
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .then(if (selected) Modifier.bringIntoViewRequester(selectedInView) else Modifier)
                                    .height(22.dp)
                                    .clip(RoundedCornerShape(InspectorTokens.Corner))
                                    .then(
                                        if (selected) Modifier.background(accent.copy(alpha = 0.16f)).border(1.dp, accent, RoundedCornerShape(InspectorTokens.Corner)) else Modifier,
                                    )
                                    .clickable {
                                        onPick(token, false)
                                        onClose()
                                    }
                                    .padding(horizontal = 4.dp)
                                    .testTag("ciacola-$tagPrefix-token-$token"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                ColorSwatch(tokenColor(token), 14.dp)
                                Text(humanizeTokenKey(token), style = inspectorBodyStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Hex", style = inspectorBodyStyle(), color = inspectorSecondaryTextColor(), modifier = Modifier.width(28.dp))
            TextField(
                enabled = LocalInspectorEnabled.current,
                state = hexState,
                readOnly = leaving,
                outline = if (hexInvalid) Outline.Error else Outline.None,
                placeholder = { Text("#RRGGBB") },
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { st ->
                        if (hexFocused && !st.isFocused) commitHex()
                        hexFocused = st.isFocused
                        onFocusChanged(st.isFocused)
                    }
                    .trackAuthoringTextInputFocus()
                    // Enter commits the hex value; the field owns it ahead of the stage and timeline keys.
                    .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter)), onInvoke = ::commitHex)
                    .semantics { contentDescription = "$label hex" }
                    .testTag("ciacola-$tagPrefix-input"),
            )
        }
        HsvChannelPickers(
            tokenId = tagPrefix,
            label = label,
            color = baseColor,
            hsv = hsv,
            supportsAlpha = true,
            svTestTag = "ciacola-$tagPrefix-sv-canvas",
            hueTestTag = "ciacola-$tagPrefix-hue-bar",
            alphaTestTag = "ciacola-$tagPrefix-alpha-bar",
            onGestureStart = onGestureStart,
            onGestureEnd = onGestureEnd,
            onHsvAndColorChanged = { updated, nextColor, coalesce ->
                picked = updated
                hsv = updated
                onPick(nextColor.toHexString(includeAlpha = nextColor.alpha < 0.999f), coalesce)
            },
        )
    }
}

/**
 * Places the colour popover right-aligned under its row, flipping above when the space below is
 * too short and always keeping an 8dp margin inside the window, so its border is never clipped.
 */
internal fun colorPopoverOffset(anchor: IntRect, windowSize: IntSize, contentSize: IntSize, gapPx: Int, marginPx: Int): IntOffset {
    val maxX = (windowSize.width - contentSize.width - marginPx).coerceAtLeast(marginPx)
    val x = (anchor.right - contentSize.width).coerceIn(marginPx, maxX)
    val below = anchor.bottom + gapPx
    val above = anchor.top - gapPx - contentSize.height
    val y = when {
        below + contentSize.height <= windowSize.height - marginPx -> below
        above >= marginPx -> above
        else -> (windowSize.height - contentSize.height - marginPx).coerceAtLeast(marginPx)
    }
    return IntOffset(x, y)
}

internal class ColorPopoverPositionProvider(private val gapPx: Int, private val marginPx: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = colorPopoverOffset(anchorBounds, windowSize, popupContentSize, gapPx, marginPx)
}
