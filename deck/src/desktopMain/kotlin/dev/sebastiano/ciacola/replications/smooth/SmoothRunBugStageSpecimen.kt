package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import kotlin.math.roundToInt

private const val RUN_BUG_SENTENCE = "Watch one word fade"
private const val RUN_BUG_FROM = 15
private const val RUN_BUG_TO = 19
private const val RUN_BUG_PIXELS = 2_210

// `intro` (beat 0): the index ruler draws left to right, then the requested 15..19 range and its highlight.
private const val RULER_END = 0.45f
private const val ASK_START = 0.42f
private const val ASK_END = 0.72f
private const val HIGHLIGHT_START = 0.62f

// `runFade` (beat 1): the sentence fades as a whole, the affected range grows to 0..19, the run is outlined
// and the pixel count drops in under the red bar.
private const val FADE_END = 0.45f
private const val GOT_START = 0.12f
private const val GOT_END = 0.42f
private const val OUTLINE_START = 0.40f
private const val OUTLINE_END = 0.74f
private const val COUNT_START = 0.70f
private const val COUNT_END = 0.96f

private class RunBugLayouts(
    val sentence: TextLayoutResult,
    val boundaries: FloatArray,
    val indexLabels: Map<Int, TextLayoutResult>,
    val counterStyle: TextStyle,
)

private fun measureRunBug(measurer: TextMeasurer, sentenceStyle: TextStyle, labelStyle: TextStyle, counterStyle: TextStyle): RunBugLayouts {
    val sentence = measurer.measure(AnnotatedString(RUN_BUG_SENTENCE), sentenceStyle)
    val n = RUN_BUG_SENTENCE.length
    // Character boundary i sits at the left edge of character i (and the right edge of the last one for i == n).
    val boundaries = FloatArray(n + 1) { i -> if (i < n) sentence.getBoundingBox(i).left else sentence.getBoundingBox(n - 1).right }
    val labels = listOf(0, 5, 10, RUN_BUG_FROM, RUN_BUG_TO).associateWith { measurer.measure(AnnotatedString(it.toString()), labelStyle) }
    return RunBugLayouts(sentence, boundaries, labels, counterStyle)
}

private fun formatThousands(value: Int): String {
    val s = value.toString()
    val sb = StringBuilder()
    for ((k, c) in s.withIndex()) {
        if (k > 0 && (s.length - k) % 3 == 0) sb.append(',')
        sb.append(c)
    }
    return sb.toString()
}

private fun stagePhase(p: Float, from: Float, to: Float): Float = ((p - from) / (to - from)).coerceIn(0f, 1f)

/** Rounded rectangle path that starts at the bottom-left corner and runs clockwise (up the left side first). */
private fun clockwiseFromBottomLeft(r: Rect, radius: Float): Path = Path().apply {
    val rad = radius.coerceAtMost(minOf(r.width, r.height) / 2f)
    moveTo(r.left, r.bottom - rad)
    lineTo(r.left, r.top + rad)
    quadraticTo(r.left, r.top, r.left + rad, r.top)
    lineTo(r.right - rad, r.top)
    quadraticTo(r.right, r.top, r.right, r.top + rad)
    lineTo(r.right, r.bottom - rad)
    quadraticTo(r.right, r.bottom, r.right - rad, r.bottom)
    lineTo(r.left + rad, r.bottom)
    quadraticTo(r.left, r.bottom, r.left, r.bottom - rad)
}

private fun DrawScope.drawRangeBar(from: Float, to: Float, y: Float, height: Float, color: Color, alpha: Float) {
    if (alpha <= 0.002f || to - from < 0.5f) return
    drawRoundRect(
        color = color.copy(alpha = color.alpha * alpha),
        topLeft = Offset(from, y),
        size = Size(to - from, height),
        cornerRadius = CornerRadius(height / 2f, height / 2f),
    )
}

/**
 * `s35` "Watch one word fade": the sentence, a character-index ruler that brackets the requested
 * `updateForegroundPaint(15, 19, …)` range in yellow (beat 0), then the whole run fading together with the
 * affected range growing to 0..19, a red outline around the run and the affected pixel count (beat 1).
 * Text layouts are measured once; frames only redraw them.
 */
internal fun SpecimenBuilder.registerSkParagraphRunBugSpecimen() {
    val fadeTriggered = boolean(name = "fadeTriggered", default = false, label = "Fade Triggered")
    val intro = track(name = "intro", beat = 0, durationMs = 1_500, delayMs = 1_100, curve = Curve.Preset("linear"))
    val runFade = track(name = "runFade", beat = 1, durationMs = 2_200, curve = Curve.Preset("linear"))

    content {
        val tokens = canvasTokens()
        val settledFrames = reducedMotion || purpose == RenderPurpose.Still
        val triggered = fadeTriggered()
        val introP = when {
            settledFrames -> 1f
            triggered -> 1f
            else -> intro().coerceIn(0f, 1f)
        }
        val fadeP = when {
            !triggered -> 0f
            settledFrames -> 1f
            else -> runFade().coerceIn(0f, 1f)
        }

        val measurer = rememberTextMeasurer(cacheSize = 12)
        val layouts = remember(tokens.ink, tokens.muted) {
            measureRunBug(
                measurer,
                SmoothFonts.displayStyle(sizeSp = 60f, weight = FontWeight.Bold, color = tokens.ink),
                SmoothFonts.monoStyle(18f, FontWeight.Medium, color = tokens.muted),
                SmoothFonts.monoStyle(30f, FontWeight.Bold, color = SmoothPalette.StrawberryRed),
            )
        }
        val dashed = remember { PathEffect.dashPathEffect(floatArrayOf(14f, 9f)) }

        ProvideSurfaceBackground(tokens.background) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .then(stageInteractiveModifier())
                    .semantics { contentDescription = if (triggered) "run-bug-whole-run" else "run-bug-requested-range" },
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawRunBug(layouts, measurer, introP, fadeP, tokens.ink, tokens.muted, tokens.hairline, dashed)
                }
            }
        }
    }
}

private fun DrawScope.drawRunBug(
    layouts: RunBugLayouts,
    measurer: TextMeasurer,
    introP: Float,
    fadeP: Float,
    ink: Color,
    muted: Color,
    hairline: Color,
    dashed: PathEffect,
) {
    val sentence = layouts.sentence
    val b = layouts.boundaries
    val origin = Offset(24f, 36f)
    val textBottom = origin.y + sentence.size.height
    val rulerY = textBottom + 26f
    val labelY = rulerY + 16f
    val labelH = layouts.indexLabels.values.first().size.height
    val askY = labelY + labelH + 12f
    val gotY = askY + 22f
    val barH = 12f

    // Yellow highlight behind the requested glyphs; it is an annotation, so it does not fade with the run.
    val highlight = easeOutCubic(stagePhase(introP, HIGHLIGHT_START, 1f))
    val fadeLeft = origin.x + b[RUN_BUG_FROM] - 6f
    val fadeRight = origin.x + b[RUN_BUG_TO] + 6f
    if (highlight > 0f) {
        drawRoundRect(
            color = SmoothPalette.BananaCream,
            topLeft = Offset(fadeLeft, origin.y + 8f),
            size = Size((fadeRight - fadeLeft) * highlight, sentence.size.height - 12f),
            cornerRadius = CornerRadius(10f, 10f),
        )
    }

    // The whole paragraph fades together: that is the bug.
    val fade = easeInOutCubic(stagePhase(fadeP, 0f, FADE_END))
    drawText(sentence, topLeft = origin, alpha = 1f - 0.85f * fade)

    // Character-index ruler, drawn left to right; ticks and labels follow the sweep.
    val sweep = easeInOutCubic(stagePhase(introP, 0f, RULER_END))
    if (sweep > 0f) {
        val x0 = origin.x + b.first()
        val x1 = origin.x + b.last()
        val head = x0 + (x1 - x0) * sweep
        drawLine(hairline.copy(alpha = 1f), Offset(x0, rulerY), Offset(head, rulerY), strokeWidth = 2f)
        for (i in b.indices) {
            val x = origin.x + b[i]
            val appear = ((head - x + 40f * sweep) / 40f).coerceIn(0f, 1f)
            if (appear <= 0f) continue
            val major = i in layouts.indexLabels
            val tickH = if (major) 14f else 8f
            drawLine(
                color = (if (major) muted else hairline).copy(alpha = appear),
                start = Offset(x, rulerY),
                end = Offset(x, rulerY + tickH * appear),
                strokeWidth = if (major) 2.5f else 1.5f,
            )
            layouts.indexLabels[i]?.let { label ->
                drawText(label, topLeft = Offset(x - label.size.width / 2f, labelY + 4f * (1f - appear)), alpha = appear)
            }
        }
    }

    // Requested range 15..19 grows left to right, continuing the ruler's direction.
    val ask = easeInOutCubic(stagePhase(introP, ASK_START, ASK_END))
    val askFrom = origin.x + b[RUN_BUG_FROM]
    val askTo = origin.x + b[RUN_BUG_TO]
    if (ask > 0f) {
        drawRangeBar(askFrom, askFrom + (askTo - askFrom) * ask, askY, barH, SmoothPalette.BananaCream, 1f)
        // End caps tie the bar back to the ruler ticks.
        val capAlpha = stagePhase(introP, ASK_END - 0.08f, ASK_END)
        for (x in listOf(askFrom, askTo)) {
            drawLine(
                SmoothPalette.OliveInk.copy(alpha = 0.55f * capAlpha),
                Offset(x, askY - 4f),
                Offset(x, askY + barH + 4f),
                strokeWidth = 2f,
            )
        }
    }

    // What actually changed: 0..19. The red bar starts under the request and grows left to cover the run.
    val got = easeInOutCubic(stagePhase(fadeP, GOT_START, GOT_END))
    if (got > 0f) {
        val gotFrom = askFrom + (origin.x + b.first() - askFrom) * got
        drawRangeBar(gotFrom, askTo, gotY, barH, SmoothPalette.StrawberryRed, stagePhase(fadeP, GOT_START, GOT_START + 0.06f))
    }

    // Red dashed outline around the whole run, starting at the bottom-left where the red bar ended.
    val outline = easeInOutCubic(stagePhase(fadeP, OUTLINE_START, OUTLINE_END))
    val runRect = Rect(origin.x + b.first() - 22f, origin.y - 6f, origin.x + b.last() + 22f, textBottom + 4f)
    if (outline > 0f) {
        val full = clockwiseFromBottomLeft(runRect, 18f)
        val measure = PathMeasure().apply { setPath(full, false) }
        val segment = Path()
        measure.getSegment(0f, measure.length * outline, segment, true)
        drawPath(
            segment,
            color = SmoothPalette.StrawberryRed,
            style = Stroke(width = 4f, cap = StrokeCap.Round, pathEffect = dashed),
        )
    }

    // Affected pixel count, dropping in under the red bar it measures and counting up.
    val count = stagePhase(fadeP, COUNT_START, COUNT_END)
    if (count > 0f) {
        val value = (RUN_BUG_PIXELS * easeOutCubic(stagePhase(fadeP, COUNT_START, COUNT_END - 0.04f))).roundToInt()
        val label = measurer.measure(AnnotatedString("${formatThousands(value)} px"), layouts.counterStyle)
        val enter = easeOutCubic(stagePhase(fadeP, COUNT_START, COUNT_START + 0.14f))
        val x = origin.x + b.first()
        val y = gotY + barH + 14f - 14f * (1f - enter)
        drawText(label, topLeft = Offset(x, y), alpha = enter)
    }
}
