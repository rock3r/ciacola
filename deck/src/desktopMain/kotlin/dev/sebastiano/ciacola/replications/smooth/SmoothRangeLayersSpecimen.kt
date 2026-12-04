package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import dev.sebastiano.ciacola.document.TrackHandle

const val SMOOTH_RANGE_LAYERS_REF: String = "smooth.rangeLayers"

private const val RANGE_SENTENCE = "proof next works"

/** Alpha each fading range settles at inside its own layer. */
private val RANGE_ALPHAS = floatArrayOf(1f, 0.6f, 0.28f)

/** The host selection covers the first two ranges. */
private const val SELECTED_RANGES = 2

private fun rangePhase(p: Float, from: Float, to: Float): Float = ((p - from) / (to - from)).coerceIn(0f, 1f)

/** The host layout, the word boxes in it, and one synthetic layout per range (here, per word). */
private class RangeWords(val layout: TextLayoutResult, val boxes: List<Rect>, val ranges: List<TextLayoutResult>)

private fun roundedRectFromBottomLeft(r: Rect, radius: Float): Path = Path().apply {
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

private fun DrawScope.drawTrimmedOutline(r: Rect, trim: Float, color: Color, width: Float, dash: PathEffect) {
    if (trim <= 0f) return
    val full = roundedRectFromBottomLeft(r, 16f)
    val measure = PathMeasure().apply { setPath(full, false) }
    val segment = Path()
    measure.getSegment(0f, measure.length * trim.coerceIn(0f, 1f), segment, true)
    drawPath(segment, color = color, style = Stroke(width = width, cap = StrokeCap.Round, pathEffect = dash))
}

/**
 * `s29` (Attempt #3, never built): synthetic per-range layouts. The sentence lifts off its host text into one
 * layer per fading range, each at its own alpha (`layers` track). Then a selection drag lands on the host
 * underneath, while the ranges people actually see stay unselected (`wall` track).
 * Text is measured once; frames only clip and redraw it.
 */
internal fun SpecimenBuilder.registerRangeLayersSpecimen() {
    val layers = track(name = "layers", beat = 0, durationMs = 1_800, delayMs = 250, curve = Curve.Preset("linear"))
    val wall = track(name = "wall", beat = 1, durationMs = 1_900, curve = Curve.Preset("linear"))

    content {
        val tokens = canvasTokens()
        val settled = reducedMotion || purpose == RenderPurpose.Still
        fun progress(handle: TrackHandle): Float =
            if (settled) (if (beat >= handle.beat) 1f else 0f) else handle().coerceIn(0f, 1f)
        val layersP = progress(layers)
        val wallP = progress(wall)

        val measurer = rememberTextMeasurer(cacheSize = 4)
        val words = remember(tokens.ink) {
            val style = SmoothFonts.editorialStyle(96f, FontWeight.Bold, italic = true, color = tokens.ink)
            val layout = measurer.measure(AnnotatedString(RANGE_SENTENCE), style)
            val ranges = RANGE_SENTENCE.split(' ').map { measurer.measure(AnnotatedString(it), style) }
            val boxes = mutableListOf<Rect>()
            var start = 0
            for (word in RANGE_SENTENCE.split(' ')) {
                val first = layout.getBoundingBox(start)
                val last = layout.getBoundingBox(start + word.length - 1)
                boxes += Rect(first.left, layout.getLineTop(0), last.right, layout.getLineBottom(0))
                start += word.length + 1
            }
            RangeWords(layout, boxes, ranges)
        }
        val dash = remember { PathEffect.dashPathEffect(floatArrayOf(14f, 9f)) }

        ProvideSurfaceBackground(effectiveBackground ?: tokens.background) {
            Canvas(modifier = Modifier.fillMaxSize().then(stageInteractiveModifier())) {
                drawRangeLayers(words, layersP, wallP, tokens.ink, tokens.muted, dash)
            }
        }
    }
}

private fun DrawScope.drawRangeLayers(
    words: RangeWords,
    layersP: Float,
    wallP: Float,
    ink: Color,
    muted: Color,
    dash: PathEffect,
) {
    if (layersP <= 0f) return
    val layout = words.layout
    val lineH = layout.size.height.toFloat()
    val hostOrigin = Offset((size.width - layout.size.width) / 2f, size.height - lineH - 8f)

    val appear = easeOutCubic(rangePhase(layersP, 0f, 0.18f))
    val lift = easeInOutCubic(rangePhase(layersP, 0.2f, 0.62f))
    val cards = rangePhase(layersP, 0.45f, 0.8f)
    val fade = easeInOutCubic(rangePhase(layersP, 0.6f, 1f))

    // Host text: full ink until the ranges lift off it, then a ghost of the layout that still owns selection.
    val hostAlpha = appear * (1f - 0.8f * lift)
    drawText(layout, color = muted.copy(alpha = 1f), topLeft = hostOrigin, alpha = hostAlpha * lift)
    drawText(layout, color = ink, topLeft = hostOrigin, alpha = hostAlpha * (1f - lift))

    // Host selection sweeps across the first ranges, on the host layer.
    val sweep = easeInOutCubic(rangePhase(wallP, 0f, 0.45f))
    if (sweep > 0f) {
        val left = words.boxes.first().left
        val right = words.boxes[SELECTED_RANGES - 1].right
        val head = left + (right - left) * sweep
        drawRect(
            color = SmoothPalette.Turquoise.copy(alpha = 0.45f),
            topLeft = Offset(hostOrigin.x + left, hostOrigin.y + 6f),
            size = androidx.compose.ui.geometry.Size(head - left, lineH - 12f),
        )
        drawLine(
            color = SmoothPalette.Turquoise,
            start = Offset(hostOrigin.x + head, hostOrigin.y + 2f),
            end = Offset(hostOrigin.x + head, hostOrigin.y + lineH - 2f),
            strokeWidth = 4f,
            cap = StrokeCap.Round,
        )
    }

    // One synthetic layout per range, lifted into its own layer and drawn at that range's alpha.
    val liftY = -(lineH + 70f) * lift
    val spread = 46f * lift
    val mark = rangePhase(wallP, 0.5f, 0.85f)
    for ((i, box) in words.boxes.withIndex()) {
        val dx = (i - 1) * spread
        val at = Offset(hostOrigin.x + dx, hostOrigin.y + liftY)
        val alpha = appear * lift * (1f + (RANGE_ALPHAS[i] - 1f) * fade)
        if (alpha > 0.002f) {
            val range = words.ranges[i]
            val firstGlyphLeft = range.getBoundingBox(0).left
            drawText(range, color = ink, topLeft = Offset(at.x + box.left - firstGlyphLeft, at.y + box.top), alpha = alpha)
        }
        val card = Rect(at.x + box.left - 24f, at.y + box.top - 4f, at.x + box.right + 24f, at.y + box.bottom + 4f)
        val staggered = rangePhase(cards, i * 0.2f, i * 0.2f + 0.6f)
        if (staggered > 0f) {
            drawRoundRect(
                color = SmoothPalette.OliveSlate.copy(alpha = 0.06f * staggered),
                topLeft = card.topLeft,
                size = card.size,
                cornerRadius = CornerRadius(16f, 16f),
            )
        }
        drawTrimmedOutline(card, staggered, SmoothPalette.OliveSlate.copy(alpha = 0.8f), 2.5f, dash)
        // Broken: these ranges are selected on the host, yet nothing selected shows where people look.
        if (i < SELECTED_RANGES) {
            val trim = rangePhase(mark, i * 0.25f, i * 0.25f + 0.75f)
            drawTrimmedOutline(card.inflate(10f), trim, SmoothPalette.StrawberryRed, 4f, dash)
        }
    }
}
