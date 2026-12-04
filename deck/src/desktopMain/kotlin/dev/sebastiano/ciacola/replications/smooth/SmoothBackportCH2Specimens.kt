package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.SpecimenBuilder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

const val SMOOTH_ATTEMPT_COUNTER_REF: String = "smooth.attemptCounter"

/** Length of one pop-in, ka-clonk, leave cycle of [registerAttemptCounterSpecimen]. */
internal const val ATTEMPT_COUNTER_CYCLE_MS: Int = 2_600

/**
 * Where the attempt counter is at [seconds] into its cycle: pill scale and alpha, the roll of the
 * changed characters (0 = old value, 1 = new value, overshooting past 1 before it settles), and a
 * small vertical squash of the pill when the new value lands.
 */
internal data class AttemptCounterPose(
    val pillScale: Float,
    val pillAlpha: Float,
    val base: Float,
    val ring: Float,
    val squash: Float,
) {
    /** The roll of a single-step change, including the overshoot. */
    val roll: Float get() = base + ring
}

private fun clamp01(v: Float) = v.coerceIn(0f, 1f)

private fun easeOutBack(t: Float, overshoot: Float = 1.9f): Float {
    val x = clamp01(t) - 1f
    return 1f + (overshoot + 1f) * x * x * x + overshoot * x * x
}

private fun easeInCubic(t: Float): Float = clamp01(t).let { it * it * it }

internal fun attemptCounterPose(seconds: Float): AttemptCounterPose {
    // 0.00–0.32 s: the pill pops in (overshoots to ~108 % and settles).
    val popIn = clamp01(seconds / 0.32f)
    // 0.40–0.52 s: "ka" — the old value is pulled down a touch, like a cocked lever.
    // 0.52 s on: "clonk" — it snaps up, the new value overshoots and settles on a stiff spring.
    val t = seconds - 0.52f
    val base = when {
        seconds < 0.40f -> 0f
        seconds < 0.52f -> -0.12f * sin(((seconds - 0.40f) / 0.12f) * (PI.toFloat() / 2f))
        // A fast rise (0.2 s)…
        else -> -0.12f + 1.12f * (1f - (1f - clamp01(t / 0.2f)) * (1f - clamp01(t / 0.2f)))
    }
    // …that overshoots and rings out on a stiff spring around the new value.
    val ring = if (t <= 0.2f) 0f else 0.18f * exp(-11f * (t - 0.2f)) * cos(2f * PI.toFloat() * 6f * (t - 0.2f) - PI.toFloat() / 2f)
    // The pill takes the hit when the value lands.
    val landT = seconds - 0.72f
    val squash = if (landT <= 0f) 0f else 0.06f * exp(-16f * landT) * cos(2f * PI.toFloat() * 6f * landT)
    // 2.05–2.55 s: it leaves (shrinks and fades).
    val leave = easeInCubic((seconds - 2.05f) / 0.5f)
    val scale = (0.55f + 0.45f * easeOutBack(popIn)) * (1f - 0.35f * leave)
    val alpha = clamp01(popIn * 3f) * (1f - leave)
    return AttemptCounterPose(scale, alpha, base, ring, squash)
}

/**
 * Bottom-dock attempt counter for the attempts arc (`s23`–`s46`): a pill that pops in, does a
 * mechanical "ka-clonk" increment from [fromText] to [text] (only the characters that differ roll,
 * with a crisp overshoot and settle), and leaves again, all on the `clonk` track. Stills sample the
 * end of the track, where the pill has already gone.
 */
internal fun SpecimenBuilder.registerAttemptCounterSpecimen() {
    val text = string(name = "text", default = "#1", label = "New Value")
    val fromText = string(name = "fromText", default = "#0", label = "Old Value")
    val fill = color(name = "fill", default = SmoothPalette.OliveSlate, label = "Pill")
    val ink = color(name = "ink", default = SmoothPalette.GhostWhite, label = "Text")
    val clonk = track(name = "clonk", beat = 0, durationMs = ATTEMPT_COUNTER_CYCLE_MS, curve = Curve.Preset("linear"))

    content {
        val measurer = rememberTextMeasurer(cacheSize = 16)
        val density = LocalDensity.current
        val progress = clonk().coerceIn(0f, 1f)
        val newValue = text()
        val oldValue = fromText()
        val fillColor = fill()
        val inkColor = ink()

        Canvas(modifier = Modifier.fillMaxSize()) {
            if (size.width <= 1f || size.height <= 1f) return@Canvas
            if (progress <= 0f || progress >= 1f) return@Canvas
            val pose = if (reducedMotion) {
                AttemptCounterPose(1f, 1f, 1f, 0f, 0f)
            } else {
                attemptCounterPose(progress * ATTEMPT_COUNTER_CYCLE_MS / 1000f)
            }
            if (pose.pillAlpha <= 0.001f) return@Canvas

            drawAttemptCounter(measurer, density, pose, oldValue, newValue, fillColor, inkColor, size.width, size.height)
        }
    }
}

/**
 * Draws the attempt counter pill in a [boxW] × [boxH] box at the origin, at [pose]: right-aligned
 * (the bottom-dock position), or centred in the box when [centered].
 */
internal fun DrawScope.drawAttemptCounter(
    measurer: TextMeasurer,
    density: Density,
    pose: AttemptCounterPose,
    oldValue: String,
    newValue: String,
    fillColor: Color,
    inkColor: Color,
    boxW: Float,
    boxH: Float,
    centered: Boolean = false,
) {
    val h = boxH
    val sizeSp = with(density) { (h * 0.5f).toSp().value }
    val style = SmoothFonts.displayStyle(sizeSp = sizeSp, weight = FontWeight.Black, color = inkColor)
    val length = max(newValue.length, oldValue.length)
    val oldPadded = oldValue.padEnd(length)
    val newPadded = newValue.padEnd(length)
    fun layout(s: String): TextLayoutResult = measurer.measure(AnnotatedString(s), style = style)
    // Per-slot advance: the wider of the two characters, so nothing jitters as they swap.
    val slots = (0 until length).map { i ->
        val a = if (oldPadded[i] == ' ') null else layout(oldPadded[i].toString())
        val b = if (newPadded[i] == ' ') null else layout(newPadded[i].toString())
        Triple(a, b, max(a?.size?.width ?: 0, b?.size?.width ?: 0).toFloat())
    }
    val oldWidth = slots.sumOf { (it.first?.size?.width ?: 0).toDouble() }.toFloat()
    val newWidth = slots.sumOf { (it.second?.size?.width ?: 0).toDouble() }.toFloat()
    val textWidth = oldWidth + (newWidth - oldWidth) * clamp01(pose.roll)
    val padX = h * 0.42f
    val pillW = (textWidth + 2f * padX).coerceAtMost(boxW)
    val pillLeft = if (centered) (boxW - pillW) / 2f else boxW - pillW
    val center = Offset(pillLeft + pillW / 2f, h / 2f)

    withTransform({
        scale(pose.pillScale, pose.pillScale * (1f - pose.squash), center)
    }) {
        drawRoundRect(
            color = fillColor.copy(alpha = fillColor.alpha * pose.pillAlpha),
            topLeft = Offset(pillLeft, 0f),
            size = Size(pillW, h),
            cornerRadius = CornerRadius(h / 2f, h / 2f),
        )
        clipRect(left = pillLeft, top = h * 0.06f, right = pillLeft + pillW, bottom = h * 0.94f) {
            var x = pillLeft + (pillW - textWidth) / 2f
            val travel = h * 0.9f
            for ((i, slot) in slots.withIndex()) {
                val (a, b, slotW) = slot
                val changes = oldPadded[i] != newPadded[i]
                // Slots that only exist on one side grow or shrink with the roll.
                val w = when {
                    a == null -> slotW * clamp01(pose.roll)
                    b == null -> slotW * (1f - clamp01(pose.roll))
                    else -> slotW
                }
                if (!changes) {
                    a?.let { drawText(it, alpha = pose.pillAlpha, topLeft = Offset(x + (w - it.size.width) / 2f, (h - it.size.height) / 2f)) }
                } else {
                    // Digits roll through every value in between, like an odometer; anything
                    // else swaps in one step. The overshoot is always one cell's worth.
                    val from = oldPadded[i]
                    val to = newPadded[i]
                    val strip: List<TextLayoutResult?> = if (from.isDigit() && to.isDigit()) {
                        val steps = (to - from + 10) % 10
                        (0..steps).map { k -> layout(('0' + (from - '0' + k) % 10).toString()) }
                    } else {
                        listOf(a, b)
                    }
                    val pos = (strip.size - 1) * pose.base + pose.ring
                    for ((k, cell) in strip.withIndex()) {
                        if (cell == null) continue
                        val y = (h - cell.size.height) / 2f + (k - pos) * travel
                        if (y > h || y + cell.size.height < 0f) continue
                        drawText(cell, alpha = pose.pillAlpha, topLeft = Offset(x + (w - cell.size.width) / 2f, y))
                    }
                }
                x += w
            }
        }
    }
}
