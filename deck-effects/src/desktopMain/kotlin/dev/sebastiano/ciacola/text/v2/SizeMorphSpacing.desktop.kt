package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isUnspecified
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import kotlin.math.abs
import org.jetbrains.skia.Canvas as SkiaCanvas
import org.jetbrains.skia.Paint as SkiaPaint

/**
 * Letter spacing of one text range at the start and at the end of a size-change move, in sp at the
 * large layout size.
 */
internal class SpacingSlice(val start: Int, val end: Int, val startSp: Float, val endSp: Float)

/**
 * One endpoint's text and style, already set at [largeSp]. The font sizes are scaled to the large
 * size, but letter spacing in sp still has its resting value: [ratio] scales it.
 */
internal class SpacingEndpoint(
    private val text: AnnotatedString,
    private val style: TextStyle,
    private val largeSp: Float,
    private val ratio: Float,
) {
    val isTracked: Boolean
        get() = hasSpacing(style.letterSpacing) || text.spanStyles.any { hasSpacing(it.item.letterSpacing) }

    val cuts: List<Int>
        get() = text.spanStyles.flatMap { listOf(it.start, it.end) }

    /**
     * The spacing that, drawn at the endpoint's scale, looks like the text at rest at [index].
     *
     * As in Compose, each style adds to the ones before it: a font size in em is relative to the size
     * so far, and spacing in em uses the size at the style that sets it.
     */
    fun spacingSpAt(index: Int): Float {
        var fontSp = largeSp
        var spacingSp = resolve(style.letterSpacing, fontSp) ?: 0f
        for (span in text.spanStyles) {
            if (index < span.start || index >= span.end) continue
            val size = span.item.fontSize
            if (size.isSp) fontSp = size.value else if (size.isEm) fontSp *= size.value
            spacingSp = resolve(span.item.letterSpacing, fontSp) ?: spacingSp
        }
        return spacingSp
    }

    /** The font size at [index] in sp, with sizes in em resolved as in [spacingSpAt]. */
    fun fontSpAt(index: Int): Float = text.spanStyles.fold(largeSp) { fontSp, span ->
        val size = span.item.fontSize
        when {
            index < span.start || index >= span.end -> fontSp
            size.isSp -> size.value
            size.isEm -> fontSp * size.value
            else -> fontSp
        }
    }

    /** Whether a part of the text is larger or smaller than [largeSp]. */
    val hasMixedSizes: Boolean by lazy(LazyThreadSafetyMode.NONE) {
        rangeStarts(cuts).any { abs(fontSpAt(it) - largeSp) > SAME_SIZE_SP }
    }

    /**
     * Whether each letter has the same size here as in [other], which has the same characters. Both are
     * at the large size, so this compares each letter with the main size of its own end.
     */
    fun hasSameSizesAs(other: SpacingEndpoint): Boolean =
        rangeStarts(cuts + other.cuts).all { abs(fontSpAt(it) - other.fontSpAt(it)) <= SAME_SIZE_SP }

    private fun rangeStarts(cuts: List<Int>): List<Int> = (cuts + 0).distinct().filter { it in text.indices }

    private fun resolve(spacing: TextUnit, fontSp: Float): Float? = when {
        spacing.isSp -> spacing.value * ratio
        spacing.isEm -> spacing.value * fontSp
        else -> null
    }

    private fun hasSpacing(spacing: TextUnit): Boolean = !spacing.isUnspecified && spacing.value != 0f

    private companion object {
        /** Font sizes closer than this, in sp, are the same size. */
        const val SAME_SIZE_SP = 0.05f
    }
}

/**
 * The letter spacing of a size-change move at both ends, or null when neither end has any.
 *
 * The move draws one large layout at a changing scale, and the scale shrinks the spacing too. So
 * each end needs its own spacing in the large layout. Ranges with equal spacing are joined, so that
 * they add no style boundary that the text at rest does not have.
 */
internal fun spacingSlices(length: Int, from: SpacingEndpoint, to: SpacingEndpoint): List<SpacingSlice>? {
    val tracked = from.isTracked || to.isTracked
    if (!tracked || length <= 0) return null
    val bounds = (from.cuts + to.cuts + 0 + length).map { it.coerceIn(0, length) }.distinct().sorted()
    val out = ArrayList<SpacingSlice>(bounds.size)
    for (i in 0 until bounds.size - 1) {
        val slice = SpacingSlice(bounds[i], bounds[i + 1], from.spacingSpAt(bounds[i]), to.spacingSpAt(bounds[i]))
        val last = out.lastOrNull()
        if (last != null && last.startSp == slice.startSp && last.endSp == slice.endSp) {
            out[out.lastIndex] = SpacingSlice(last.start, slice.end, last.startSp, last.endSp)
        } else {
            out += slice
        }
    }
    return out
}

/**
 * The layouts of a tracked move whose letter spacing changes in the large layout. [startLayout] has
 * the spacing of the first frame and [endLayout] the spacing of the last one.
 */
class SizeMorphSpacing internal constructor(
    val startLayout: TextLayoutResult,
    val endLayout: TextLayoutResult,
    private val layoutWithSpacing: (blend: Float) -> TextLayoutResult,
) {
    private class Frame(val blend: Float, val layout: TextLayoutResult)

    @Volatile
    private var lastFrame: Frame? = null

    /** Width of the layout at [blend], for layer bounds. */
    fun widthAt(blend: Float): Float =
        startLayout.size.width + (endLayout.size.width - startLayout.size.width) * blend

    /**
     * The layout with the spacing at [blend], for text that cannot be drawn as outlines. Between the
     * two ends this lays the text out again, so only tracked raster text pays for it.
     */
    fun layoutAt(blend: Float): TextLayoutResult {
        if (startLayout === endLayout || blend == 0f) return startLayout
        if (blend == 1f) return endLayout
        lastFrame?.let { if (it.blend == blend) return it.layout }
        return layoutWithSpacing(blend).also { lastFrame = Frame(blend, it) }
    }
}

/**
 * One text laid out at the large size. When [spacing] is not null the text is tracked: [layout] has
 * the spacing of the first frame, and the outlines in [runs] know their place at both ends.
 */
internal class LargeText(
    val layout: TextLayoutResult,
    val runs: List<VectorGlyphRun>?,
    val spacing: SizeMorphSpacing?,
) {
    /** The layout with the spacing of the last frame. */
    val endLayout: TextLayoutResult get() = spacing?.endLayout ?: layout
}

internal fun layOutLargeText(
    text: AnnotatedString,
    style: TextStyle,
    isRtl: Boolean,
    slices: List<SpacingSlice>?,
    measurer: TextMeasurer,
    density: Density,
    fontResolver: DeckFontResolver?,
): LargeText {
    fun measure(line: AnnotatedString, skipCache: Boolean = false): TextLayoutResult = measurer.measure(
        text = line,
        style = style,
        overflow = TextOverflow.Visible,
        softWrap = false,
        maxLines = 1,
        constraints = Constraints(maxWidth = Int.MAX_VALUE),
        skipCache = skipCache,
    )
    fun outlines(line: AnnotatedString, layout: TextLayoutResult): List<VectorGlyphRun>? =
        VectorGlyphOutlineBuilder.buildRuns(
            text = line,
            baseStyle = style,
            largeLayout = layout,
            isRtl = isRtl,
            density = density,
            fontResolver = fontResolver,
        )

    if (slices == null) {
        val layout = measure(text)
        return LargeText(layout, outlines(text, layout), spacing = null)
    }

    // Both ends need the same runs, so each one is also cut where only the other end changes its
    // spacing. Such a cut must not break a ligature that this end has at rest.
    fun outlinesAt(blend: Float, layout: TextLayoutResult): List<VectorGlyphRun>? {
        val runs = outlines(withSpacing(text, slices, blend), layout) ?: return null
        val joined = joinEqualSpacing(slices, blend)
        if (joined.size == slices.size) return runs
        val atRest = outlines(withSpacing(text, joined, blend), layout)
        val same = atRest != null && sameGlyphs(runs, atRest)
        atRest?.forEach { it.close() }
        if (!same) runs.forEach { it.close() }
        return runs.takeIf { same }
    }
    fun layoutAt(blend: Float, skipCache: Boolean = false): TextLayoutResult =
        measure(withSpacing(text, joinEqualSpacing(slices, blend), blend), skipCache)

    val startLayout = layoutAt(0f)
    val startRuns = outlinesAt(0f, startLayout)
    val changes = slices.any { abs(it.startSp - it.endSp) > 1e-3f }
    val endLayout = if (changes) layoutAt(1f) else startLayout
    val endRuns = if (changes && startRuns != null) outlinesAt(1f, endLayout) else startRuns
    val runs = if (startRuns != null && endRuns != null) {
        blendRuns(startRuns, endRuns, runSlices(withSpacing(text, slices, 0f), slices), density.density * density.fontScale)
    } else {
        null
    }
    // A drawing thread may ask for these layouts, so they stay out of the measurer's cache.
    val spacing = SizeMorphSpacing(startLayout, endLayout) { blend -> layoutAt(blend, skipCache = true) }
    return LargeText(startLayout, runs, spacing)
}

/** [slices] without the borders between two slices that have the same spacing at [blend]. */
private fun joinEqualSpacing(slices: List<SpacingSlice>, blend: Float): List<SpacingSlice> {
    val out = ArrayList<SpacingSlice>(slices.size)
    for (slice in slices) {
        val last = out.lastOrNull()
        if (last != null && last.spacingSpAt(blend) == slice.spacingSpAt(blend)) {
            out[out.lastIndex] = SpacingSlice(last.start, slice.end, last.startSp, last.endSp)
        } else {
            out += slice
        }
    }
    return out
}

private fun SpacingSlice.spacingSpAt(blend: Float): Float = startSp + (endSp - startSp) * blend

/** Whether both lists draw the same shapes in the same order. Only the borders of the runs may differ. */
private fun sameGlyphs(a: List<VectorGlyphRun>, b: List<VectorGlyphRun>): Boolean {
    val first = a.flatMap { it.glyphs }
    val second = b.flatMap { it.glyphs }
    return first.size == second.size && first.indices.all { first[it].path.bounds == second[it].path.bounds }
}

private fun VectorGlyphRun.close() {
    for (glyph in glyphs) glyph.path.close()
    decorationPath?.close()
}

/**
 * [text] with the letter spacing of [slices] at [blend]. The slices cover the whole text and replace
 * its own letter spacing. A span that only set letter spacing goes away, because its border would
 * still cut a ligature at the end where the spacing on both sides is equal.
 */
private fun withSpacing(text: AnnotatedString, slices: List<SpacingSlice>, blend: Float): AnnotatedString =
    buildAnnotatedString {
        append(text.withoutLetterSpacing())
        for (slice in slices) {
            addStyle(SpanStyle(letterSpacing = slice.spacingSpAt(blend).sp), slice.start, slice.end)
        }
    }

private fun AnnotatedString.withoutLetterSpacing(): AnnotatedString = flatMapAnnotations { range ->
    val style = range.item
    if (style !is SpanStyle || style.letterSpacing.isUnspecified) return@flatMapAnnotations listOf(range)
    val rest = style.copy(letterSpacing = TextUnit.Unspecified)
    if (rest == SpanStyle()) emptyList() else listOf(AnnotatedString.Range(rest, range.start, range.end, range.tag))
}

/** The slice behind each run of [text]: the outline builder makes one run per style range. */
private fun runSlices(text: AnnotatedString, slices: List<SpacingSlice>): List<SpacingSlice?> {
    val length = text.length
    val bounds = (text.spanStyles.flatMap { listOf(it.start, it.end) } + 0 + length)
        .map { it.coerceIn(0, length) }.distinct().sorted()
    return bounds.dropLast(1).map { start -> slices.firstOrNull { start >= it.start && start < it.end } }
}

/**
 * Joins the outlines of the same glyphs at both spacings, so that each glyph knows where it starts
 * and where it ends. Returns null when the two sets differ; the text then draws from its layouts.
 */
private fun blendRuns(
    start: List<VectorGlyphRun>,
    end: List<VectorGlyphRun>,
    slices: List<SpacingSlice?>,
    pxPerSp: Float,
): List<VectorGlyphRun>? {
    if (start.size != end.size) return null
    for (i in start.indices) if (start[i].glyphs.size != end[i].glyphs.size) return null
    return start.mapIndexed { i, a ->
        val b = end[i]
        val slice = if (slices.size == start.size) slices[i] else null
        val blended = VectorGlyphRun(
            glyphs = a.glyphs.mapIndexed { gi, g -> VectorGlyphOutline(g.path, g.x, g.y, endX = b.glyphs[gi].x) },
            decorationPath = a.decorationPath,
            argbColor = a.argbColor,
            backgroundRect = a.backgroundRect,
            backgroundArgbColor = a.backgroundArgbColor,
            bar = barOf(a, b, (slice?.startSp ?: 0f) * pxPerSp, (slice?.endSp ?: 0f) * pxPerSp),
        )
        if (b !== a) {
            // Same shapes as the first set: only their positions were needed.
            for (g in b.glyphs) g.path.close()
            b.decorationPath?.close()
        }
        blended
    }
}

// The outline builder ends a run's bars after the last glyph. The text at rest also covers the
// spacing after that glyph, so the bars get it here.
private fun barOf(start: VectorGlyphRun, end: VectorGlyphRun, startTrailingPx: Float, endTrailingPx: Float): RunBar? {
    val a = start.backgroundRect ?: start.decorationPath?.bounds ?: return null
    val b = end.backgroundRect ?: end.decorationPath?.bounds ?: return null
    if (a.width <= 0f) return null
    return RunBar(a.left, a.right, a.left, a.right + startTrailingPx, b.left, b.right + endTrailingPx)
}

/**
 * Where the background, underline and strikethrough of a tracked run start and end. They are drawn
 * from [left] to [right], and [place] stretches that range to fit the letter spacing of the frame.
 */
class RunBar(
    private val left: Float,
    private val right: Float,
    private val startLeft: Float,
    private val startRight: Float,
    private val endLeft: Float,
    private val endRight: Float,
) {
    internal fun place(canvas: SkiaCanvas, blend: Float) {
        val l = startLeft + (endLeft - startLeft) * blend
        val r = startRight + (endRight - startRight) * blend
        val stretch = (r - l) / (right - left)
        canvas.translate(l - left * stretch, 0f)
        canvas.scale(stretch, 1f)
    }
}

/** Draws the run's background with the letter spacing at [blend]. */
internal fun VectorGlyphRun.drawBackground(canvas: SkiaCanvas, blend: Float, paint: SkiaPaint) {
    val rect = backgroundRect ?: return
    if (bar == null) {
        canvas.drawRect(rect, paint)
        return
    }
    canvas.save()
    bar.place(canvas, blend)
    canvas.drawRect(rect, paint)
    canvas.restore()
}

/** Draws the run's underline and strikethrough with the letter spacing at [blend]. */
internal fun VectorGlyphRun.drawDecoration(canvas: SkiaCanvas, blend: Float, paint: SkiaPaint) {
    val path = decorationPath ?: return
    if (bar == null) {
        canvas.drawPath(path, paint)
        return
    }
    canvas.save()
    bar.place(canvas, blend)
    canvas.drawPath(path, paint)
    canvas.restore()
}
