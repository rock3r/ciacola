package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenScope
import dev.sebastiano.ciacola.document.TrackHandle

/*
 * Shared helpers for the candidate-intro specimens (`s23`, `s30`, `s33`, `s37`): track progress that settles in
 * stills, phase windows, clockwise outline line-draws and the slow-motion "frame sweep" highlight.
 */

/** Track progress, settled to 0 or 1 in stills and under reduced motion so every beat rests on its end state. */
internal fun SpecimenScope.introProgress(handle: TrackHandle): Float =
    if (reducedMotion || purpose == RenderPurpose.Still) (if (beat >= handle.beat) 1f else 0f) else handle().coerceIn(0f, 1f)

/** Where [p] sits inside the window [from]..[to], clamped to 0..1. */
internal fun introPhase(p: Float, from: Float, to: Float): Float = ((p - from) / (to - from)).coerceIn(0f, 1f)

/** A rounded rectangle traced clockwise from its top-left corner, so every outline draws on the same way. */
internal fun clockwiseOutline(box: Rect, radius: Float): Path = Path().apply {
    val r = radius.coerceAtMost(box.height / 2f).coerceAtMost(box.width / 2f)
    moveTo(box.left + r, box.top)
    lineTo(box.right - r, box.top)
    quadraticTo(box.right, box.top, box.right, box.top + r)
    lineTo(box.right, box.bottom - r)
    quadraticTo(box.right, box.bottom, box.right - r, box.bottom)
    lineTo(box.left + r, box.bottom)
    quadraticTo(box.left, box.bottom, box.left, box.bottom - r)
    lineTo(box.left, box.top + r)
    quadraticTo(box.left, box.top, box.left + r, box.top)
}

/** Draws the first [drawn] fraction of [outline] (full when 1), reusing [segment] and [measure] to stay allocation-free. */
internal fun DrawScope.drawOutlinePart(
    outline: Path,
    drawn: Float,
    segment: Path,
    measure: PathMeasure,
    color: Color,
    width: Float = 2.5f,
) {
    if (drawn <= 0.002f) return
    val stroke = Stroke(width = width)
    if (drawn >= 1f) {
        drawPath(outline, color = color, style = stroke)
        return
    }
    measure.setPath(outline, false)
    segment.reset()
    measure.getSegment(0f, measure.length * easeInOutCubic(drawn), segment, true)
    drawPath(segment, color = color, style = stroke)
}

/**
 * Slow-motion frame sweep: from [start] on, every [period] of track progress a highlight runs across [count] items
 * left to right in [sweep], each item lit for [flash]. Returns 0..1 for item [index]; it fades out before the end of
 * the track so the last frame rests clean.
 */
internal fun frameSweep(
    p: Float,
    index: Int,
    count: Int,
    start: Float,
    period: Float = 0.105f,
    sweep: Float = 0.055f,
    flash: Float = 0.04f,
    end: Float = 0.99f,
): Float {
    if (p < start || p >= 1f) return 0f
    val local = (p - start) % period
    val hit = sweep * index / (count - 1).coerceAtLeast(1)
    val t = (local - hit) / flash
    if (t < 0f || t > 1f) return 0f
    val tail = 1f - smoothstep(end - 0.06f, end, p)
    return (if (t < 0.3f) t / 0.3f else 1f - (t - 0.3f) / 0.7f) * tail
}
