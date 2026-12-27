package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextPainter
import dev.sebastiano.ciacola.document.DigitPose
import dev.sebastiano.ciacola.text.v2.MagicTextV2Drawing.drawPieceFastTranslated
import dev.sebastiano.ciacola.text.v2.MagicTextV2Drawing.drawRestParagraph
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint as SkiaPaint
import org.jetbrains.skia.Rect as SkiaRect

/**
 * Draws a text whose digits turn on wheels ([OdometerPlan]). Every frame depends only on its time.
 *
 * The first and the last frame are the text at rest. A digit that stands still, and all text that is not a
 * digit, is drawn without a layer and without a window, so nothing cuts it.
 */
internal object OdometerDrawing {
    /** Half of the time that the shutter of the pretend camera is open: a 180 degree shutter at 60 frames per second. */
    private const val HALF_SHUTTER_MS = 1000f / 240f

    /** The blur grows at the start and shrinks at the end over this time, so it does not appear at once. */
    private const val BLUR_RAMP_MS = 80f

    /** An even blur of length L spreads as much as a Gaussian blur of L / sqrt(12). */
    private val STREAK_TO_SIGMA = 1f / sqrt(12f)
    private const val SIGMA_STEP = 0.25f
    private const val MAX_SIGMA_STEPS = 255

    /** The wheels of a number widen to the widest digit in this part of the change, and go back at its end. */
    private const val WIDEN_PART = 0.12f

    private val blurs = arrayOfNulls<ImageFilter>(MAX_SIGMA_STEPS + 1)

    private class Scratch {
        val pose = DigitPose()
        val paint = SkiaPaint()
        var x = FloatArray(0)
        var low = IntArray(0)
        var high = IntArray(0)
        var turn = FloatArray(0)
        var rate = FloatArray(0)
        var alpha = FloatArray(0)

        fun fit(size: Int) {
            if (x.size >= size) return
            x = FloatArray(size)
            low = IntArray(size)
            high = IntArray(size)
            turn = FloatArray(size)
            rate = FloatArray(size)
            alpha = FloatArray(size)
        }
    }

    private val scratches: ThreadLocal<Scratch> = ThreadLocal.withInitial { Scratch() }

    /** [sizeProgress] is how far the text view is from its first to its last size, or NaN when it keeps one size. */
    fun DrawScope.drawOdometerFrame(plan: OdometerPlan, elapsedMs: Float, sizeProgress: Float) {
        val raw = elapsedMs / plan.totalMs
        if (raw <= 0f) return drawRestParagraph(plan.fromLayout)
        if (raw >= 1f) return drawRestParagraph(plan.toLayout)
        val halfShutter = HALF_SHUTTER_MS / plan.totalMs
        val travelled = abs(progressAt(plan, raw + halfShutter) - progressAt(plan, raw - halfShutter))
        val ramp = min(1f, min(elapsedMs, plan.totalMs - elapsedMs) / BLUR_RAMP_MS)
        val e = progressAt(plan, raw)
        drawRoll(plan, e, anchorProgress = if (sizeProgress.isNaN()) e else sizeProgress, shutter = travelled * ramp)
    }

    private fun progressAt(plan: OdometerPlan, raw: Float): Float =
        plan.curve.sample(raw.coerceIn(0f, 1f), plan.totalMs).coerceIn(0f, 1f)

    /**
     * One moment of the roll. [e] is the eased progress of the wheels, and [anchorProgress] that of the
     * place of each line. [shutter] is how much of [e] passes while the shutter is open.
     */
    fun DrawScope.drawRoll(plan: OdometerPlan, e: Float, anchorProgress: Float, shutter: Float) {
        val scratch = scratches.get()
        scratch.fit(plan.mostItems)
        val lines = plan.lines
        for (i in lines.indices) drawLine(plan, lines[i], e, anchorProgress, shutter, scratch)
    }

    private fun DrawScope.drawLine(
        plan: OdometerPlan,
        line: OdometerLine,
        e: Float,
        anchorProgress: Float,
        shutter: Float,
        scratch: Scratch,
    ) {
        val items = line.items
        val widen = smooth(min(1f, min(e, 1f - e) / WIDEN_PART))
        var width = 0f
        for (i in items.indices) {
            val item = items[i]
            // First each item's distance from the start of the line. The start follows from the full width.
            scratch.x[i] = width
            width += advance(item, i, e, widen, scratch)
        }
        val left = mix(line.fromAnchor, line.toAnchor, anchorProgress) - line.align * width
        val baseline = mix(line.fromBaseline, line.toBaseline, anchorProgress)

        for (i in items.indices) {
            val item = items[i]
            val digits = item.digits
            if (digits == null) {
                val layout = item.layout ?: continue
                drawFaded(
                    layout = layout,
                    x = left + scratch.x[i] - item.layoutX,
                    y = baseline - item.layoutBaseline,
                    alpha = scratch.alpha[i],
                    paint = scratch.paint,
                )
                continue
            }
            // From here on, x is the middle of the wheel.
            val end = if (i + 1 < items.size) scratch.x[i + 1] else width
            scratch.x[i] = left + (scratch.x[i] + end) / 2f + shiftAt(item, e)
            val digit = scratch.low[i]
            if (scratch.turn[i] > 0f || digit == DigitPose.BLANK) continue
            val layout = digits.layouts[digit]
            drawPieceFastTranslated(layout, scratch.x[i] - digits.advances[digit] / 2f, baseline - layout.firstBaseline)
        }

        for (i in line.windows.indices) drawWindow(plan, line, line.windows[i], baseline, shutter, scratch)
    }

    /** The space that [item] takes now. Also keeps what it shows in [scratch]. */
    private fun advance(item: OdometerItem, index: Int, e: Float, widen: Float, scratch: Scratch): Float {
        val hasFrom = !item.fromAdvance.isNaN()
        val hasTo = !item.toAdvance.isNaN()
        var advance = when {
            !hasTo -> item.fromAdvance
            !hasFrom -> item.toAdvance
            else -> mix(item.fromAdvance, item.toAdvance, e)
        }
        scratch.alpha[index] = 1f
        val motion = item.motion
        if (motion != null) {
            val pose = scratch.pose
            motion.poseAt(e, pose)
            scratch.low[index] = pose.low
            scratch.high[index] = pose.high
            scratch.turn[index] = pose.turn
            scratch.rate[index] = pose.rate
            if (motion.moves && item.digits != null) advance = mix(advance, item.digits.wheelWidth, widen)
            if (!hasFrom || !hasTo) advance *= pose.visibility
        } else if (item.mark != null) {
            val alpha = item.mark.visibilityAt(e, scratch.pose)
            scratch.alpha[index] = alpha
            advance *= alpha
        }
        return advance
    }

    private fun shiftAt(item: OdometerItem, e: Float): Float = when {
        item.toShift.isNaN() -> item.fromShift
        item.fromShift.isNaN() -> item.toShift
        else -> mix(item.fromShift, item.toShift, e)
    }

    /** Draws the turning wheels of [line] that use [digits], and then closes the window over them. */
    private fun DrawScope.drawWindow(
        plan: OdometerPlan,
        line: OdometerLine,
        digits: OdometerDigits,
        baseline: Float,
        shutter: Float,
        scratch: Scratch,
    ) {
        val items = line.items
        var left = Float.POSITIVE_INFINITY
        var right = Float.NEGATIVE_INFINITY
        for (i in items.indices) {
            if (items[i].digits !== digits || scratch.turn[i] <= 0f) continue
            left = min(left, scratch.x[i])
            right = max(right, scratch.x[i])
        }
        if (left > right) return
        // Far enough that the window cuts no digit at its sides, also not a slanted one.
        val side = digits.wheelWidth / 2f + digits.height
        left -= side
        right += side
        val middle = baseline + digits.middle
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            native.save()
            val window = SkiaRect.makeLTRB(left, middle - digits.reach, right, middle + digits.reach)
            native.clipRect(window)
            native.saveLayer(window, null)
            for (i in items.indices) {
                if (items[i].digits !== digits || scratch.turn[i] <= 0f) continue
                val streak = scratch.rate[i] * shutter * OdometerDrum.SPACING * digits.height
                val blur = blurFor(streak * STREAK_TO_SIGMA)
                if (blur != null) {
                    scratch.paint.reset()
                    scratch.paint.imageFilter = blur
                    native.saveLayer(null, scratch.paint)
                }
                drawDigit(digits, scratch.low[i], -scratch.turn[i], scratch.x[i], middle)
                drawDigit(digits, scratch.high[i], 1f - scratch.turn[i], scratch.x[i], middle)
                if (blur != null) {
                    native.restore()
                    scratch.paint.imageFilter = null
                }
            }
            native.translate(0f, middle)
            drawRect(
                brush = digits.window,
                topLeft = Offset(left, -digits.reach),
                size = Size(plan.windowWidth, digits.reach * 2f),
                blendMode = BlendMode.DstIn,
            )
            native.restore()
            native.restore()
        }
    }

    /** One digit on the wheel, [turn] digits below its front. */
    private fun DrawScope.drawDigit(digits: OdometerDigits, digit: Int, turn: Float, middleX: Float, middleY: Float) {
        val scale = OdometerDrum.scale(turn)
        if (digit == DigitPose.BLANK || scale <= 0f) return
        val layout = digits.layouts[digit]
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            native.save()
            native.translate(middleX - digits.advances[digit] / 2f, middleY + OdometerDrum.offset(turn) * digits.height)
            native.scale(1f, scale)
            native.translate(0f, -digits.middle - layout.firstBaseline)
            TextPainter.paint(canvas, layout)
            native.restore()
        }
    }

    private fun DrawScope.drawFaded(layout: TextLayoutResult, x: Float, y: Float, alpha: Float, paint: SkiaPaint) {
        if (alpha <= 0.0005f) return
        if (alpha >= 0.999f) return drawPieceFastTranslated(layout, x, y)
        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            paint.reset()
            paint.color = (alpha * 255f).roundToInt().coerceIn(0, 255) shl 24
            native.saveLayer(null, paint)
            drawPieceFastTranslated(layout, x, y)
            native.restore()
        }
    }

    /** A blur that only goes up and down, or `null` when it is too small to see. */
    private fun blurFor(sigma: Float): ImageFilter? {
        val step = (sigma / SIGMA_STEP).roundToInt().coerceAtMost(MAX_SIGMA_STEPS)
        if (step <= 0) return null
        return blurs[step] ?: ImageFilter.makeBlur(0f, step * SIGMA_STEP, FilterTileMode.DECAL).also { blurs[step] = it }
    }

    private fun smooth(t: Float): Float = t * t * (3f - 2f * t)

    private fun mix(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
