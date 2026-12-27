package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.sebastiano.ciacola.document.DigitRoll
import dev.sebastiano.ciacola.document.DigitRollPart
import dev.sebastiano.ciacola.document.MorphDigits
import dev.sebastiano.ciacola.document.RollSpan
import dev.sebastiano.ciacola.document.WheelMotion
import dev.sebastiano.ciacola.effects.v2.CurveV2
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface as SkiaSurface

/** Keeps the rolling digits of one text change. [plan] is `null` when this change cannot roll. */
internal class OdometerSlot {
    @Volatile
    var isReady: Boolean = false

    @Volatile
    var plan: OdometerPlan? = null
}

/**
 * The rolling digits for this change, or `null` when the text must change as it does without them: when
 * [digits] is not set, when motion is reduced, or when the two texts cannot roll ([OdometerPlanner]).
 */
internal fun MorphPlanV2.odometerFor(
    digits: MorphDigits?,
    schedule: PieceScheduleV2,
    moveCurve: CurveV2,
    measurer: TextMeasurer,
    density: Density,
    config: MagicTextV2Config,
): OdometerPlan? {
    if (digits != MorphDigits.Odometer || config.reducedMotion || wholeParagraphCrossFade) return null
    if (!odometer.isReady) {
        odometer.plan = OdometerPlanner.plan(
            from = fromPartition,
            to = toPartition,
            curve = moveCurve,
            totalMs = schedule.totalDurationMs.coerceAtLeast(1).toFloat(),
            measurer = measurer,
            density = density,
        )
        odometer.isReady = true
    }
    return odometer.plan
}

/**
 * The shape of a digit wheel: a cylinder that turns around a horizontal axis, seen from the front. Lengths
 * are in heights of a digit, and [turn] counts digits from the front of the wheel.
 */
internal object OdometerDrum {
    /** Ten digits go around the wheel, so there are 36 degrees between two of them. */
    private const val STEP_RADIANS = 0.62831855f

    /** From one digit to the next, along the surface of the wheel. */
    const val SPACING: Float = 1.25f
    private const val RADIUS = SPACING / STEP_RADIANS

    /** The window is clear up to here. A digit at rest ends at 0.5, so the window does not change it. */
    private const val CLEAR_TO = 0.54f

    /** The window is closed from here. The digits next to a digit at rest start after this, so they do not show. */
    const val CLOSED_FROM: Float = 0.76f
    private const val RIM_POWER = 2f

    /** How far below the front of the wheel a digit is. */
    fun offset(turn: Float): Float = RADIUS * sin(STEP_RADIANS * turn)

    /** How tall a digit looks, because it leans away. */
    fun scale(turn: Float): Float = cos(STEP_RADIANS * turn).coerceAtLeast(0f)

    /** How visible the wheel is at [y] from its middle: it gets darker to the rim, and then the window closes. */
    fun windowAlpha(y: Float): Float {
        val at = abs(y)
        if (at <= CLEAR_TO) return 1f
        if (at >= CLOSED_FROM) return 0f
        val t = (CLOSED_FROM - at) / (CLOSED_FROM - CLEAR_TO)
        val feather = t * t * (3f - 2f * t)
        return feather * min(1f, (facing(at) / facing(CLEAR_TO)).pow(RIM_POWER))
    }

    private fun facing(y: Float): Float = sqrt(1f - (y / RADIUS) * (y / RADIUS))
}

/** The digits 0 to 9 in one style, each measured on its own, and the window of a wheel with these digits. */
internal class OdometerDigits(
    val layouts: List<TextLayoutResult>,
    val advances: FloatArray,
    /** The height of the tallest digit, in pixels. */
    val height: Float,
    /** The middle of the digits, from the baseline down. */
    val middle: Float,
) {
    /** The width of a wheel while it turns: all digits fit, so the text next to it does not shake. */
    val wheelWidth: Float = advances.max()
    val reach: Float = height * OdometerDrum.CLOSED_FROM
    val window: Brush = Brush.verticalGradient(
        colorStops = Array(WINDOW_STOPS) { i ->
            val at = i / (WINDOW_STOPS - 1f)
            at to Color.Black.copy(alpha = OdometerDrum.windowAlpha((at * 2f - 1f) * OdometerDrum.CLOSED_FROM))
        },
        startY = -reach,
        endY = reach,
    )

    private companion object {
        const val WINDOW_STOPS = 41
    }
}

/** One piece of a line, in reading order: still text, a mark that fades, or a digit wheel. */
internal class OdometerItem(
    /** The whole text, where only this piece has ink. `null` for a wheel and for spaces. */
    val layout: TextLayoutResult?,
    /** Where the piece starts in [layout], and the baseline of its line there. */
    val layoutX: Float,
    val layoutBaseline: Float,
    val mark: DigitRollPart.Mark?,
    val motion: WheelMotion?,
    val digits: OdometerDigits?,
    /** The space the item takes at each end, or [Float.NaN] when that end does not have it. */
    val fromAdvance: Float,
    val toAdvance: Float,
    /** Moves a digit from the middle of its space to where the text at rest has it. */
    val fromShift: Float,
    val toShift: Float,
)

internal class OdometerLine(
    val items: List<OdometerItem>,
    /** The part of the line's width that is left of its fixed point: 0 at the start, 0.5 in the middle, 1 at the end. */
    val align: Float,
    val fromAnchor: Float,
    val toAnchor: Float,
    val fromBaseline: Float,
    val toBaseline: Float,
) {
    /** Each kind of digits has its own window. */
    val windows: List<OdometerDigits> = items.mapNotNull { item -> item.digits.takeIf { item.motion?.moves == true } }.distinct()
}

internal class OdometerPlan(
    val fromLayout: TextLayoutResult,
    val toLayout: TextLayoutResult,
    val lines: List<OdometerLine>,
    val curve: CurveV2,
    val totalMs: Float,
) {
    /** Wide enough for every line. The width stays the same, so the window's shader is made only once. */
    val windowWidth: Float = 4f * max(fromLayout.size.width, toLayout.size.width) +
        8f * lines.maxOf { line -> line.items.maxOf { it.digits?.height ?: 0f } }
    val mostItems: Int = lines.maxOf { it.items.size }
}

/**
 * Prepares a text change whose digits roll.
 *
 * Both ends must have the same style and the same line breaks. The planner draws the first and the last
 * moment of the roll once and compares them with the text at rest. When they differ, for example because
 * a sign has another glyph at each end, there is no roll, because the text would jump.
 */
internal object OdometerPlanner {
    private const val SLOPE_SAMPLES = 512
    private const val COMPARE_PADDING = 8
    private const val MAX_COMPARE_PIXELS = 16_000_000L

    /** The part of the text's own opacity that a pixel can differ by. Another glyph differs by far more. */
    private const val MAX_DIFFERENCE = 0.38f

    fun plan(
        from: AdmittedPartition,
        to: AdmittedPartition,
        curve: CurveV2,
        totalMs: Float,
        measurer: TextMeasurer,
        density: Density,
    ): OdometerPlan? {
        val style = from.effectiveStyle
        if (style != to.effectiveStyle || from.wholeLayout.lineCount != to.wholeLayout.lineCount) return null
        val align = when (style.textAlign) {
            TextAlign.Center -> 0.5f
            TextAlign.Right, TextAlign.End -> 1f
            TextAlign.Justify -> return null
            else -> 0f
        }
        val roll = DigitRoll.plan(
            from = from.wholeText.text,
            to = to.wholeText.text,
            maxSteps = DigitRoll.maxSteps(totalMs, peakSlope(curve, totalMs)),
        ) ?: return null
        if (!canSplit(from) || !canSplit(to)) return null

        val pieces = ArrayList<Piece>()
        for (part in roll.parts) {
            if (part is DigitRollPart.Still) {
                if (!addStill(part, from, to, pieces)) return null
            } else {
                pieces += Piece(part, part.from, part.to, lineOf(part, from.wholeLayout, to.wholeLayout) ?: return null)
            }
        }
        if (pieces.isEmpty() || pieces.zipWithNext().any { (a, b) -> b.line < a.line }) return null
        for (piece in pieces) {
            val spanA = piece.from ?: continue
            val spanB = piece.to ?: continue
            if (from.wholeText.stylesIn(spanA) != to.wholeText.stylesIn(spanB)) return null
        }

        val placedFrom = place(pieces.mapNotNull { piece -> piece.from?.let { Pair(it, piece.line) } }, from, measurer, density)
        val placedTo = place(pieces.mapNotNull { piece -> piece.to?.let { Pair(it, piece.line) } }, to, measurer, density)
        val digitSets = HashMap<List<SpanStyle>, OdometerDigits>()
        val lines = pieces.groupBy { it.line }.toSortedMap().map { (line, onLine) ->
            val items = onLine.map { piece ->
                val a = piece.from?.let { placedFrom.getValue(it.start) }
                val b = piece.to?.let { placedTo.getValue(it.start) }
                val wheel = piece.part as? DigitRollPart.Wheel
                val digits = if (wheel == null) {
                    null
                } else {
                    val end = if (piece.from != null) from else to
                    val spans = end.wholeText.stylesIn(piece.from ?: piece.to ?: return null).map { it.item }
                    digitSets[spans] ?: measureDigits(spans, end, line, measurer)?.also { digitSets[spans] = it } ?: return null
                }
                val layout = when {
                    wheel != null -> null
                    piece.from != null -> layoutInContext(from, piece.from, measurer)
                    piece.to != null -> layoutInContext(to, piece.to, measurer)
                    else -> null
                }
                OdometerItem(
                    layout = layout,
                    layoutX = (a ?: b)?.originX ?: 0f,
                    layoutBaseline = layout?.getLineBaseline(line) ?: 0f,
                    mark = piece.part as? DigitRollPart.Mark,
                    motion = wheel?.motion,
                    digits = digits,
                    fromAdvance = a?.advance ?: Float.NaN,
                    toAdvance = b?.advance ?: Float.NaN,
                    fromShift = shift(digits, a, from.wholeText, piece.from),
                    toShift = shift(digits, b, to.wholeText, piece.to),
                )
            }
            OdometerLine(
                items = items,
                align = align,
                fromAnchor = anchor(onLine.mapNotNull { piece -> piece.from?.let { placedFrom.getValue(it.start) } }, align) ?: return null,
                toAnchor = anchor(onLine.mapNotNull { piece -> piece.to?.let { placedTo.getValue(it.start) } }, align) ?: return null,
                fromBaseline = from.wholeLayout.getLineBaseline(line),
                toBaseline = to.wholeLayout.getLineBaseline(line),
            )
        }
        val plan = OdometerPlan(from.wholeLayout, to.wholeLayout, lines, curve, totalMs)
        return plan.takeIf { startsLike(it, 0f, it.fromLayout, density) && startsLike(it, 1f, it.toLayout, density) }
    }

    /** The steepest part of [curve], as a multiple of a linear one. */
    internal fun peakSlope(curve: CurveV2, durationMs: Float): Float {
        var previous = curve.sample(0f, durationMs).coerceIn(0f, 1f)
        var peak = 0f
        for (i in 1..SLOPE_SAMPLES) {
            val next = curve.sample(i / SLOPE_SAMPLES.toFloat(), durationMs).coerceIn(0f, 1f)
            peak = max(peak, abs(next - previous) * SLOPE_SAMPLES)
            previous = next
        }
        return peak
    }

    private class Piece(val part: DigitRollPart, val from: RollSpan?, val to: RollSpan?, val line: Int)

    private class Placed(val originX: Float, val advance: Float)

    /** Left-to-right text without lines, backgrounds or gradients: those do not split into turning digits. */
    private fun canSplit(end: AdmittedPartition): Boolean {
        val text = end.wholeText
        val isCut = end.wholeLayout.hasVisualOverflow && end.wholeLayout.layoutInput.overflow != TextOverflow.Visible
        if (text.isEmpty() || isCut) return false
        if (!canSplit(end.effectiveStyle.toSpanStyle()) || text.spanStyles.any { !canSplit(it.item) }) return false
        return text.indices.all { end.wholeLayout.getBidiRunDirection(it) == ResolvedTextDirection.Ltr }
    }

    private fun canSplit(style: SpanStyle): Boolean {
        val background = style.background
        return style.brush == null &&
            (style.textDecoration == null || style.textDecoration == TextDecoration.None) &&
            (background == Color.Unspecified || background.alpha == 0f)
    }

    /** Splits still text at the line breaks. False when the two ends break it in different places. */
    private fun addStill(part: DigitRollPart.Still, from: AdmittedPartition, to: AdmittedPartition, pieces: MutableList<Piece>): Boolean {
        val length = part.from.end - part.from.start
        var at = 0
        while (at < length) {
            val line = from.wholeLayout.getLineForOffset(part.from.start + at)
            if (to.wholeLayout.getLineForOffset(part.to.start + at) != line) return false
            val end = min(from.wholeLayout.getLineEnd(line) - part.from.start, length)
            val endInTo = min(to.wholeLayout.getLineEnd(line) - part.to.start, length)
            if (end != endInTo || end <= at) return false
            var visibleEnd = end
            // Spaces at the end of a line take no room.
            if (part.from.start + end == from.wholeLayout.getLineEnd(line)) {
                while (visibleEnd > at && from.wholeText.text[part.from.start + visibleEnd - 1].isWhitespace()) visibleEnd--
            }
            if (visibleEnd > at) {
                pieces += Piece(
                    part = part,
                    from = RollSpan(part.from.start + at, part.from.start + visibleEnd),
                    to = RollSpan(part.to.start + at, part.to.start + visibleEnd),
                    line = line,
                )
            }
            at = end
        }
        return true
    }

    private fun lineOf(part: DigitRollPart, from: TextLayoutResult, to: TextLayoutResult): Int? {
        val a = part.from?.let { from.getLineForOffset(it.start) }
        val b = part.to?.let { to.getLineForOffset(it.start) }
        return if (a != null && b != null && a != b) null else a ?: b
    }

    /** Finds the place and the width of each span in the whole text. */
    private fun place(
        spans: List<Pair<RollSpan, Int>>,
        end: AdmittedPartition,
        measurer: TextMeasurer,
        density: Density,
    ): Map<Int, Placed> {
        val pieces = TwoConditionPartitioner.buildPieces(
            candidates = spans.mapIndexed { index, (span, line) ->
                CandidateSpan(
                    start = span.start,
                    end = span.end,
                    line = line,
                    level = PartitionGranularity.Character,
                    wordGroupId = index,
                    isFullLine = false,
                )
            },
            text = end.wholeText,
            style = end.effectiveStyle,
            wholeLayout = end.wholeLayout,
            measurer = measurer,
            density = density,
        )
        val placed = HashMap<Int, Placed>()
        for (i in pieces.indices) {
            val piece = pieces[i]
            val next = pieces.getOrNull(i + 1)?.takeIf { it.line == piece.line }
            val right = next?.originX ?: end.wholeLayout.getLineRight(piece.line)
            placed[piece.start] = Placed(piece.originX, right - piece.originX)
        }
        return placed
    }

    /**
     * The whole text of [end] with ink only in [span], or `null` when the span has only spaces.
     *
     * A font can pick another glyph next to a digit: Inter raises the `-` of "-3" and the `:` of "1:30". A
     * piece that is laid out alone would lose that glyph. Skia shapes neighbours together when their styles
     * differ only in colour and shadow, so this layout has the glyphs and the places of the text at rest.
     */
    private fun layoutInContext(end: AdmittedPartition, span: RollSpan, measurer: TextMeasurer): TextLayoutResult? {
        val whole = end.wholeText
        if (whole.text.substring(span.start, span.end).isBlank()) return null
        val hidden = SpanStyle(color = Color.Transparent, shadow = Shadow.None)
        val text = buildAnnotatedString {
            append(whole.text)
            // Of two styles, the one that starts later wins. So the colours come off first, or a coloured
            // run that starts outside the piece would show.
            for (style in whole.spanStyles) {
                addStyle(style.item.copy(color = Color.Unspecified, shadow = null), style.start, style.end)
            }
            if (span.start > 0) addStyle(hidden, 0, span.start)
            for (style in whole.spanStyles.sortedBy { it.start }) {
                val start = max(style.start, span.start)
                val stop = min(style.end, span.end)
                if (start < stop) addStyle(SpanStyle(color = style.item.color, shadow = style.item.shadow), start, stop)
            }
            if (span.end < whole.length) addStyle(hidden, span.end, whole.length)
            for (paragraph in whole.paragraphStyles) addStyle(paragraph.item, paragraph.start, paragraph.end)
        }
        val input = end.wholeLayout.layoutInput
        return measurer.measure(
            text = text,
            style = input.style,
            overflow = input.overflow,
            softWrap = input.softWrap,
            maxLines = input.maxLines,
            constraints = input.constraints,
            layoutDirection = input.layoutDirection,
            density = input.density,
            fontFamilyResolver = input.fontFamilyResolver,
        )
    }

    private fun anchor(placed: List<Placed>, align: Float): Float? {
        val first = placed.firstOrNull() ?: return null
        var width = 0f
        for (piece in placed) width += piece.advance
        return first.originX + align * width
    }

    private fun shift(digits: OdometerDigits?, placed: Placed?, text: AnnotatedString, span: RollSpan?): Float {
        if (digits == null || placed == null || span == null) return Float.NaN
        return (digits.advances[text.text[span.start].digitToInt()] - placed.advance) / 2f
    }

    /** The styles inside [span], with their places counted from its start. */
    private fun AnnotatedString.stylesIn(span: RollSpan): List<AnnotatedString.Range<SpanStyle>> =
        subSequence(span.start, span.end).spanStyles

    private fun measureDigits(spans: List<SpanStyle>, end: AdmittedPartition, line: Int, measurer: TextMeasurer): OdometerDigits? {
        val style: TextStyle = end.effectiveStyle.copy(
            textAlign = TextAlign.Start,
            textDirection = TextDirection.Ltr,
            lineHeightStyle = lineMatchedLineHeightStyle(end.effectiveStyle.lineHeightStyle, line, end.wholeLayout.lineCount),
        )
        fun measure(text: AnnotatedString, minWidth: Int): TextLayoutResult = measurer.measure(
            text = text,
            style = style,
            overflow = TextOverflow.Visible,
            softWrap = false,
            maxLines = 1,
            constraints = Constraints(minWidth = minWidth),
        )
        val layouts = List(10) { digit ->
            val text = buildAnnotatedString {
                append(digit.toString())
                for (span in spans) addStyle(span, 0, 1)
            }
            // As in TwoConditionPartitioner.buildPieces: a text that fills its layout is moved by half its letter spacing.
            val tight = measure(text, minWidth = 0)
            if (tight.getLineLeft(0) > 0f) measure(text, minWidth = tight.size.width + 1) else tight
        }
        var top = Float.POSITIVE_INFINITY
        var bottom = Float.NEGATIVE_INFINITY
        for (layout in layouts) {
            val ink = PieceInkBounds.measureSingleLayoutInkBounds(layout) ?: return null
            if (ink.width <= 0f || ink.height <= 0f) return null
            top = min(top, ink.top + PieceInkBounds.SAFETY_HALO_PX - layout.firstBaseline)
            bottom = max(bottom, ink.bottom - PieceInkBounds.SAFETY_HALO_PX - layout.firstBaseline)
        }
        if (bottom - top < 1f) return null
        return OdometerDigits(
            layouts = layouts,
            advances = FloatArray(10) { layouts[it].getLineRight(0) - layouts[it].getLineLeft(0) },
            height = bottom - top,
            middle = (top + bottom) / 2f,
        )
    }

    /** Whether the roll at eased progress [e] (0 or 1) looks like [rest]. */
    private fun startsLike(plan: OdometerPlan, e: Float, rest: TextLayoutResult, density: Density): Boolean {
        val width = rest.size.width + COMPARE_PADDING * 2
        val height = rest.size.height + COMPARE_PADDING * 2
        if (width.toLong() * height.toLong() > MAX_COMPARE_PIXELS) return false
        val expected = render(width, height, density) { MagicTextV2Drawing.run { drawRestParagraph(rest) } } ?: return false
        val actual = render(width, height, density) { OdometerDrawing.run { drawRoll(plan, e, anchorProgress = e, shutter = 0f) } } ?: return false
        var strongest = 0
        for (i in 3 until expected.size step 4) strongest = max(strongest, expected[i].toInt() and 0xFF)
        val limit = max(2, (strongest * MAX_DIFFERENCE).toInt())
        return expected.indices.all { abs((expected[it].toInt() and 0xFF) - (actual[it].toInt() and 0xFF)) <= limit }
    }

    private fun render(width: Int, height: Int, density: Density, draw: DrawScope.() -> Unit): ByteArray? {
        val surface = SkiaSurface.makeRasterN32Premul(width, height)
        val bitmap = Bitmap()
        try {
            surface.canvas.clear(0)
            surface.canvas.translate(COMPARE_PADDING.toFloat(), COMPARE_PADDING.toFloat())
            CanvasDrawScope().draw(
                density = density,
                layoutDirection = LayoutDirection.Ltr,
                canvas = surface.canvas.asComposeCanvas(),
                size = Size(width.toFloat(), height.toFloat()),
                block = draw,
            )
            val info = ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.PREMUL)
            if (!bitmap.allocPixels(info) || !surface.readPixels(bitmap, 0, 0)) return null
            return bitmap.readPixels(info, width * 4, 0, 0)
        } finally {
            bitmap.close()
            surface.close()
        }
    }
}
