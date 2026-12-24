package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isUnspecified
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.text.magic.MagicTextDiff
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import kotlin.math.abs
import org.jetbrains.skia.Font as SkiaFont
import org.jetbrains.skia.Rect as SkiaRect

/**
 * The letters of one moving piece that keeps its size and changes its letter spacing.
 *
 * Each letter is a normal move of its own small layout, with the timing of the piece. So it keeps the
 * thickness of the text at rest, and a frame lays nothing out. The piece is still one group in the
 * plan: only its drawing is split. [LetterSpacingMoveDrawing] draws it.
 */
class LetterSpacingMove internal constructor(
    /** One move per letter, or per letters that must stay together, such as joined Arabic letters. */
    val letters: List<DrawableGroup>,
    /** The bars of the `from` text. */
    internal val fromBars: List<LetterBar>,
    /** The bars of the `to` text. */
    internal val toBars: List<LetterBar>,
)

/**
 * An underline, a strikethrough or a background of a [LetterSpacingMove]. The letters are drawn
 * without them, because a bar cut into letters would show gaps. One rectangle grows with the spacing.
 */
internal class LetterBar(
    val isBackground: Boolean,
    val argbColor: Int,
    /** The top edge, from the baseline of the line. */
    val top: Float,
    val height: Float,
    val start: BarPlace,
    val end: BarPlace,
)

/** Where a [LetterBar] sits at one end of the move. */
internal class BarPlace(val left: Float, val right: Float, val lineBaseline: Float)

/** One end of the move of one piece. */
private class MoveEnd(val partition: AdmittedPartition, val piece: AdmittedPiece) {
    val style: TextStyle = partition.effectiveStyle
    val text: AnnotatedString = partition.wholeText.subSequence(piece.start, piece.end)
    val spacing = SpacingEndpoint(text, style, piece.dominantFontSizeSp, ratio = 1f)

    /** Whether every letter runs left to right. */
    val isLeftToRight: Boolean by lazy(LazyThreadSafetyMode.NONE) {
        text.indices.all { piece.layout.getBidiRunDirection(it) == ResolvedTextDirection.Ltr }
    }

    /** The style of the letters in `[start, end)`, where no span starts or ends. Its font size is in sp. */
    fun styleAt(start: Int, end: Int): SpanStyle =
        text.spanStyles.fold(style.toSpanStyle()) { merged, span ->
            if (span.start < end && span.end > start) merged.merge(span.item) else merged
        }.copy(fontSize = spacing.fontSpAt(start).sp)

    /** The ranges between the starts and ends of all spans. */
    fun styleRanges(): List<TextRange> = rangesBetween(spacing.cuts, text.length)

    fun barPlace(start: Int, end: Int): BarPlace {
        val boxes = (start until end).map { piece.layout.getBoundingBox(it) }
        return BarPlace(
            left = piece.originX + boxes.minOf { it.left },
            right = piece.originX + boxes.maxOf { it.right },
            lineBaseline = partition.wholeLayout.getLineBaseline(piece.line),
        )
    }
}

/** Letter spacing closer than this, in sp, is the same spacing. */
private const val SAME_SPACING_SP = 0.01f

private fun rangesBetween(cuts: List<Int>, length: Int): List<TextRange> =
    (cuts + 0 + length).map { it.coerceIn(0, length) }.distinct().sorted().zipWithNext { a, b -> TextRange(a, b) }

/** Plans [LetterSpacingMove]s. */
internal class LetterSpacingSplitter(
    private val from: AdmittedPartition,
    private val to: AdmittedPartition,
    private val measurer: TextMeasurer,
    private val density: Density,
    private val fontResolver: DeckFontResolver?,
) {
    /** False for most moves. This quick check keeps all other work here away from them. */
    val spacingMayChange: Boolean =
        from.effectiveStyle.letterSpacing != to.effectiveStyle.letterSpacing ||
            from.wholeText.spanStyles.any { !it.item.letterSpacing.isUnspecified } ||
            to.wholeText.spanStyles.any { !it.item.letterSpacing.isUnspecified }

    /**
     * The letters of [move], or null when no space between its letters changes. The space after the
     * last letter shows only under a bar, so a piece of one plain letter moves as a whole.
     */
    fun split(move: DrawableGroup): LetterSpacingMove? {
        val start = MoveEnd(from, move.sourcePieces.single())
        val end = MoveEnd(to, move.targetPieces.single())
        val slices = spacingSlices(start.text.length, start.spacing, end.spacing) ?: return null
        val changed = slices.filter { abs(it.startSp - it.endSp) > SAME_SPACING_SP }
        if (changed.isEmpty()) return null
        // A gradient spans the whole piece. Letters would each get their own.
        if (start.hasBrush() || end.hasBrush()) return null

        // The spacing of a letter is on its right. In right-to-left text that is before the letter.
        val rightToLeft = start.piece.isRtl
        val openings = MagicTextDiff.splitGraphemeClusters(start.text.text).map { it.start }.filter { cut ->
            val spaced = if (rightToLeft) cut else cut - 1
            cut > 0 && changed.any { spaced >= it.start && spaced < it.end }
        }
        val hasBar = start.hasBar() || end.hasBar()
        if (openings.isEmpty() && !hasBar) return null

        val safe = safeCuts(start).intersect(safeCuts(end))
        val ranges = rangesBetween(openings.filter { it in safe }, start.text.length)
            .filter { start.text.text.substring(it.start, it.end).isNotBlank() }
        val sources = placeOpenedLigatures(start, ranges, pieces(start, ranges, hasBar), slices) { it.startSp }
        val targets = placeOpenedLigatures(end, ranges, pieces(end, ranges, hasBar), slices) { it.endSp }
        val letters = ranges.indices.map { i ->
            // Letters that must stay together but change their spacing fade from one form to the other.
            val opens = openings.any { it > ranges[i].start && it < ranges[i].end }
            letter(move, i, sources[i], targets[i], fades = opens && widthChanges(sources[i], targets[i]))
        }
        if (!hasBar && letters.size == 1 && !letters.single().styleChanged) return null
        return LetterSpacingMove(
            letters = letters,
            fromBars = bars(start, start, end),
            // Without a style change the bars of both texts look the same.
            toBars = if (move.styleChanged) bars(end, start, end) else emptyList(),
        )
    }

    /** Whether the two styles differ in more than their letter spacing. If not, no cross-fade is needed. */
    fun looksDifferent(fromPiece: AdmittedPiece, toPiece: AdmittedPiece): Boolean {
        val start = MoveEnd(from, fromPiece)
        val end = MoveEnd(to, toPiece)
        return rangesBetween(start.spacing.cuts + end.spacing.cuts, start.text.length).any {
            start.styleAt(it.start, it.end).withoutSpacing() != end.styleAt(it.start, it.end).withoutSpacing()
        }
    }

    private fun letter(move: DrawableGroup, index: Int, source: AdmittedPiece, target: AdmittedPiece, fades: Boolean) =
        DrawableGroup(
            id = index,
            kind = DrawableGroupKind.Move,
            sourcePieces = listOf(source),
            targetPieces = listOf(target),
            styleChanged = fades,
            sizeChanged = false,
            startMs = move.startMs,
            endMs = move.endMs,
            curve = move.curve,
            additiveLayerBounds = if (fades) {
                PieceInkBounds.unionShifted(
                    listOf(source, target).map {
                        Triple(PieceInkBounds.measureSingleLayoutInkBounds(it.layout), 0f, it.originY - it.paintedBaselineY)
                    },
                )
            } else {
                null
            },
        )

    /** False when the paragraph adds no spacing to these letters, as in Arabic. */
    private fun widthChanges(source: AdmittedPiece, target: AdmittedPiece): Boolean {
        fun width(piece: AdmittedPiece) = piece.layout.getLineRight(0) - piece.layout.getLineLeft(0)
        return abs(width(source) - width(target)) > 0.01f
    }

    /** Lays out [ranges] of the piece as `by: character` lays out its letters. */
    private fun pieces(at: MoveEnd, ranges: List<TextRange>, hasBar: Boolean): List<AdmittedPiece> =
        TwoConditionPartitioner.buildPieces(
            candidates = ranges.map {
                CandidateSpan(
                    start = at.piece.start + it.start,
                    end = at.piece.start + it.end,
                    line = at.piece.line,
                    level = PartitionGranularity.Character,
                    wordGroupId = at.piece.wordGroupId,
                    isFullLine = at.piece.isFullLine && it.length == at.text.length,
                )
            },
            text = if (hasBar) at.partition.wholeText.withoutBars() else at.partition.wholeText,
            style = if (hasBar) at.style.copy(background = Color.Unspecified, textDecoration = TextDecoration.None) else at.style,
            wholeLayout = at.partition.wholeLayout,
            measurer = measurer,
            density = density,
            fontResolver = fontResolver,
        )

    /**
     * Where the text of [at] can be cut into letters. A standard ligature such as "ffi" opens: its
     * letters have the same look, so the change of shape in one frame does not show. Other shapes stay
     * in one part, because their letters look different: letters that join, or "=>" as an arrow.
     */
    private fun safeCuts(at: MoveEnd): Set<Int> {
        if (!at.isLeftToRight) {
            val raw = at.text.text
            val graphemes = MagicTextDiff.splitGraphemeClusters(raw)
            // Hebrew letters do not join. Arabic letters do, and mixed directions reorder the letters.
            val separate = at.piece.isRtl && graphemes.all { Character.UnicodeScript.of(raw.codePointAt(it.start)) in SEPARATE_RTL_SCRIPTS }
            return if (separate) graphemes.map { it.start }.toSet() else emptySet()
        }
        return glyphCuts(at, openedText(at), at.style.copy(fontFeatureSettings = withoutLigatures(at.style.fontFeatureSettings)))
    }

    /**
     * Puts the letters of each ligature that [at] shows at rest inside the width of that ligature. The
     * paragraph only knows equal shares of it, but an "i" is narrower than an "f".
     */
    private fun placeOpenedLigatures(
        at: MoveEnd,
        ranges: List<TextRange>,
        letters: List<AdmittedPiece>,
        slices: List<SpacingSlice>,
        spacingSp: (SpacingSlice) -> Float,
    ): List<AdmittedPiece> {
        // Letters with positive spacing form no ligature.
        if (!at.isLeftToRight || slices.all { spacingSp(it) > 0f }) return letters
        val atRest = glyphCuts(at, restingText(at, slices, spacingSp), at.style)
        if (ranges.all { it.start in atRest }) return letters
        val opened = openedText(at)
        val cuts = (atRest + 0 + at.text.length).sorted()
        val out = letters.toMutableList()
        for ((first, last) in cuts.zipWithNext()) {
            val inside = ranges.indices.filter { ranges[it].start >= first && ranges[it].start < last }
            if (inside.size < 2) continue
            val layout = measurer.measure(
                text = opened.subSequence(first, last),
                style = at.piece.layout.layoutInput.style.copy(fontFeatureSettings = withoutLigatures(at.style.fontFeatureSettings)),
                softWrap = false,
                maxLines = 1,
            )
            val natural = layout.getLineRight(0) - layout.getLineLeft(0)
            if (natural <= 0f) continue
            val left = at.piece.layout.getBoundingBox(first).left
            val scale = (at.piece.layout.getBoundingBox(last - 1).right - left) / natural
            for (i in inside) {
                val offset = layout.getBoundingBox(ranges[i].start - first).left - layout.getLineLeft(0)
                out[i] = letters[i].copy(originX = at.piece.originX + left + offset * scale)
            }
        }
        return out
    }

    /** The starts of the parts of [glyphText] that share no glyph. */
    private fun glyphCuts(at: MoveEnd, glyphText: AnnotatedString, baseStyle: TextStyle): Set<Int> {
        val raw = at.text.text
        val graphemes = MagicTextDiff.splitGraphemeClusters(raw)
        val fontFamilyResolver = at.piece.layout.layoutInput.fontFamilyResolver
        val typeface = SkiaTypefaceCache.resolve(
            fontFamily = at.piece.dominantFontFamily,
            weight = at.piece.dominantFontWeight,
            style = at.piece.dominantFontStyle,
            fontResolver = fontResolver,
            fontFamilyResolver = fontFamilyResolver,
        ) ?: return emptySet()
        // The paragraph takes a letter that the face lacks from another face, so no ligature reaches it.
        val coverage = graphemes.map {
            val letter = raw.substring(it.start, it.end)
            when {
                SingleFaceShaper.covers(typeface, letter) -> Coverage.InFace
                shapedClusterParagraphRefusal(letter) { true } == null -> Coverage.OtherFace
                else -> Coverage.OtherFaceComplex
            }
        }
        val pxPerSp = density.density * density.fontScale
        val cuts = HashSet<Int>()
        var first = 0
        while (first < graphemes.size) {
            var next = first + 1
            while (next < graphemes.size && coverage[next] == coverage[first] && coverage[first] != Coverage.OtherFace) next++
            val start = graphemes[first].start
            val end = graphemes[next - 1].end
            cuts += start
            if (coverage[first] == Coverage.InFace) {
                ShapedClusterSegmenter.clusters(
                    text = glyphText,
                    baseStyle = baseStyle,
                    start = start,
                    end = end,
                    fontResolver = fontResolver,
                    fontFamilyResolver = fontFamilyResolver,
                    fontSizePx = { (if (it.fontSize.isSp) it.fontSize.value else at.piece.dominantFontSizeSp) * pxPerSp },
                ).mapTo(cuts) { it.start }
            }
            first = next
        }
        return cuts
    }

    private enum class Coverage { InFace, OtherFace, OtherFaceComplex }

    /**
     * The text with only the styles that choose glyphs, and no standard ligatures. A shape can reach
     * across a change of colour, so colours must not cut the text.
     */
    private fun openedText(at: MoveEnd): AnnotatedString = glyphText(at) { style ->
        if (style.fontFeatureSettings == null) style else style.copy(fontFeatureSettings = withoutLigatures(style.fontFeatureSettings))
    }

    /** The same with the ligatures that the text shows at rest. */
    private fun restingText(at: MoveEnd, slices: List<SpacingSlice>, spacingSp: (SpacingSlice) -> Float): AnnotatedString =
        buildAnnotatedString {
            append(glyphText(at) { it })
            for (slice in slices) {
                if (spacingSp(slice) <= 0f) continue
                val settings = at.styleAt(slice.start, slice.start + 1).fontFeatureSettings
                addStyle(SpanStyle(fontFeatureSettings = withoutLigatures(settings)), slice.start, slice.end)
            }
        }

    private fun glyphText(at: MoveEnd, change: (SpanStyle) -> SpanStyle): AnnotatedString = buildAnnotatedString {
        append(at.text.text)
        for (span in at.text.spanStyles) {
            val fontOnly = change(span.item.fontOnly())
            if (fontOnly != SpanStyle()) addStyle(fontOnly, span.start, span.end)
        }
    }

    /** The bars of the text at [owner], with their places at both ends of the move. */
    private fun bars(owner: MoveEnd, start: MoveEnd, end: MoveEnd): List<LetterBar> {
        if (!owner.hasBar()) return emptyList()
        val out = ArrayList<LetterBar>()
        for (range in owner.styleRanges()) {
            val style = owner.styleAt(range.start, range.end)
            fun add(isBackground: Boolean, color: Color, top: Float, height: Float) {
                val bar = LetterBar(
                    isBackground, color.toArgb(), top, height,
                    start.barPlace(range.start, range.end), end.barPlace(range.start, range.end),
                )
                // Two runs with the same bar share it, so no edge shows between them.
                val before = out.indexOfLast { it.isContinuedBy(bar) }
                if (before >= 0) out[before] = out[before].joinedWith(bar) else out += bar
            }
            if (style.hasBackground()) {
                backgroundRows(owner, range)?.let { (top, height) -> add(true, style.background, top, height) }
            }
            val line = style.textDecoration ?: TextDecoration.None
            if (line != TextDecoration.None) {
                val color = if (style.color.isSpecified) style.color else Color.Black
                for ((top, height) in lineRows(owner, style, line)) add(false, color, top, height)
            }
        }
        return out
    }

    /**
     * Top and height of the lines of [decoration], from the baseline. The paragraph uses the same
     * rules (Skia's `Decorations.cpp`): the face's own values, or a share of the font size.
     */
    private fun lineRows(at: MoveEnd, style: SpanStyle, decoration: TextDecoration): List<Pair<Float, Float>> {
        val typeface = SkiaTypefaceCache.resolve(
            fontFamily = style.fontFamily,
            weight = style.fontWeight ?: FontWeight.Normal,
            style = style.fontStyle ?: FontStyle.Normal,
            fontResolver = fontResolver,
            fontFamilyResolver = at.piece.layout.layoutInput.fontFamilyResolver,
        ) ?: return emptyList()
        val sizePx = style.fontSize.value * density.density * density.fontScale
        val metrics = SkiaFont(typeface, sizePx).use { it.metrics }
        val underline = TextDecoration.Underline in decoration
        val strike = TextDecoration.LineThrough in decoration
        val ownThickness = if (underline) metrics.underlineThickness else metrics.strikeoutThickness?.takeIf { it > 0f } ?: metrics.underlineThickness
        val thickness = ownThickness?.takeIf { it > 0f } ?: (sizePx / 14f)
        val shift = style.baselineShift?.let { -it.multiplier * sizePx } ?: 0f
        return buildList {
            if (underline) add((metrics.underlinePosition?.takeIf { it > 0f } ?: thickness) + shift - thickness / 2 to thickness)
            if (strike) add((metrics.strikeoutPosition ?: (metrics.xHeight / -2)) + shift - thickness / 2 to thickness)
        }
    }

    /**
     * Top and height of the background of [range], from the baseline. The line height changes it in
     * ways the font does not tell, so it is measured from a copy of the text without visible letters.
     */
    private fun backgroundRows(at: MoveEnd, range: TextRange): Pair<Float, Float>? {
        val text = buildAnnotatedString {
            append(at.text.text)
            for (span in at.text.spanStyles) addStyle(span.item.fontOnly(), span.start, span.end)
            addStyle(SpanStyle(background = Color.White), range.start, range.end)
        }
        val layout = measurer.measure(
            text = text,
            style = at.piece.layout.layoutInput.style.copy(
                color = Color.Transparent,
                background = Color.Unspecified,
                textDecoration = TextDecoration.None,
                shadow = null,
            ),
            softWrap = false,
            maxLines = 1,
        )
        val box = PieceInkBounds.measureLayoutSubpixelInkBox(layout) ?: return null
        return box.top - layout.firstBaseline to box.height
    }

    private companion object {
        val SEPARATE_RTL_SCRIPTS: Set<Character.UnicodeScript> =
            setOf(Character.UnicodeScript.HEBREW, Character.UnicodeScript.COMMON, Character.UnicodeScript.INHERITED)
    }
}

/**
 * The layer of the whole piece, widened for a [LetterSpacingMove]. A letter of one style can sit where
 * the other style has its letter, so its ink can pass the edge of the text at rest by a little.
 */
internal fun SkiaRect.widenedForLetters(): SkiaRect {
    val extra = height / 4
    return SkiaRect.makeLTRB(left - extra, top - extra, right + extra, bottom + extra)
}

private fun SpanStyle.hasBackground(): Boolean = background.isSpecified && background.alpha > 0f

private fun MoveEnd.hasBar(): Boolean = styleRanges().any {
    val merged = styleAt(it.start, it.end)
    merged.hasBackground() || (merged.textDecoration ?: TextDecoration.None) != TextDecoration.None
}

private fun MoveEnd.hasBrush(): Boolean = style.brush != null || text.spanStyles.any { it.item.brush != null }

private fun AnnotatedString.withoutBars(): AnnotatedString = buildAnnotatedString {
    append(this@withoutBars.text)
    for (span in this@withoutBars.spanStyles) {
        addStyle(span.item.copy(background = Color.Unspecified, textDecoration = null), span.start, span.end)
    }
    for (paragraph in this@withoutBars.paragraphStyles) addStyle(paragraph.item, paragraph.start, paragraph.end)
}

/** Only the parts of a style that choose glyphs and their size. */
private fun SpanStyle.fontOnly(): SpanStyle = SpanStyle(
    fontSize = fontSize,
    fontWeight = fontWeight,
    fontStyle = fontStyle,
    fontSynthesis = fontSynthesis,
    fontFamily = fontFamily,
    fontFeatureSettings = fontFeatureSettings,
)

private fun SpanStyle.withoutSpacing(): SpanStyle = copy(
    letterSpacing = TextUnit.Unspecified,
    fontWeight = fontWeight ?: FontWeight.Normal,
    fontStyle = fontStyle ?: FontStyle.Normal,
    textDecoration = textDecoration ?: TextDecoration.None,
)

private fun LetterBar.isContinuedBy(next: LetterBar): Boolean =
    isBackground == next.isBackground && argbColor == next.argbColor && top == next.top && height == next.height &&
        start.touches(next.start) && end.touches(next.end)

private fun BarPlace.touches(next: BarPlace): Boolean = abs(right - next.left) < 0.01f || abs(next.right - left) < 0.01f

private fun LetterBar.joinedWith(next: LetterBar): LetterBar =
    LetterBar(isBackground, argbColor, top, height, start.joinedWith(next.start), end.joinedWith(next.end))

private fun BarPlace.joinedWith(next: BarPlace): BarPlace =
    BarPlace(minOf(left, next.left), maxOf(right, next.right), lineBaseline)
