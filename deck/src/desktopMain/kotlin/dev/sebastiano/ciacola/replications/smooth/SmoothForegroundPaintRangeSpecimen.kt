package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.SpecimenBuilder

const val SMOOTH_FOREGROUND_PAINT_RANGE_REF: String = "smooth.foregroundPaintRange"

// Glyphs 15 until 19 are "fade", matching `updateForegroundPaint(from = 15, to = 19, …)` on the code card.
private const val PAINT_SENTENCE = "Streaming text fades in word by word."
private const val RANGE_FROM = 15
private const val RANGE_TO = 19

private const val INDEX_TRACK_MS = 3_000
private const val PAINT_TRACK_MS = 4_600

// Beat 0 (`index`): the ruler draws left to right under the glyphs, then the range lights up.
private const val TEXT_IN_END = 0.12f
private const val RULER_START = 0.10f
private const val RULER_END = 0.52f
private const val RANGE_START = 0.60f
private const val RANGE_END = 0.82f

// Beat 1 (`paint`): only the range's glyphs get a new paint every slow-motion frame.
private const val DIM_END = 0.10f
private const val PAINT_FADE_START = 0.12f
private const val PAINT_FADE_END = 0.90f
private const val PAINT_SWEEP_START = 0.10f
private const val PAINT_GHOST = 0.12f

private class PaintStage(
    val text: TextLayoutResult,
    val boundaries: FloatArray,
    val labels: Map<Int, TextLayoutResult>,
    val boldLabels: Map<Int, TextLayoutResult>,
)

private fun measurePaintStage(
    measurer: TextMeasurer,
    styleAt: (Float) -> TextStyle,
    label: TextStyle,
    boldLabel: TextStyle,
    maxWidth: Float,
): PaintStage {
    var text = measurer.measure(AnnotatedString(PAINT_SENTENCE), styleAt(60f), softWrap = false)
    if (text.size.width > maxWidth) {
        text = measurer.measure(AnnotatedString(PAINT_SENTENCE), styleAt(60f * maxWidth / text.size.width), softWrap = false)
    }
    // Glyph boundaries: the left edge of every glyph plus the right edge of the last one.
    val n = PAINT_SENTENCE.length
    val boundaries = FloatArray(n + 1) { i -> if (i < n) text.getBoundingBox(i).left else text.getBoundingBox(n - 1).right }
    // Every fifth index plus the range bounds; multiples of five right next to a bound are skipped so labels never collide.
    val labelled = (0..n step 5).filter { i -> i == RANGE_FROM || i == RANGE_TO || (kotlin.math.abs(i - RANGE_FROM) > 2 && kotlin.math.abs(i - RANGE_TO) > 2) } +
        listOf(RANGE_FROM, RANGE_TO)
    return PaintStage(
        text = text,
        boundaries = boundaries,
        labels = labelled.associateWith { measurer.measure(AnnotatedString(it.toString()), label) },
        boldLabels = listOf(RANGE_FROM, RANGE_TO).associateWith { measurer.measure(AnnotatedString(it.toString()), boldLabel) },
    )
}

/**
 * `s33` intro for Attempt #6: a shaped paragraph with a glyph-index ruler drawn under it (beat 0); glyphs 15 until 19
 * light up, and in beat 1 only those glyphs get a new paint (their alpha) every slow-motion frame while every other
 * glyph and every position stays exactly as it was. The paragraph is measured once.
 */
internal fun SpecimenBuilder.registerForegroundPaintRangeSpecimen() {
    val index = track(name = "index", beat = 0, durationMs = INDEX_TRACK_MS, delayMs = 400, curve = Curve.Preset("linear"))
    val paint = track(name = "paint", beat = 1, durationMs = PAINT_TRACK_MS, delayMs = 100, curve = Curve.Preset("linear"))

    content {
        val tokens = canvasTokens()
        val surfaceBg = effectiveBackground ?: tokens.background
        val indexP = introProgress(index)
        val paintP = introProgress(paint)
        val measurer = rememberTextMeasurer(cacheSize = 4)

        ProvideSurfaceBackground(surfaceBg) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                val widthPx = constraints.maxWidth.coerceAtLeast(200).toFloat()
                val stage = remember(tokens.ink, tokens.muted, widthPx) {
                    measurePaintStage(
                        measurer,
                        { sp -> SmoothFonts.googleSansStyle(sp, FontWeight.Medium, color = tokens.ink, lineHeightSp = sp * 1.3f) },
                        SmoothFonts.monoStyle(22f, FontWeight.Medium, color = tokens.muted),
                        SmoothFonts.monoStyle(22f, FontWeight.Bold, color = tokens.ink),
                        widthPx * 0.92f,
                    )
                }
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val textH = stage.text.size.height.toFloat()
                    val labelH = stage.labels.getValue(0).size.height.toFloat()
                    val blockH = textH + 18f + 26f + 8f + labelH
                    val at = Offset((size.width - stage.text.size.width) / 2f, (size.height - blockH) / 2f)
                    val rulerY = at.y + textH + 18f

                    drawRangeBand(stage, at, textH, indexP, paintP)
                    drawParagraph(stage, at, textH, indexP, paintP)
                    drawRuler(stage, at.x, rulerY, indexP, tokens.hairline, tokens.muted)
                }
            }
        }
    }
}

private fun x(stage: PaintStage, at: Float, glyph: Int): Float = at + stage.boundaries[glyph]

/** The highlighted range grows left to right in beat 0; in beat 1 each glyph cell flashes as its paint is updated. */
private fun DrawScope.drawRangeBand(stage: PaintStage, at: Offset, textH: Float, indexP: Float, paintP: Float) {
    val grow = easeInOutCubic(introPhase(indexP, RANGE_START, RANGE_END))
    if (grow <= 0f) return
    val left = x(stage, at.x, RANGE_FROM) - 4f
    val right = x(stage, at.x, RANGE_TO) + 4f
    drawRect(
        color = SmoothPalette.BananaCream.copy(alpha = 0.55f),
        topLeft = Offset(left, at.y + 2f),
        size = Size((right - left) * grow, textH - 4f),
    )
    val count = RANGE_TO - RANGE_FROM
    for (k in 0 until count) {
        val flash = frameSweep(paintP, k, count, PAINT_SWEEP_START, sweep = 0.03f)
        if (flash <= 0.002f) continue
        val l = x(stage, at.x, RANGE_FROM + k)
        val r = x(stage, at.x, RANGE_FROM + k + 1)
        drawRect(color = SmoothPalette.BananaCream.copy(alpha = 0.45f * flash), topLeft = Offset(l, at.y + 2f), size = Size(r - l, textH - 4f))
    }
}

/** Every glyph outside the range is drawn once and never changes; the range is drawn at its own, changing alpha. */
private fun DrawScope.drawParagraph(stage: PaintStage, at: Offset, textH: Float, indexP: Float, paintP: Float) {
    val appear = smoothstep(0f, TEXT_IN_END, indexP)
    if (appear <= 0.002f) return
    val l = x(stage, at.x, RANGE_FROM)
    val r = x(stage, at.x, RANGE_TO)
    clipRect(0f, 0f, l, size.height) { drawText(stage.text, topLeft = at, alpha = appear) }
    clipRect(r, 0f, size.width, size.height) { drawText(stage.text, topLeft = at, alpha = appear) }
    val dim = smoothstep(0f, DIM_END, paintP)
    val fadeIn = easeInOutCubic(introPhase(paintP, PAINT_FADE_START, PAINT_FADE_END))
    val base = 1f - dim * (1f - PAINT_GHOST)
    val rangeAlpha = if (paintP <= 0f) 1f else base + (1f - base) * fadeIn
    clipRect(l, 0f, r, size.height) { drawText(stage.text, topLeft = at, alpha = appear * rangeAlpha) }
}

/** Ruler line draws left to right; each glyph tick drops in as the line reaches it, with an index every five. */
private fun DrawScope.drawRuler(stage: PaintStage, atX: Float, y: Float, indexP: Float, hairline: Color, muted: Color) {
    val draw = introPhase(indexP, RULER_START, RULER_END)
    if (draw <= 0f) return
    val start = x(stage, atX, 0)
    val end = x(stage, atX, PAINT_SENTENCE.length)
    val front = start + (end - start) * draw
    drawLine(hairline, Offset(start, y), Offset(front, y), strokeWidth = 2f)
    val range = smoothstep(RANGE_START, RANGE_END, indexP)
    for (i in 0..PAINT_SENTENCE.length) {
        val tx = x(stage, atX, i)
        val reach = ((front - tx) / 40f).coerceIn(0f, 1f)
        if (reach <= 0f) break
        val major = i % 5 == 0 || i == RANGE_TO
        val bound = i == RANGE_FROM || i == RANGE_TO
        val len = (if (major) 22f else 12f) * easeOutCubic(reach)
        val tickColor = if (bound) lerpColor(hairline, SmoothPalette.OliveInk, range) else hairline
        drawLine(tickColor, Offset(tx, y), Offset(tx, y + len), strokeWidth = if (bound) 2f + range else 2f)
        val label = stage.labels[i] ?: continue
        val labelAt = Offset(tx - label.size.width / 2f, y + 30f)
        if (bound && range > 0f) {
            drawText(label, topLeft = labelAt, alpha = reach * (1f - range))
            drawText(stage.boldLabels.getValue(i), topLeft = labelAt, alpha = range)
        } else {
            drawText(label, topLeft = labelAt, alpha = reach)
        }
    }
}

private fun lerpColor(a: Color, b: Color, t: Float): Color = Color(
    red = a.red + (b.red - a.red) * t,
    green = a.green + (b.green - a.green) * t,
    blue = a.blue + (b.blue - a.blue) * t,
    alpha = a.alpha + (b.alpha - a.alpha) * t,
)
