package dev.sebastiano.ciacola.replications.smooth

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextPainter
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SpecimenBuilder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
/* Measure-once word layout and draw-time painting shared by the burst replay views. */

internal data class RawWordLineBox(
    val wordIndex: Int,
    val line: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

internal data class MeasuredWordBox(
    val wordIndex: Int,
    val line: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val clipLeft: Float,
    val clipRight: Float,
    val clipTop: Float,
    val clipBottom: Float,
)

internal class MeasuredWordsLayout(
    val layout: TextLayoutResult,
    val wordRanges: List<IntRange>,
    val wordBoxes: List<MeasuredWordBox>,
    val wordBoundsByIndex: Array<Rect?>,
    val wordEndLine: IntArray,
)

internal fun buildMeasuredWordsLayout(
    layout: TextLayoutResult,
    wordRanges: List<IntRange>,
): MeasuredWordsLayout {
    val textLen = layout.layoutInput.text.length
    val perLineRaw = LinkedHashMap<Int, MutableList<RawWordLineBox>>()
    val wordBounds = arrayOfNulls<Rect>(wordRanges.size)
    val wordEndLine = IntArray(wordRanges.size)

    for ((wordIndex, range) in wordRanges.withIndex()) {
        var uLeft = Float.POSITIVE_INFINITY
        var uTop = Float.POSITIVE_INFINITY
        var uRight = Float.NEGATIVE_INFINITY
        var uBottom = Float.NEGATIVE_INFINITY
        var lastLine = 0
        val lineAcc = LinkedHashMap<Int, FloatArray>(2)
        for (ci in range) {
            if (ci < 0 || ci >= textLen) break
            val line = layout.getLineForOffset(ci)
            lastLine = line
            val box = layout.getBoundingBox(ci)
            if (box.left < uLeft) uLeft = box.left
            if (box.top < uTop) uTop = box.top
            if (box.right > uRight) uRight = box.right
            if (box.bottom > uBottom) uBottom = box.bottom
            val acc = lineAcc.getOrPut(line) {
                floatArrayOf(
                    Float.POSITIVE_INFINITY,
                    Float.POSITIVE_INFINITY,
                    Float.NEGATIVE_INFINITY,
                    Float.NEGATIVE_INFINITY,
                )
            }
            if (box.left < acc[0]) acc[0] = box.left
            if (box.top < acc[1]) acc[1] = box.top
            if (box.right > acc[2]) acc[2] = box.right
            if (box.bottom > acc[3]) acc[3] = box.bottom
        }
        wordEndLine[wordIndex] = lastLine
        if (uLeft.isFinite() && uRight > uLeft && uBottom > uTop) {
            wordBounds[wordIndex] = Rect(uLeft, uTop, uRight, uBottom)
        }
        for ((line, acc) in lineAcc) {
            if (acc[0].isFinite() && acc[2] > acc[0] && acc[3] > acc[1]) {
                perLineRaw.getOrPut(line) { ArrayList() } += RawWordLineBox(
                    wordIndex = wordIndex,
                    line = line,
                    left = acc[0],
                    top = acc[1],
                    right = acc[2],
                    bottom = acc[3],
                )
            }
        }
    }

    var maxGlyphRight = layout.size.width.toFloat()
    for (boxes in perLineRaw.values) {
        for (b in boxes) {
            if (b.right + 4f > maxGlyphRight) maxGlyphRight = b.right + 4f
        }
    }

    val sortedLines = perLineRaw.keys.sorted()
    val finalBoxes = ArrayList<MeasuredWordBox>(wordRanges.size)
    for (line in sortedLines) {
        val lineBoxes = perLineRaw.getValue(line)
        lineBoxes.sortBy { it.left }
        val lineTop = if (line == 0) minOf(0f, layout.getLineTop(line)) else layout.getLineTop(line)
        val lineBottom = if (line == layout.lineCount - 1) {
            maxOf(layout.size.height.toFloat(), layout.getLineBottom(line))
        } else {
            layout.getLineBottom(line)
        }
        for (k in lineBoxes.indices) {
            val cur = lineBoxes[k]
            val clipLeft = if (k == 0) 0f else (lineBoxes[k - 1].right + cur.left) * 0.5f
            val clipRight = if (k == lineBoxes.lastIndex) {
                maxGlyphRight
            } else {
                (cur.right + lineBoxes[k + 1].left) * 0.5f
            }
            finalBoxes += MeasuredWordBox(
                wordIndex = cur.wordIndex,
                line = cur.line,
                left = cur.left,
                top = cur.top,
                right = cur.right,
                bottom = cur.bottom,
                clipLeft = clipLeft,
                clipRight = clipRight,
                clipTop = lineTop,
                clipBottom = lineBottom,
            )
        }
    }

    return MeasuredWordsLayout(
        layout = layout,
        wordRanges = wordRanges,
        wordBoxes = finalBoxes,
        wordBoundsByIndex = wordBounds,
        wordEndLine = wordEndLine,
    )
}

@Composable
internal fun rememberMeasuredWordsLayout(
    words: List<String>,
    textStyle: TextStyle,
    maxWidthPx: Int,
    measurer: TextMeasurer,
): MeasuredWordsLayout {
    val fullText = remember(words) { words.joinToString(" ") }
    val wordRanges = remember(words) {
        val list = ArrayList<IntRange>(words.size)
        var cursor = 0
        for (w in words) {
            list += cursor until (cursor + w.length)
            cursor += w.length + 1
        }
        list
    }
    return remember(fullText, wordRanges, textStyle, maxWidthPx) {
        val layout = measurer.measure(
            text = AnnotatedString(fullText),
            style = textStyle,
            constraints = Constraints(maxWidth = maxWidthPx.coerceAtLeast(1)),
        )
        buildMeasuredWordsLayout(layout, wordRanges)
    }
}

internal data class PaintedClipRun(
    val color: Color,
    val alphaByte: Int,
    val clipLeft: Float,
    val clipTop: Float,
    var clipRight: Float,
    val clipBottom: Float,
    val line: Int,
)

/**
 * Paints [measured] up to [visibleWordCount] words with per-word color and alpha directly in draw,
 * coalescing contiguous same-style words horizontally and across identical full lines so the
 * paragraph is measured once and never re-shaped per frame.
 */
internal fun DrawScope.drawMeasuredWords(
    measured: MeasuredWordsLayout,
    visibleWordCount: Int,
    baseColor: Color,
    colorOf: (Int) -> Color,
    alphaOf: (Int) -> Float,
) {
    if (visibleWordCount <= 0 || measured.wordBoxes.isEmpty()) return
    val lineRuns = ArrayList<PaintedClipRun>(16)
    var cur: PaintedClipRun? = null
    for (box in measured.wordBoxes) {
        if (box.wordIndex >= visibleWordCount) {
            cur = null
            continue
        }
        val alpha = alphaOf(box.wordIndex).coerceIn(0f, 1f)
        val alphaByte = (alpha * 255f).roundToInt()
        if (alphaByte <= 0) {
            cur = null
            continue
        }
        val color = colorOf(box.wordIndex)
        val existing = cur
        if (
            existing != null &&
            existing.line == box.line &&
            existing.color == color &&
            existing.alphaByte == alphaByte &&
            abs(existing.clipRight - box.clipLeft) <= 0.5f
        ) {
            existing.clipRight = box.clipRight
        } else {
            val next = PaintedClipRun(
                color = color,
                alphaByte = alphaByte,
                clipLeft = box.clipLeft,
                clipTop = box.clipTop,
                clipRight = box.clipRight,
                clipBottom = box.clipBottom,
                line = box.line,
            )
            lineRuns += next
            cur = next
        }
    }

    var i = 0
    while (i < lineRuns.size) {
        val run = lineRuns[i]
        var bottom = run.clipBottom
        var j = i + 1
        while (j < lineRuns.size) {
            val next = lineRuns[j]
            if (
                next.color == run.color &&
                next.alphaByte == run.alphaByte &&
                abs(next.clipLeft - run.clipLeft) <= 0.5f &&
                abs(next.clipRight - run.clipRight) <= 0.5f &&
                abs(next.clipTop - bottom) <= 0.5f
            ) {
                bottom = next.clipBottom
                j++
            } else {
                break
            }
        }
        val resolvedAlpha = run.alphaByte / 255f
        clipRect(
            left = run.clipLeft,
            top = run.clipTop,
            right = run.clipRight,
            bottom = bottom,
        ) {
            if (run.color == baseColor) {
                drawText(measured.layout, alpha = resolvedAlpha)
            } else {
                drawText(
                    measured.layout,
                    color = run.color.copy(alpha = (run.color.alpha * resolvedAlpha).coerceIn(0f, 1f)),
                )
            }
        }
        i = j
    }
}
