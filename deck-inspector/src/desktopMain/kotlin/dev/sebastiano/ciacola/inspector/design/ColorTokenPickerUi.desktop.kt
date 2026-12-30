@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import dev.bnorm.storyboard.easel.isEnterKey
import dev.sebastiano.ciacola.ui.FallbackFocusTarget
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.ciacola.ui.RegisterPendingTextEdit
import dev.sebastiano.ciacola.ui.fallbackFocusTarget
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.inspector.element.ColorPopoverPositionProvider
import org.jetbrains.jewel.ui.component.PopupContainer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import java.util.Locale
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Outline
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextField
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.theme.colorPalette
import org.jetbrains.jewel.ui.typography
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.claimKeyEvent
import org.jetbrains.jewel.foundation.shortcut.claimShortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioPopupShortcutRoot
import androidx.compose.ui.input.key.KeyEvent

/**
 * Defines the semantic background pairing used to compute live WCAG 2.1 contrast and 1-click Fix AA.
 */
@Immutable
data class ContrastPairing(
    val targetLabel: String,
    val primaryBackground: Color,
    val secondaryBackground: Color? = null,
    val enforceAaWarning: Boolean = true,
)

private val FixAaButtonHeight = 22.dp

/** Size of a theme colour's swatch in the Deck Theme dialog, ring included. */
internal val ThemeColorSwatchSize = 20.dp

/**
 * A theme colour's 20dp swatch. A 1dp ring in Jewel's normal border colour sits around it, with a
 * 1dp gap in the panel colour, so a swatch close to the panel colour still shows its edge (a dark
 * Background on a dark dialog, a white Elevated Surface on a light one). A translucent colour sits on
 * a checkerboard.
 */
@Composable
internal fun ThemeColorSwatch(color: Color, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(4.dp)
    val innerShape = RoundedCornerShape(2.dp)
    Box(
        modifier = modifier
            .size(ThemeColorSwatchSize)
            .border(1.dp, JewelTheme.globalColors.borders.normal, shape)
            .padding(2.dp)
            .clip(innerShape),
    ) {
        CheckerboardBackground(Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(color, innerShape))
    }
}

/**
 * A theme colour's swatch. Click, Enter or Space opens the HSV picker (hex, [presetSwatches] and,
 * with [contrastPairing], contrast against it) in a popover. A picker session edits live:
 * [onColorChanged] applies each change inside one gesture, closing the popover calls [onCommit]
 * and Esc calls [onCancel], so a session is one undo step or nothing.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ThemeColorSwatchPicker(
    tokenId: String,
    label: String,
    color: Color,
    enabled: Boolean,
    presetSwatches: List<Color>,
    contrastPairing: ContrastPairing?,
    onColorChanged: (Color) -> Boolean,
    onCommit: () -> Unit,
    onCancel: () -> Unit,
) {
    val focusRingColor = rememberAccessibleFocusRingColor()
    var open by remember(tokenId) { mutableStateOf(false) }
    val hexText = color.toHexString()

    // One box for the swatch and its popover, so an open popover adds no spacing to the caller's row.
    Box {
        Tooltip(tooltip = { Text("Edit $label color ($hexText)") }) {
            Box(
                modifier = Modifier
                    .designActivatableFocus(focusRingColor, cornerRadius = 4.dp)
                    // Enter or Space opens the popover on key-down (the clickable would wait for key-up).
                    .claimKeyEvent(matcher = { ev -> ev.opensSwatch() }, enabled = enabled) { open = true }
                    .clickable(enabled = enabled, role = Role.Button) { open = true }
                    .semantics {
                        contentDescription = "Edit $label color"
                        stateDescription = hexText
                    }
                    .testTag("ciacola-doc-theme-color-swatch-$tokenId"),
            ) {
                ThemeColorSwatch(color, Modifier.testTag("ciacola-doc-theme-color-swatch-fill-$tokenId"))
            }
        }

        if (open) {
            // Whether this session has changed the colour, so closing commits or reverts it.
            var changed by remember { mutableStateOf(false) }
            fun change(next: Color) {
                // The hex field loses the focus as the popover goes away: after Esc that changes nothing.
                if (open && onColorChanged(next)) changed = true
            }
            // Takes a short hex still in the field, which is not a colour until it is confirmed.
            var confirmHex by remember { mutableStateOf({}) }
            fun close(revert: Boolean) {
                if (!revert) confirmHex()
                if (changed) if (revert) onCancel() else onCommit()
                changed = false
                open = false
            }
            // Closing the Deck Theme dialog or switching its tab with the picker open keeps the session.
            DisposableEffect(Unit) { onDispose { if (changed) onCommit() } }
            val density = LocalDensity.current
            val positionProvider = remember(density) {
                ColorPopoverPositionProvider(gapPx = with(density) { 4.dp.roundToPx() }, marginPx = with(density) { 8.dp.roundToPx() })
            }
            // The popover holds the keyboard when it opens, so Esc reaches it. It is not a Tab stop:
            // it covers the whole popup and draws no focus ring.
            val popoverFocus = remember { FallbackFocusTarget() }
            val escapeLatch = remember { EscapeHoldLatch() }
            // Jewel's popup container gives the popover the native popup window's rounded corners,
            // border and shadow. A bare Popup opens a square, opaque window whose corners show black
            // around a rounded background.
            PopupContainer(
                onDismissRequest = { close(revert = false) },
                horizontalAlignment = Alignment.End,
                popupProperties = PopupProperties(focusable = true),
                popupPositionProvider = positionProvider,
                // Esc reverts the colour and closes the popover. Left by hand: the popup treats Esc as a
                // back press and dismisses itself (committing) before its content would see the key. It
                // closes on the key-up, so a held Esc does not close the dialog under it too.
                onPreviewKeyEvent = { ev -> escapeLatch.closeOnRelease(ev) { close(revert = true) } },
            ) {
                StudioPopupShortcutRoot {
                    Column(
                        modifier = Modifier
                            .width(268.dp)
                            .fallbackFocusTarget(popoverFocus)
                            .padding(10.dp)
                            .testTag("design-color-$tokenId-popover"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            // As tall as with Fix AA, so the square below stays under the pointer when a drag shows or hides it.
                            modifier = Modifier.fillMaxWidth().heightIn(min = FixAaButtonHeight),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = label,
                                style = JewelTheme.typography.regular.copy(fontWeight = FontWeight.SemiBold),
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (contrastPairing != null) {
                                ContrastRatioControls(tokenId = tokenId, color = color, pairing = contrastPairing, onFixAa = ::change)
                            }
                        }
                        InlineHsvColorEditor(
                            tokenId = tokenId,
                            label = label,
                            color = color,
                            supportsAlpha = false,
                            presetSwatches = presetSwatches,
                            // The whole popover session is the gesture, not each drag.
                            onGestureStart = {},
                            onGestureEnd = {},
                            onColorChanged = { next, _ -> change(next) },
                            onTextInputFocusChanged = {},
                            onConfirmHexChanged = { confirmHex = it },
                            // Studio leaves the deck, or changes its mode, with the popover open.
                            onSaveSession = {
                                if (changed) onCommit()
                                changed = false
                            },
                        )
                    }
                }
            }
            LaunchedEffect(Unit) { popoverFocus.requestFocus() }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContrastRatioControls(
    tokenId: String,
    color: Color,
    pairing: ContrastPairing,
    onFixAa: (Color) -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val palette = JewelTheme.colorPalette
    val isDark = JewelTheme.isDark
    val focusRingColor = rememberAccessibleFocusRingColor()

    val ratio = worstWcagContrastRatio(
        foreground = color,
        primaryBackground = pairing.primaryBackground,
        secondaryBackground = pairing.secondaryBackground,
    )
    val passesAa = ratio >= 4.5f
    val passesAaa = ratio >= 7.0f
    val formattedRatio = "%.1f".format(Locale.US, ratio)
    val grade = when {
        passesAaa -> "AAA"
        passesAa -> "AA"
        else -> "Low"
    }
    val warnColor = palette.yellowOrNull(if (isDark) 6 else 5) ?: JewelTheme.globalColors.outlines.warning
    val passColor = palette.greenOrNull(if (isDark) 6 else 5) ?: JewelTheme.globalColors.outlines.focused
    val pillAccent = if (passesAa || !pairing.enforceAaWarning) passColor else warnColor
    val pillShape = RoundedCornerShape(4.dp)

    Tooltip(
        tooltip = {
            val statusText = if (passesAa) "passes WCAG AA (≥ 4.5:1)" else "below WCAG AA (< 4.5:1)"
            Text("Contrast vs ${pairing.targetLabel}: $formattedRatio:1 — $statusText")
        },
    ) {
        Box(
            modifier = Modifier
                .background(pillAccent.copy(alpha = 0.16f), pillShape)
                .border(1.dp, pillAccent.copy(alpha = 0.65f), pillShape)
                .padding(horizontal = 5.dp, vertical = 2.dp)
                .testTag("design-color-$tokenId-contrast-badge")
                .semantics {
                    contentDescription = "Contrast $formattedRatio to 1, $grade against ${pairing.targetLabel}"
                },
        ) {
            Text(
                text = "$formattedRatio:1 $grade",
                style = JewelTheme.typography.small.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = globalColors.text.normal,
                maxLines = 1,
            )
        }
    }

    if (!passesAa && pairing.enforceAaWarning) {
        Tooltip(
            tooltip = {
                Text("Fix AA: nudge lightness until contrast ≥ 4.55:1 against ${pairing.targetLabel}")
            },
        ) {
            OutlinedButton(
                onClick = {
                    val fixed = fixColorForWcagAa(
                        foreground = color,
                        primaryBackground = pairing.primaryBackground,
                        secondaryBackground = pairing.secondaryBackground,
                        targetRatio = 4.55f,
                    )
                    onFixAa(fixed)
                },
                modifier = Modifier
                    .height(FixAaButtonHeight)
                    .designActivatableFocus(focusRingColor)
                    .testTag("design-color-$tokenId-fix-aa"),
            ) {
                Text("Fix AA", style = JewelTheme.typography.small, maxLines = 1)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun InlineHsvColorEditor(
    tokenId: String,
    label: String,
    color: Color,
    supportsAlpha: Boolean,
    presetSwatches: List<Color>,
    onGestureStart: () -> Unit,
    onGestureEnd: () -> Unit,
    onColorChanged: (Color, coalesce: Boolean) -> Unit,
    onTextInputFocusChanged: (Boolean) -> Unit,
    onConfirmHexChanged: (() -> Unit) -> Unit,
    onSaveSession: () -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val focusRingColor = rememberAccessibleFocusRingColor()
    var localHsv by remember(tokenId) { mutableStateOf(color.toHsv()) }

    LaunchedEffect(color) {
        val currentFromLocal = hsvToColor(localHsv.hue, localHsv.saturation, localHsv.value, localHsv.alpha)
        if (currentFromLocal.toArgbLong() != color.toArgbLong()) {
            localHsv = color.toHsv()
        }
    }

    val hexState = rememberTextFieldState(initialText = color.toHexString(includeAlpha = supportsAlpha))
    var hexError by remember(tokenId) { mutableStateOf<String?>(null) }
    var hexHasFocus by remember(tokenId) { mutableStateOf(false) }
    var lastProgrammaticHex by remember(tokenId) { mutableStateOf(color.toHexString(includeAlpha = supportsAlpha)) }

    LaunchedEffect(color, supportsAlpha, hexHasFocus) {
        val formatted = color.toHexString(includeAlpha = supportsAlpha)
        val rawCurrent = hexState.text.toString()
        val parsedCurrent = parseHexColorOrNull(rawCurrent, defaultAlpha = localHsv.alpha)
        val hasUnsupportedAlphaDigits = !supportsAlpha &&
            rawCurrent.trim()
                .removePrefix("#")
                .removePrefix("0x")
                .removePrefix("0X")
                .removeSuffix("L")
                .removeSuffix("l")
                .length == 8
        if (!hexHasFocus || (!hasUnsupportedAlphaDigits && parsedCurrent?.toArgbLong() != color.toArgbLong())) {
            lastProgrammaticHex = formatted
            if (hexState.text.toString() != formatted) {
                hexState.setTextAndPlaceCursorAtEnd(formatted)
            }
            hexError = null
        }
    }

    fun applyHex(text: String, parsed: Color) {
        hexError = null
        // The field's text is the colour now, so typing an earlier colour again is a change too.
        lastProgrammaticHex = text
        if (parsed.toArgbLong() != color.toArgbLong()) {
            localHsv = parsed.toHsv()
            onColorChanged(parsed, false)
        }
    }

    /** The long form of a short hex in the field, or `null` when the text is anything else. */
    fun shortHexInFull(): String? {
        val text = hexState.text.toString()
        if (parseHexColorOrNull(text) != null) return null
        return normalizeHexColorOrNull(text)?.takeIf { supportsAlpha || it.length == 7 }
    }

    // A short hex is also the start of a long one: it becomes the colour on Enter, on leaving the
    // field and on closing the popover, not while typing.
    fun confirmShortHex() {
        val full = shortHexInFull() ?: return
        val parsed = parseHexColorOrNull(full, defaultAlpha = localHsv.alpha) ?: return
        hexState.setTextAndPlaceCursorAtEnd(full)
        applyHex(full, parsed)
    }
    SideEffect { onConfirmHexChanged(::confirmShortHex) }

    val leaving = RegisterPendingTextEdit(
        flush = {
            confirmShortHex()
            onSaveSession()
        },
        revert = {
            // Only text that is not a colour yet: a full hex is in the theme already.
            val typed = hexHasFocus && parseHexColorOrNull(hexState.text.toString()) == null
            if (typed) {
                val shown = color.toHexString(includeAlpha = supportsAlpha)
                lastProgrammaticHex = shown
                hexState.setTextAndPlaceCursorAtEnd(shown)
            }
            typed
        },
        inOpenGesture = true,
    )

    val liveText = hexState.text.toString()
    LaunchedEffect(liveText) {
        val currentText = hexState.text.toString()
        if (!hexHasFocus || currentText.equals(lastProgrammaticHex, ignoreCase = true)) {
            hexError = null
            return@LaunchedEffect
        }
        val cleanedDigits = currentText.trim()
            .removePrefix("#")
            .removePrefix("0x")
            .removePrefix("0X")
            .removeSuffix("L")
            .removeSuffix("l")
        val parsed = if (!supportsAlpha && cleanedDigits.length == 8) {
            null
        } else {
            parseHexColorOrNull(currentText, defaultAlpha = localHsv.alpha)
        }
        when {
            parsed != null -> applyHex(currentText, parsed)
            shortHexInFull() != null -> hexError = null
            else -> hexError = if (supportsAlpha) "Use #RRGGBB or #AARRGGBB" else "Use #RRGGBB"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HsvChannelPickers(
            tokenId = tokenId,
            label = label,
            color = color,
            hsv = localHsv,
            supportsAlpha = supportsAlpha,
            svTestTag = "design-color-$tokenId-sv-canvas",
            hueTestTag = "design-color-$tokenId-hue-bar",
            alphaTestTag = "design-color-$tokenId-alpha-bar",
            onGestureStart = onGestureStart,
            onGestureEnd = onGestureEnd,
            onHsvAndColorChanged = { updated, nextColor, coalesce ->
                localHsv = updated
                onColorChanged(nextColor, coalesce)
            },
        )

        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Tooltip(tooltip = { Text("Enter #RRGGBB" + if (supportsAlpha) " or #AARRGGBB" else "") }) {
                    Text(
                        text = "Hex",
                        style = JewelTheme.typography.small,
                        color = globalColors.text.info,
                    )
                }
                // The popover opens on a click: keep ⌘A in this field from showing touch handles (CMP-8946).
                NoTouchSelectionHandles {
                    TextField(
                        state = hexState,
                        readOnly = leaving,
                        outline = if (hexError != null) Outline.Error else Outline.None,
                        placeholder = { Text(if (supportsAlpha) "#AARRGGBB" else "#RRGGBB") },
                        modifier = Modifier
                            .width(124.dp)
                            .trackAuthoringTextInputFocus()
                            // Enter confirms the hex; the field owns it ahead of the stage and timeline keys.
                            .claimShortcut(JewelKeySequence(JewelKeyStroke(Key.Enter)), onInvoke = ::confirmShortHex)
                            .designActivatableFocus(focusRingColor) { focused ->
                                if (hexHasFocus && !focused) confirmShortHex()
                                hexHasFocus = focused
                                onTextInputFocusChanged(focused)
                            }
                            .testTag("design-color-$tokenId-hex"),
                    )
                }
                Text(
                    text = "H:${localHsv.hue.toInt()}° S:${(localHsv.saturation * 100).toInt()}% V:${(localHsv.value * 100).toInt()}%",
                    style = JewelTheme.typography.small.copy(fontFamily = FontFamily.Monospace),
                    color = globalColors.text.info,
                    maxLines = 1,
                )
            }
            if (hexError != null) {
                InfoText(
                    text = hexError!!,
                    color = globalColors.outlines.error,
                    modifier = Modifier.testTag("design-color-$tokenId-hex-error"),
                )
            }
        }

        ColorPresetSwatchStrip(
            selectedColor = color,
            presetSwatches = presetSwatches,
            supportsAlpha = supportsAlpha,
            tooltipForSwatch = { hex -> "Apply $hex" },
            contentDescriptionForSwatch = { hex -> "Preset swatch $hex" },
            swatchTestTag = { index -> "design-color-$tokenId-preset-$index" },
            onSwatchPicked = { applied ->
                localHsv = applied.toHsv()
                onColorChanged(applied, false)
            },
        )
    }
}

@Composable
internal fun HsvChannelPickers(
    tokenId: String,
    label: String,
    color: Color,
    hsv: HsvColor,
    supportsAlpha: Boolean,
    svTestTag: String,
    hueTestTag: String,
    alphaTestTag: String,
    onGestureStart: () -> Unit,
    onGestureEnd: () -> Unit,
    onHsvAndColorChanged: (HsvColor, Color, coalesce: Boolean) -> Unit,
) {
    fun currentBaseHsv(): HsvColor {
        val currentFromLocal = hsvToColor(hsv.hue, hsv.saturation, hsv.value, hsv.alpha)
        return if (currentFromLocal.toArgbLong() != color.toArgbLong()) color.toHsv() else hsv
    }

    SaturationValueCanvas(
        tokenId = tokenId,
        label = label,
        hsv = hsv,
        testTag = svTestTag,
        onGestureStart = onGestureStart,
        onGestureEnd = onGestureEnd,
        onSatValChanged = { sat, value, coalesce ->
            val base = currentBaseHsv()
            // Without an alpha slider the colour keeps its alpha too, as it does with a typed hex.
            val pickedAlpha = resolvePickedAlpha(base.alpha)
            val updated = base.copy(saturation = sat, value = value, alpha = pickedAlpha)
            onHsvAndColorChanged(updated, hsvToColor(updated.hue, updated.saturation, updated.value, updated.alpha), coalesce)
        },
    )

    HueSliderBar(
        tokenId = tokenId,
        label = label,
        hue = hsv.hue,
        testTag = hueTestTag,
        onGestureStart = onGestureStart,
        onGestureEnd = onGestureEnd,
        onHueChanged = { hue, coalesce ->
            val base = currentBaseHsv()
            val pickedAlpha = resolvePickedAlpha(base.alpha)
            val updated = base.copy(hue = hue, alpha = pickedAlpha)
            onHsvAndColorChanged(updated, hsvToColor(updated.hue, updated.saturation, updated.value, updated.alpha), coalesce)
        },
    )

    if (supportsAlpha) {
        AlphaSliderBar(
            tokenId = tokenId,
            label = label,
            color = hsvToColor(hsv.hue, hsv.saturation, hsv.value, hsv.alpha),
            alpha = hsv.alpha,
            testTag = alphaTestTag,
            onGestureStart = onGestureStart,
            onGestureEnd = onGestureEnd,
            onAlphaChanged = { alpha, coalesce ->
                val base = currentBaseHsv()
                val updated = base.copy(alpha = alpha)
                onHsvAndColorChanged(updated, hsvToColor(updated.hue, updated.saturation, updated.value, updated.alpha), coalesce)
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun ColorPresetSwatchStrip(
    selectedColor: Color,
    presetSwatches: List<Color>,
    supportsAlpha: Boolean,
    tooltipForSwatch: (String) -> String,
    contentDescriptionForSwatch: (String) -> String,
    swatchTestTag: (Int) -> String,
    onSwatchPicked: (Color) -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val focusRingColor = rememberAccessibleFocusRingColor()

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        presetSwatches.forEachIndexed { index, swatch ->
            val swatchHex = swatch.toHexString(includeAlpha = supportsAlpha && swatch.alpha < 0.999f)
            val isSelected = swatch.toArgbLong() == selectedColor.toArgbLong()
            Tooltip(tooltip = { Text(tooltipForSwatch(swatchHex)) }) {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .designActivatableFocus(focusRingColor, cornerRadius = 4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .border(
                            width = if (isSelected) 2.dp else 1.dp,
                            color = if (isSelected) globalColors.outlines.focused else globalColors.borders.normal,
                            shape = RoundedCornerShape(4.dp),
                        )
                        .clickable {
                            val applied = if (supportsAlpha) swatch else swatch.copy(alpha = 1f)
                            onSwatchPicked(applied)
                        }
                        .testTag(swatchTestTag(index))
                        .semantics {
                            role = Role.Button
                            contentDescription = contentDescriptionForSwatch(swatchHex)
                        },
                ) {
                    if (swatch.alpha < 0.999f) {
                        CheckerboardBackground(Modifier.fillMaxSize())
                    }
                    Box(Modifier.fillMaxSize().background(swatch))
                }
            }
        }
    }
}

/** A key-down of Enter or Space, which opens a colour swatch's popover. */
private fun KeyEvent.opensSwatch(): Boolean =
    type == KeyEventType.KeyDown && (key.isEnterKey() || key == Key.Spacebar)
