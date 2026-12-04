package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import kotlin.math.floor
import kotlin.math.roundToInt

/** The static instances the display face ships, lightest to heaviest. */
private val RAMP_WEIGHTS = listOf(
    FontWeight.Normal,
    FontWeight.Medium,
    FontWeight.SemiBold,
    FontWeight.Bold,
    FontWeight.ExtraBold,
    FontWeight.Black,
)

private class RampLayout(val layout: TextLayoutResult, val wordStart: Float, val wordEnd: Float)

/**
 * Draws `prefix + word` where [word] ramps from Normal to Black at [weight] (`0..1`) while its colour
 * lerps from [prefixColor] to [wordColor] and a [highlight] rectangle wipes in behind it ([wipe], `0..1`).
 *
 * The face only has static instances, so the heavier of the two nearest instances fades in over the lighter one. Both are
 * stretched horizontally to the interpolated word width, so the letters stay aligned and the highlight
 * tracks the word as it widens. Layouts are measured once; frames only clip, scale and redraw them.
 */
@Composable
internal fun WeightRampText(
    prefix: String,
    word: String,
    style: TextStyle,
    prefixColor: Color,
    wordColor: Color,
    highlight: Color,
    weight: Float,
    wipe: Float,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer(cacheSize = RAMP_WEIGHTS.size)
    val layouts = remember(prefix, word, style) {
        RAMP_WEIGHTS.map { w ->
            val text = buildAnnotatedString {
                append(prefix)
                withStyle(SpanStyle(fontWeight = w)) { append(word) }
            }
            val layout = measurer.measure(text, style)
            RampLayout(
                layout = layout,
                wordStart = layout.getHorizontalPosition(prefix.length, usePrimaryDirection = true),
                wordEnd = layout.getHorizontalPosition(prefix.length + word.length, usePrimaryDirection = true),
            )
        }
    }
    Canvas(modifier = modifier) {
        drawWeightRamp(layouts, prefixColor, wordColor, highlight, weight.coerceIn(0f, 1f), wipe.coerceIn(0f, 1f))
    }
}

private fun DrawScope.drawWeightRamp(
    layouts: List<RampLayout>,
    prefixColor: Color,
    wordColor: Color,
    highlight: Color,
    weight: Float,
    wipe: Float,
) {
    val pos = weight * (layouts.size - 1)
    val lowIndex = floor(pos).toInt().coerceIn(0, layouts.size - 2)
    val t = (pos - lowIndex).coerceIn(0f, 1f)
    val low = layouts[lowIndex]
    val high = layouts[lowIndex + 1]
    val base = layouts[0].layout
    // Round like Alignment.CenterStart does for the BasicText this hands over to (and back from), so
    // the text doesn't shift by a subpixel when the ramp starts and ends.
    val top = ((size.height - base.size.height) / 2f).roundToInt().toFloat()
    val origin = Offset(0f, top)

    val start = low.wordStart
    val width = (low.wordEnd - low.wordStart) + ((high.wordEnd - high.wordStart) - (low.wordEnd - low.wordStart)) * t
    val lineTop = base.getLineTop(0)
    val lineBottom = base.getLineBottom(0)

    if (wipe > 0f) {
        drawRect(
            color = highlight,
            topLeft = Offset(origin.x + start, origin.y + lineTop),
            size = Size(width * wipe, lineBottom - lineTop),
        )
    }

    // The prefix is identical in every layout.
    clipRect(right = origin.x + start) {
        drawText(base, color = prefixColor, topLeft = origin)
    }

    val color = lerp(prefixColor, wordColor, weight)
    // Heavier instances cover the lighter ones once stretched to the same width, so the lighter one stays
    // opaque underneath while the heavier one fades in on top: no dip in ink density mid-crossfade.
    drawStretchedWord(low, origin, width, color, 1f)
    drawStretchedWord(high, origin, width, color, t)
}

private fun DrawScope.drawStretchedWord(ramp: RampLayout, origin: Offset, targetWidth: Float, color: Color, alpha: Float) {
    if (alpha <= 0.002f) return
    val natural = (ramp.wordEnd - ramp.wordStart).coerceAtLeast(1f)
    val pivot = Offset(origin.x + ramp.wordStart, origin.y)
    clipRect(left = origin.x + ramp.wordStart - 1f, right = origin.x + ramp.wordStart + targetWidth + 8f) {
        scale(scaleX = targetWidth / natural, scaleY = 1f, pivot = pivot) {
            clipRect(left = origin.x + ramp.wordStart) {
                drawText(ramp.layout, color = color, topLeft = origin, alpha = alpha)
            }
        }
    }
}
