package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * What [MarkGeometry] needs from a laid-out text: its lines and the edges of each character, in the
 * text's own coordinates. The renderer adapts the text layout the stage draws, so a mark sits on the
 * glyphs exactly where they are drawn.
 */
interface MarkTextMetrics {
    val textLength: Int
    val lineCount: Int
    fun lineStart(line: Int): Int

    /** End of [line] (exclusive), not counting a line break. */
    fun lineEnd(line: Int): Int
    fun lineTop(line: Int): Float
    fun lineBottom(line: Int): Float
    fun lineBaseline(line: Int): Float
    fun charLeft(offset: Int): Float
    fun charRight(offset: Int): Float
    fun charAt(offset: Int): Char

    /**
     * The largest font size from [start] to [end] (exclusive) on [line], as a fraction of the size that
     * gives the line its height. `1` when the whole line has one size.
     */
    fun sizeShare(line: Int, start: Int, end: Int): Float = 1f

    /** Whether the character at [offset] is part of a run that reads from right to left. */
    fun isRightToLeft(offset: Int): Boolean = false

    /** Whether the paragraph of [line] reads from right to left. */
    fun isLineRightToLeft(line: Int): Boolean = false
}

/** A part of one line that a mark covers, in the text's coordinates. The pen covers it in its reading direction. */
@Immutable
data class MarkLine(
    val left: Float,
    val right: Float,
    val top: Float,
    val bottom: Float,
    val baseline: Float,
    /** How large the marked letters are for this line, see [MarkTextMetrics.sizeShare]. */
    val sizeShare: Float = 1f,
    val isRightToLeft: Boolean = false,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/** One visible piece of a mark while it draws in or erases: [left]..[right] of line [line]. */
@Immutable
data class MarkSpan(val line: Int, val left: Float, val right: Float)

object MarkGeometry {

    /**
     * One [MarkLine] per line that [range] covers. A line's piece runs from the left edge of its
     * first marked character to the right edge of its last one; spaces at the end of a wrapped
     * line are left out, so a highlight never runs past the last word. Lines with nothing but
     * spaces or a line break in the range are skipped.
     *
     * In a line that mixes text directions, the marked characters can have others between them. Such a
     * line has more than one piece, in reading order.
     */
    fun lines(metrics: MarkTextMetrics, range: IntRange): List<MarkLine> {
        val length = metrics.textLength
        val first = range.first.coerceAtLeast(0)
        val last = range.last.coerceAtMost(length - 1)
        if (first > last || metrics.lineCount <= 0) return emptyList()
        val out = ArrayList<MarkLine>(2)
        for (line in 0 until metrics.lineCount) {
            val ls = metrics.lineStart(line)
            val le = metrics.lineEnd(line)
            var s = max(first, ls)
            var e = min(last + 1, le) // exclusive
            while (s < e && metrics.charAt(s).isLineSpace()) s++
            while (e > s && metrics.charAt(e - 1).isLineSpace()) e--
            if (s >= e) continue
            val share = metrics.sizeShare(line, s, e)
            for (piece in pieces(metrics, line, s until e)) {
                out += MarkLine(
                    piece.left, piece.right, metrics.lineTop(line), metrics.lineBottom(line), metrics.lineBaseline(line), share, piece.isRightToLeft,
                )
            }
        }
        return out
    }

    /** Neighbouring marked characters on one line. [first] is the first of them in reading order. */
    private class Piece(val first: Int, val left: Float, val right: Float, val isRightToLeft: Boolean)

    /** The characters of [marked] on [line], in as many pieces as the unmarked characters between them ask for. */
    private fun pieces(metrics: MarkTextMetrics, line: Int, marked: IntRange): List<Piece> {
        val runs = ArrayList<Piece>(1)
        var start = marked.first
        while (start <= marked.last) {
            val rtl = metrics.isRightToLeft(start)
            var left = Float.POSITIVE_INFINITY
            var right = Float.NEGATIVE_INFINITY
            var i = start
            while (i <= marked.last && metrics.isRightToLeft(i) == rtl) {
                left = min(left, min(metrics.charLeft(i), metrics.charRight(i)))
                right = max(right, max(metrics.charLeft(i), metrics.charRight(i)))
                i++
            }
            if (right > left) runs += Piece(start, left, right, rtl)
            start = i
        }
        if (runs.size <= 1) return runs
        val unmarked = (metrics.lineStart(line) until metrics.lineEnd(line))
            .filter { it !in marked && !metrics.charAt(it).isLineSpace() }
            .map { (metrics.charLeft(it) + metrics.charRight(it)) / 2f }
        val joined = ArrayList<Piece>(runs.size)
        for (run in runs.sortedBy { it.left }) {
            val last = joined.lastOrNull()
            if (last == null || unmarked.any { it > last.right && it < run.left }) {
                joined += run
            } else {
                joined[joined.lastIndex] =
                    Piece(min(last.first, run.first), last.left, max(last.right, run.right), metrics.isLineRightToLeft(line))
            }
        }
        return joined.sortedBy { it.first }
    }

    /**
     * The visible pieces of [lines] when the pen has covered [from]..[to] of their total length
     * (both fractions, 0..1). The pen moves at one speed across all lines, so each line takes a
     * share of the time in proportion to its width, and lines draw one after another in reading
     * order. A right-to-left line draws from its right end. `0..1` is the whole mark; an empty list when nothing is visible.
     */
    fun penSpans(lines: List<MarkLine>, from: Float, to: Float): List<MarkSpan> {
        val total = lines.sumOf { it.width.toDouble() }.toFloat()
        if (total <= 0f) return emptyList()
        val a = from.coerceIn(0f, 1f) * total
        val b = to.coerceIn(0f, 1f) * total
        if (b <= a) return emptyList()
        val out = ArrayList<MarkSpan>(lines.size)
        var cum = 0f
        for ((index, line) in lines.withIndex()) {
            val w = line.width
            val l = (a - cum).coerceIn(0f, w)
            val r = (b - cum).coerceIn(0f, w)
            if (r > l) out += if (line.isRightToLeft) MarkSpan(index, line.right - r, line.right - l) else MarkSpan(index, line.left + l, line.left + r)
            cum += w
        }
        return out
    }

    /**
     * [lines] widened by [padding] (a fraction of each line's height) on both sides. A highlighter
     * pads its band; the other styles pad the stroke so it reaches a little past the glyphs.
     */
    fun padded(lines: List<MarkLine>, padding: Float): List<MarkLine> =
        if (padding == 0f) lines else lines.map { it.copy(left = it.left - it.height * padding, right = it.right + it.height * padding) }

    private fun Char.isLineSpace(): Boolean = this == ' ' || this == '\t' || this == '\n' || this == '\r' || this == ' '
}

/**
 * The outline of a felt-tip highlighter stroke: a band with slightly wavy top and bottom edges, a
 * small tilt along the line, and rounded ends with a little roughness. Everything is a pure
 * function of the seed and the band's position, so the same mark draws the same band on every
 * frame and every export, and a band drawing in only grows: its edges never shimmer.
 */
object MarkerBand {

    /**
     * The band of [line] covering [visibleLeft]..[visibleRight], with its vertical centre at the
     * line's centre and [extent] of the line's height. Returns polygon points `x0, y0, x1, y1, …`,
     * or an empty array when the visible part is too thin to draw.
     */
    fun outline(
        line: MarkLine,
        visibleLeft: Float,
        visibleRight: Float,
        extent: Float,
        seed: Int,
        lineIndex: Int,
        edgeSamples: Int = 24,
        capSamples: Int = 10,
    ): FloatArray {
        val vl = max(visibleLeft, line.left)
        val vr = min(visibleRight, line.right)
        if (vr - vl < 0.5f) return FloatArray(0)
        val band = Band(line, extent, seed, lineIndex)
        val rx = min(band.height * 0.22f, (vr - vl) / 2f)
        val pts = ArrayList<Float>((edgeSamples + capSamples) * 4 + 8)
        // Top edge, left to right.
        val x0 = vl + rx
        val x1 = vr - rx
        for (k in 0..edgeSamples) {
            val x = x0 + (x1 - x0) * k / edgeSamples
            pts += x; pts += band.edgeY(x, 0f)
        }
        // Right cap, top to bottom.
        for (k in 1 until capSamples) {
            val t = k.toFloat() / capSamples
            val theta = -PI / 2 + PI * t
            val rough = 1f + 0.16f * band.noise(k * 0.9f + 3.1f, 11)
            pts += x1 + rx * cos(theta).toFloat() * rough
            pts += lerp(band.edgeY(x1, 0f), band.edgeY(x1, 1f), (sin(theta).toFloat() + 1f) / 2f)
        }
        // Bottom edge, right to left.
        for (k in 0..edgeSamples) {
            val x = x1 - (x1 - x0) * k / edgeSamples
            pts += x; pts += band.edgeY(x, 1f)
        }
        // Left cap, bottom to top.
        for (k in 1 until capSamples) {
            val t = k.toFloat() / capSamples
            val theta = PI / 2 + PI * t
            val rough = 1f + 0.16f * band.noise(k * 0.9f + 7.3f, 13)
            pts += x0 + rx * cos(theta).toFloat() * rough
            pts += lerp(band.edgeY(x0, 1f), band.edgeY(x0, 0f), (1f - sin(theta).toFloat()) / 2f)
        }
        return pts.toFloatArray()
    }

    /**
     * The y of the band at [x], at [fraction] of the way from its top edge (0) to its bottom edge
     * (1). The renderer draws its ink streaks along these lines.
     */
    fun edgeY(line: MarkLine, x: Float, fraction: Float, extent: Float, seed: Int, lineIndex: Int): Float =
        Band(line, extent, seed, lineIndex).edgeY(x, fraction)

    private class Band(line: MarkLine, extent: Float, seed: Int, lineIndex: Int) {
        val height: Float = line.height * extent.coerceIn(0.05f, 2f)
        private val centre = (line.top + line.bottom) / 2f
        private val left = line.left
        private val width = line.width.coerceAtLeast(1f)
        private val key = seed * 7919 + lineIndex * 104729
        // Total rise over the line: a hand that drifts by up to 6% of the band height.
        private val tilt = height * 0.06f * (unit(hash(key, 1)) * 2f - 1f)
        private val wavelength = height * 1.7f

        fun edgeY(x: Float, fraction: Float): Float {
            val drift = tilt * ((x - left) / width - 0.5f)
            val top = centre - height / 2f + height * 0.045f * noise(x / wavelength, 2)
            val bottom = centre + height / 2f + height * 0.045f * noise(x / wavelength + 17.3f, 3)
            return lerp(top, bottom, fraction) + drift
        }

        /** Smooth value noise in -1..1 along [t], one lattice point per unit. */
        fun noise(t: Float, channel: Int): Float {
            val i = floor(t).toInt()
            val f = t - i
            val a = unit(hash(key + channel * 31, i)) * 2f - 1f
            val b = unit(hash(key + channel * 31, i + 1)) * 2f - 1f
            val s = (1f - cos(f * PI).toFloat()) / 2f
            return lerp(a, b, s)
        }
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun hash(a: Int, b: Int): Int {
        var x = a * 0x27d4eb2d xor (b * 0x165667b1)
        x = (x xor (x ushr 15)) * 0x2c1b3c6d
        x = (x xor (x ushr 12)) * 0x297a2d39
        return x xor (x ushr 15)
    }

    private fun unit(h: Int): Float = (h ushr 8) / 16_777_216f
}
