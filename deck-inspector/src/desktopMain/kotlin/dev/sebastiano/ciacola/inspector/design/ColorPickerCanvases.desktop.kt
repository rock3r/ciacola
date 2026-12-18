@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.inspector.design

import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.foundation.shortcut.claimKeyEvent
import androidx.compose.ui.input.key.KeyEvent
import dev.sebastiano.ciacola.ui.EditDrags

@Composable
internal fun SaturationValueCanvas(
    tokenId: String,
    label: String,
    hsv: HsvColor,
    onGestureStart: () -> Unit,
    onGestureEnd: () -> Unit,
    onSatValChanged: (saturation: Float, value: Float, coalesce: Boolean) -> Unit,
    testTag: String = "design-color-$tokenId-sv-canvas",
) {
    val globalColors = JewelTheme.globalColors
    val focusRingColor = rememberAccessibleFocusRingColor()
    val latestHsv by rememberUpdatedState(hsv)
    val latestOnGestureStart by rememberUpdatedState(onGestureStart)
    val latestOnGestureEnd by rememberUpdatedState(onGestureEnd)
    val latestOnSatValChanged by rememberUpdatedState(onSatValChanged)
    val focusRequester = remember { FocusRequester() }
    val hueColor = hsvToColor(hsv.hue, 1f, 1f, 1f)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(112.dp)
            .clip(RoundedCornerShape(5.dp))
            .border(1.dp, globalColors.borders.normal, RoundedCornerShape(5.dp))
            .focusRequester(focusRequester)
            // The arrows move the picked saturation (left / right) and value (up / down) while focused.
            .claimKeyEvent(matcher = { ev -> ev.isArrowKeyDown() }) { ev ->
                val step = 0.05f
                when (ev.key) {
                    Key.DirectionLeft ->
                        latestOnSatValChanged((latestHsv.saturation - step).coerceIn(0f, 1f), latestHsv.value, false)
                    Key.DirectionRight ->
                        latestOnSatValChanged((latestHsv.saturation + step).coerceIn(0f, 1f), latestHsv.value, false)
                    Key.DirectionUp ->
                        latestOnSatValChanged(latestHsv.saturation, (latestHsv.value + step).coerceIn(0f, 1f), false)
                    else ->
                        latestOnSatValChanged(latestHsv.saturation, (latestHsv.value - step).coerceIn(0f, 1f), false)
                }
            }
            .designActivatableFocus(focusRingColor, cornerRadius = 5.dp, makeFocusable = true)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    runCatching { focusRequester.requestFocus() }
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    latestOnGestureStart()
                    val drag = EditDrags.begin()
                    try {
                        latestOnSatValChanged(
                            (down.position.x / w).coerceIn(0f, 1f),
                            (1f - down.position.y / h).coerceIn(0f, 1f),
                            true,
                        )
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull() ?: break
                            if (!ch.pressed) break
                            ch.consume()
                            // Esc or Undo rolled the gesture back: the rest of this drag changes nothing.
                            if (drag.cancelled) continue
                            latestOnSatValChanged(
                                (ch.position.x / w).coerceIn(0f, 1f),
                                (1f - ch.position.y / h).coerceIn(0f, 1f),
                                true,
                            )
                        }
                    } finally {
                        EditDrags.end(drag)
                        if (!drag.cancelled) latestOnGestureEnd()
                    }
                }
            }
            .testTag(testTag)
            .semantics {
                contentDescription = "$label saturation and brightness picker"
                stateDescription = "Saturation ${(hsv.saturation * 100).toInt()}%, Brightness ${(hsv.value * 100).toInt()}%"
            },
    ) {
        drawRect(Brush.horizontalGradient(listOf(Color.White, hueColor)))
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
        val thumb = Offset(hsv.saturation * size.width, (1f - hsv.value) * size.height)
        drawCircle(color = Color.Black.copy(alpha = 0.65f), radius = 6.5f, center = thumb, style = Stroke(width = 2.5f))
        drawCircle(color = Color.White, radius = 5.5f, center = thumb, style = Stroke(width = 2f))
    }
}

@Composable
internal fun HueSliderBar(
    tokenId: String,
    label: String,
    hue: Float,
    onGestureStart: () -> Unit,
    onGestureEnd: () -> Unit,
    onHueChanged: (Float, coalesce: Boolean) -> Unit,
    testTag: String = "design-color-$tokenId-hue-bar",
) {
    val spectrum = remember {
        listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)
    }
    HorizontalColorChannelBar(
        testTag = testTag,
        contentDescriptionText = "$label hue slider",
        stateDescriptionText = "${hue.toInt()} degrees",
        fraction = (hue / 360f).coerceIn(0f, 1f),
        keyStepFraction = 5f / 360f,
        wrapAround = true,
        showCheckerboard = false,
        onGestureStart = onGestureStart,
        onGestureEnd = onGestureEnd,
        onFractionChanged = { f, coalesce -> onHueChanged((f * 360f).coerceIn(0f, 360f), coalesce) },
    ) {
        drawRect(Brush.horizontalGradient(spectrum))
    }
}

@Composable
internal fun AlphaSliderBar(
    tokenId: String,
    label: String,
    color: Color,
    alpha: Float,
    onGestureStart: () -> Unit,
    onGestureEnd: () -> Unit,
    onAlphaChanged: (Float, coalesce: Boolean) -> Unit,
    testTag: String = "design-color-$tokenId-alpha-bar",
) {
    val opaque = color.copy(alpha = 1f)
    HorizontalColorChannelBar(
        testTag = testTag,
        contentDescriptionText = "$label alpha slider",
        stateDescriptionText = "${(alpha * 100).toInt()} percent",
        fraction = alpha.coerceIn(0f, 1f),
        keyStepFraction = 0.05f,
        wrapAround = false,
        showCheckerboard = true,
        onGestureStart = onGestureStart,
        onGestureEnd = onGestureEnd,
        onFractionChanged = onAlphaChanged,
    ) {
        drawRect(Brush.horizontalGradient(listOf(opaque.copy(alpha = 0f), opaque)))
    }
}

@Composable
private fun HorizontalColorChannelBar(
    testTag: String,
    contentDescriptionText: String,
    stateDescriptionText: String,
    fraction: Float,
    keyStepFraction: Float,
    wrapAround: Boolean,
    showCheckerboard: Boolean,
    onGestureStart: () -> Unit,
    onGestureEnd: () -> Unit,
    onFractionChanged: (Float, coalesce: Boolean) -> Unit,
    drawGradient: DrawScope.() -> Unit,
) {
    val globalColors = JewelTheme.globalColors
    val focusRingColor = rememberAccessibleFocusRingColor()
    val latestFraction by rememberUpdatedState(fraction)
    val latestOnGestureStart by rememberUpdatedState(onGestureStart)
    val latestOnGestureEnd by rememberUpdatedState(onGestureEnd)
    val latestOnFractionChanged by rememberUpdatedState(onFractionChanged)
    val focusRequester = remember { FocusRequester() }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(16.dp)
            .clip(RoundedCornerShape(4.dp))
            .border(1.dp, globalColors.borders.normal, RoundedCornerShape(4.dp))
            .focusRequester(focusRequester)
            // Left / right move the slider while focused.
            .claimKeyEvent(
                matcher = { ev -> ev.isArrowKeyDown() && (ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight) },
            ) { ev ->
                val delta = if (ev.key == Key.DirectionLeft) -keyStepFraction else keyStepFraction
                val next = if (wrapAround) {
                    ((latestFraction + delta) + 1f) % 1f
                } else {
                    (latestFraction + delta).coerceIn(0f, 1f)
                }
                latestOnFractionChanged(next, false)
            }
            .designActivatableFocus(focusRingColor, cornerRadius = 4.dp, makeFocusable = true)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    runCatching { focusRequester.requestFocus() }
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    latestOnGestureStart()
                    val drag = EditDrags.begin()
                    try {
                        latestOnFractionChanged((down.position.x / w).coerceIn(0f, 1f), true)
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull() ?: break
                            if (!ch.pressed) break
                            ch.consume()
                            if (drag.cancelled) continue
                            latestOnFractionChanged((ch.position.x / w).coerceIn(0f, 1f), true)
                        }
                    } finally {
                        EditDrags.end(drag)
                        if (!drag.cancelled) latestOnGestureEnd()
                    }
                }
            }
            .testTag(testTag)
            .semantics {
                contentDescription = contentDescriptionText
                stateDescription = stateDescriptionText
            },
    ) {
        if (showCheckerboard) {
            CheckerboardBackground(Modifier.fillMaxSize())
        }
        Canvas(Modifier.fillMaxSize()) {
            drawGradient()
            val x = fraction.coerceIn(0f, 1f) * size.width
            drawLine(Color.Black.copy(alpha = 0.7f), Offset(x, 0f), Offset(x, size.height), strokeWidth = 4f)
            drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2f)
        }
    }
}

@Composable
internal fun CheckerboardBackground(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val cell = 6.dp.toPx()
        val cols = (size.width / cell).toInt() + 1
        val rows = (size.height / cell).toInt() + 1
        // jewel-exception: the transparency checkerboard is the same grey pair in every theme
        val (light, dark) = Color(0xFFD8D8D8) to Color(0xFFA8A8A8)
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                drawRect(
                    color = if ((r + c) % 2 == 0) light else dark,
                    topLeft = Offset(c * cell, r * cell),
                    size = Size(cell, cell),
                )
            }
        }
    }
}

/** A key-down of one of the four arrows, with any modifiers. */
private fun KeyEvent.isArrowKeyDown(): Boolean =
    type == KeyEventType.KeyDown &&
        (key == Key.DirectionLeft || key == Key.DirectionRight || key == Key.DirectionUp || key == Key.DirectionDown)
