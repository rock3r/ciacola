package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.isUnspecified
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.core.fonts.FontAxes
import java.text.Bidi
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import org.jetbrains.skia.Canvas as SkiaCanvas
import org.jetbrains.skia.Font as SkiaFont
import org.jetbrains.skia.FontSlant
import org.jetbrains.skia.Point
import org.jetbrains.skia.TextBlob
import org.jetbrains.skia.Typeface as SkiaTypeface
import org.jetbrains.skia.shaper.ShapingOptions

/**
 * Draws a resting paragraph whose variable font axes are part way through a whole-run
 * interpolation (a `change` build or a Magic Move) from typeface clones in [AxisVariationCache].
 *
 * Laying the paragraph out at every interpolated step would derive a Compose font family per step,
 * and Compose keeps the native typeface of each one for the rest of the session. Instead the
 * paragraph is laid out once without the interpolated axes (the anchor layout, shared by every
 * frame), and each frame re-shapes its lines with a clone at the exact interpolated coordinates.
 * Line breaks, line tops and baselines come from the anchor; widths, alignment offsets and glyph
 * positions come from the clone, so the frame matches the layout Compose would build at those
 * axes.
 *
 * The anchor is checked first: its lines must be hard lines only (no soft wraps), and re-shaping
 * them with the anchor's own face must reproduce Compose's line widths, line offsets and paragraph
 * width. A paragraph that fails the check, or whose axes would change its vertical metrics or make
 * a line wrap, returns `null` and the caller lays out the live paragraph instead.
 */
internal object AxisFlightText {
    /** Turns the clone path off, so tests can render the live-layout path for comparison. */
    @Volatile
    var enabled: Boolean = true

    private val clones = AtomicLong()
    private val fallbacks = AtomicLong()

    /** Rest frames (measure and draw passes) prepared from clones since the last reset, for tests. */
    val cloneFrames: Long
        get() = clones.get()

    /** Rest frames that fell back to a live layout since the last reset, for tests. */
    val fallbackFrames: Long
        get() = fallbacks.get()

    internal fun countFrame(drawnFromClones: Boolean) {
        (if (drawnFromClones) clones else fallbacks).incrementAndGet()
    }

    fun resetCountersForTests() {
        clones.set(0)
        fallbacks.set(0)
    }

    /** Allowed difference, in pixels, between Compose's anchor metrics and the re-shaped ones. */
    internal const val TOLERANCE_PX: Float = 0.05f
}

/**
 * The italic slant and bold stroke that the paragraph fakes when its face lacks the requested style.
 * The rules match the paragraph's own: a slant when italic is asked of an upright face, and a bold
 * stroke when the weight is at least 600 and at least 200 above the face's weight.
 */
internal class SyntheticStyle private constructor(private val skewX: Float, private val embolden: Boolean) {
    fun applyTo(font: SkiaFont) {
        font.skewX = skewX
        font.isEmboldened = embolden
    }

    companion object {
        private const val ITALIC_SKEW_X = -0.25f
        private const val BOLD_MIN_WEIGHT = 600
        private const val BOLD_MIN_WEIGHT_GAP = 200

        fun of(face: SkiaTypeface, weight: FontWeight, style: FontStyle): SyntheticStyle {
            val faceStyle = face.fontStyle
            val italic = style == FontStyle.Italic && faceStyle.slant != FontSlant.ITALIC
            val bold = weight.weight >= BOLD_MIN_WEIGHT && weight.weight - faceStyle.weight.value >= BOLD_MIN_WEIGHT_GAP
            return SyntheticStyle(if (italic) ITALIC_SKEW_X else 0f, bold)
        }
    }
}

/** One frame of an axis-interpolating paragraph: its measured [size] and its glyphs. */
internal class AxisFlightFrame(
    val size: IntSize,
    private val rest: SkiaTypeface,
    private val coordinates: List<Pair<String, Float>>,
    private val sizePx: Float,
    private val raster: AxisPiecePainter.Rasterization,
    private val argb: Int,
    private val synthetic: SyntheticStyle,
    private val lines: List<Pair<ShortArray, Array<Point>>>,
) {
    fun draw(scope: DrawScope) = scope.drawIntoCanvas { draw(it.nativeCanvas) }

    fun draw(canvas: SkiaCanvas) {
        // Looked up again for every draw: the cache may have closed an evicted clone since the frame
        // was prepared, and its retirement queue keeps the one returned here alive while it draws.
        val face = AxisVariationCache.at(rest, coordinates) ?: rest
        SkiaFont(face, sizePx).use { font ->
            AxisPiecePainter.configure(font, raster)
            synthetic.applyTo(font)
            for ((glyphs, points) in lines) {
                val blob = TextBlob.makeFromPos(glyphs, points, font) ?: continue
                PieceGlyphRuns.drawBlob(canvas, blob, argb, stroke = null)
                blob.close()
            }
        }
    }
}

/**
 * Per-node state for [AxisFlightText]: the checked plan of the current anchor layout and the frame
 * for the last coordinates. Plans and frames hold glyph ids and positions, never a clone, so a
 * retained frame cannot draw with a typeface the cache has closed.
 */
internal class AxisFlightPainter {
    private var anchor: TextLayoutResult? = null
    private var plan: Plan? = null
    private var lastAxes: Map<String, Double>? = null
    private var lastFrame: AxisFlightFrame? = null

    /** The frame for [layout] at [axes], or `null` when the live paragraph must be laid out instead. */
    fun frame(layout: TextLayoutResult, axes: Map<String, Double>, fontResolver: DeckFontResolver?): AxisFlightFrame? {
        if (anchor !== layout) {
            anchor = layout
            plan = Plan.of(layout, fontResolver)
            lastAxes = null
            lastFrame = null
        }
        val p = plan ?: return null
        if (lastAxes == axes) return lastFrame
        lastAxes = axes
        lastFrame = p.frameAt(axes)
        return lastFrame
    }

    private class Line(val text: String, val top: Float, val paintedBaseline: Float)

    private class Plan(
        private val layout: TextLayoutResult,
        private val rest: SkiaTypeface,
        private val lines: List<Line>,
        private val sizePx: Float,
        private val letterSpacingPx: Float,
        private val options: ShapingOptions,
        private val raster: AxisPiecePainter.Rasterization,
        private val argb: Int,
        private val synthetic: SyntheticStyle,
        private val align: Align,
    ) {
        private val minWidth = layout.layoutInput.constraints.minWidth
        private val maxWidth = layout.layoutInput.constraints.maxWidth
        private val fixedWidth = minWidth == maxWidth
        private val restMetrics = metricsOf(rest)

        /** Paragraph width Compose's text measurer gives lines as wide as [widestLine]. */
        fun paragraphWidth(widestLine: Float): Int =
            if (fixedWidth) maxWidth else ceil(widestLine).toInt().coerceIn(minWidth, maxWidth)

        fun lineLeft(paragraphWidth: Int, lineWidth: Float): Float = when (align) {
            Align.Left -> 0f
            Align.Center -> (paragraphWidth - lineWidth) / 2f
            Align.Right -> paragraphWidth - lineWidth
        }

        fun shape(face: SkiaTypeface): List<ShapedGlyphLine> = SkiaFont(face, sizePx).use { font ->
            AxisPiecePainter.configure(font, raster)
            synthetic.applyTo(font)
            lines.map { SingleFaceShaper.shape(it.text, font, options) }
        }

        fun lineWidth(shaped: ShapedGlyphLine): Float = shaped.width + shaped.glyphs.size * letterSpacingPx

        /** True when re-shaping the anchor with its own face reproduces Compose's layout of it. */
        fun matchesAnchor(): Boolean {
            val shaped = shape(rest)
            val widths = shaped.map(::lineWidth)
            val width = paragraphWidth(widths.maxOrNull() ?: 0f)
            if (width != layout.size.width) return false
            return lines.indices.all { i ->
                val left = layout.getLineLeft(i)
                val composeWidth = layout.getLineRight(i) - left
                abs(composeWidth - widths[i]) <= AxisFlightText.TOLERANCE_PX &&
                    abs(left - lineLeft(width, widths[i])) <= AxisFlightText.TOLERANCE_PX
            }
        }

        fun frameAt(axes: Map<String, Double>): AxisFlightFrame? {
            val coordinates = coordinatesFor(axes) ?: return null
            val face = AxisVariationCache.at(rest, coordinates) ?: return null
            // Line tops and baselines come from the anchor, so the axes must not move them.
            if (!metricsOf(face).contentEquals(restMetrics)) return null
            val shaped = shape(face)
            val widths = shaped.map(::lineWidth)
            val widest = widths.maxOrNull() ?: 0f
            // A line wider than the paragraph would wrap at these axes: only a live layout has that.
            if (widest > maxWidth - (if (fixedWidth) AxisFlightText.TOLERANCE_PX else 0f)) return null
            val width = paragraphWidth(widest)
            val placed = lines.indices.mapNotNull { i ->
                val line = shaped[i]
                if (line.glyphs.isEmpty()) return@mapNotNull null
                val x0 = lineLeft(width, widths[i])
                val baseline = lines[i].paintedBaseline
                val points = Array(line.glyphs.size) { gi ->
                    Point(x0 + line.positions[gi * 2] + gi * letterSpacingPx, baseline + line.positions[gi * 2 + 1])
                }
                line.glyphs to points
            }
            val size = layout.layoutInput.constraints.let { c ->
                IntSize(width.coerceIn(c.minWidth, c.maxWidth), layout.size.height)
            }
            return AxisFlightFrame(size, rest, coordinates, sizePx, raster, argb, synthetic, placed)
        }

        /** Every `fvar` axis of the face, at [axes] where set (clamped) and at its resting value otherwise. */
        private fun coordinatesFor(axes: Map<String, Double>): List<Pair<String, Float>>? {
            val fvar = rest.variationAxes ?: return null
            if (fvar.isEmpty()) return null
            val current = rest.variations?.associate { it.tag to it.value }.orEmpty()
            var applies = false
            val out = ArrayList<Pair<String, Float>>(fvar.size)
            for (axis in fvar) {
                val requested = axes[axis.tag]?.takeIf { it.isFinite() && FontAxes.isValidTag(axis.tag) }
                val value = if (requested == null) {
                    current[axis.tag] ?: axis.defaultValue
                } else {
                    applies = true
                    requested.coerceIn(minOf(axis.minValue, axis.maxValue).toDouble(), maxOf(axis.minValue, axis.maxValue).toDouble()).toFloat()
                }
                out += axis.tag to value
            }
            return if (applies) out else null
        }

        private fun metricsOf(face: SkiaTypeface): FloatArray = SkiaFont(face, sizePx).use { font ->
            AxisPiecePainter.configure(font, raster)
            synthetic.applyTo(font)
            val m = font.metrics
            floatArrayOf(m.ascent, m.descent, m.leading)
        }

        companion object {
            fun of(layout: TextLayoutResult, fontResolver: DeckFontResolver?): Plan? {
                val input = layout.layoutInput
                if (input.layoutDirection != LayoutDirection.Ltr) return null
                if (input.overflow != TextOverflow.Visible || input.placeholders.isNotEmpty()) return null
                val text = input.text
                val raw = text.text
                if (raw.isEmpty() || Bidi.requiresBidi(raw.toCharArray(), 0, raw.length)) return null
                if (text.paragraphStyles.isNotEmpty()) return null
                var style: SpanStyle = input.style.toSpanStyle()
                for (span in text.spanStyles) {
                    // Mixed styling needs the paragraph's own runs: only whole-text spans merge here.
                    if (span.start > 0 || span.end < raw.length) return null
                    style = style.merge(span.item)
                }
                if (style.brush != null || style.shadow != null || style.background.isSpecified) return null
                if (style.textDecoration != null && style.textDecoration != TextDecoration.None) return null
                if (style.baselineShift != null || (style.drawStyle != null && style.drawStyle != Fill)) return null
                val paragraph = input.style.toParagraphStyle()
                if (paragraph.textIndent != null) return null
                // With a custom line height, later lines paint away from their reported baseline.
                if (paragraph.lineHeight.isSpecified && layout.lineCount > 1) return null
                val direction = paragraph.textDirection
                if (direction == TextDirection.Rtl || direction == TextDirection.ContentOrRtl) return null
                val align = when (paragraph.textAlign) {
                    TextAlign.Center -> Align.Center
                    TextAlign.Right, TextAlign.End -> Align.Right
                    else -> Align.Left
                }

                val lines = ArrayList<Line>(layout.lineCount)
                for (i in 0 until layout.lineCount) {
                    val start = layout.getLineStart(i)
                    var end = layout.getLineEnd(i)
                    // Hard lines only: a soft wrap could move at other axes.
                    if (end < raw.length && raw[end - 1] != '\n' && raw[end] != '\n') return null
                    while (end > start && (raw[end - 1] == '\n' || raw[end - 1] == '\r')) end--
                    val lineText = raw.substring(start, end)
                    // Compose's line width leaves trailing spaces out; shaping would count them.
                    if (lineText.isNotEmpty() && lineText.last().isWhitespace()) return null
                    val top = layout.getLineTop(i)
                    // SkParagraph rounds each line's baseline within the line before painting.
                    val painted = top + floor(layout.getLineBaseline(i) - top + 0.5f)
                    lines += Line(lineText, top, painted)
                }

                val weight = style.fontWeight ?: FontWeight.Normal
                val fontStyle = style.fontStyle ?: FontStyle.Normal
                val rest = SkiaTypefaceCache.resolve(
                    fontFamily = style.fontFamily,
                    weight = weight,
                    style = fontStyle,
                    fontResolver = fontResolver,
                    fontFamilyResolver = input.fontFamilyResolver,
                ) ?: return null
                if (rest.variationAxes.isNullOrEmpty()) return null
                // One face draws every glyph: a character it lacks needs the paragraph's fallback.
                if (!SingleFaceShaper.covers(rest, lines.joinToString("") { it.text })) return null

                val density = input.density
                val pxPerSp = density.density * density.fontScale
                if (style.fontSize.isUnspecified) return null
                val sizePx = style.fontSize.value * pxPerSp
                val letterSpacingPx = when {
                    style.letterSpacing.isUnspecified -> 0f
                    style.letterSpacing.type == TextUnitType.Sp -> style.letterSpacing.value * pxPerSp
                    style.letterSpacing.type == TextUnitType.Em -> style.letterSpacing.value * sizePx
                    else -> 0f
                }
                val plan = Plan(
                    layout = layout,
                    rest = rest,
                    lines = lines,
                    sizePx = sizePx,
                    letterSpacingPx = letterSpacingPx,
                    options = VectorGlyphOutlineBuilder.parseShapingOptions(style.fontFeatureSettings, isRtl = false),
                    raster = AxisPiecePainter.rasterization(input.style),
                    argb = (style.color.takeIf { it.isSpecified } ?: Color.Black).toArgb(),
                    synthetic = SyntheticStyle.of(rest, weight, fontStyle),
                    align = align,
                )
                return plan.takeIf { it.matchesAnchor() }
            }
        }
    }

    private enum class Align { Left, Center, Right }
}
