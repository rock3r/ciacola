package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import dev.bnorm.storyboard.text.magic.MagicTextDiff
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import org.jetbrains.skia.Font as SkiaFont

/**
 * Splits text into shaped glyph clusters for `by: character` delivery (#306).
 *
 * A shaped glyph cluster is one or more grapheme clusters that the shaper draws as one
 * inseparable unit. The segmenter starts from grapheme clusters (so combining marks and emoji ZWJ
 * sequences are already whole) and then keeps a boundary between two graphemes only when it is
 * safe to break there: shaping the text on each side on its own must produce exactly the glyphs
 * that shaping the whole run produces.
 *
 * This catches both kinds of ligature:
 * - real ligatures (`fi` in many text faces), where the shaper merges several characters into one
 *   glyph, so the glyph count changes when the pair is split;
 * - contextual ligatures (`->`, `--`, `//` in JetBrains Mono), where `calt` swaps each character
 *   for a "ligature part" glyph but keeps one glyph per character, so only the glyph ids change.
 *
 * The check runs per style run (a span of text with one font, weight, style, size and feature
 * set), because the paragraph shaper never forms a ligature across a style change. Boundaries
 * between style runs are kept. If a run's typeface cannot be resolved, or lacks a glyph for any of
 * its characters (so the paragraph would use font fallback), the whole run stays one cluster.
 *
 * Pixel equivalence (Condition 2 in [TwoConditionPartitioner]) still checks every resulting piece.
 */
internal object ShapedClusterSegmenter {

    /** Upper bound on graphemes per style run that are checked boundary by boundary. */
    internal const val MAX_GRAPHEMES_PER_RUN = 256

    /**
     * Returns the shaped glyph clusters of `text[start, end)` as absolute UTF-16 ranges, in text
     * order. The ranges cover `[start, end)` without gaps.
     */
    fun clusters(
        text: AnnotatedString,
        baseStyle: TextStyle,
        start: Int,
        end: Int,
        fontResolver: DeckFontResolver?,
        fontFamilyResolver: FontFamily.Resolver?,
        fontSizePx: (SpanStyle) -> Float,
    ): List<TextRange> {
        if (end <= start) return emptyList()
        val result = ArrayList<TextRange>()
        for (run in styleRuns(text, start, end)) {
            val merged = mergedSpanStyle(text, baseStyle, run.start, run.end)
            val typeface = SkiaTypefaceCache.resolve(
                fontFamily = merged.fontFamily ?: baseStyle.fontFamily,
                weight = merged.fontWeight ?: baseStyle.fontWeight ?: FontWeight.Normal,
                style = merged.fontStyle ?: baseStyle.fontStyle ?: FontStyle.Normal,
                fontResolver = fontResolver,
                fontFamilyResolver = fontFamilyResolver,
            )
            val runText = text.text.substring(run.start, run.end)
            if (typeface == null || !SingleFaceShaper.covers(typeface, runText)) {
                result += run
                continue
            }
            val options = VectorGlyphOutlineBuilder.parseShapingOptions(
                merged.fontFeatureSettings ?: baseStyle.fontFeatureSettings,
                isRtl = false,
            )
            SkiaFont(typeface, fontSizePx(merged)).use { font ->
                val local = clustersOfRun(runText) { s -> SingleFaceShaper.shape(s, font, options).glyphs }
                for (range in local) {
                    result += TextRange(run.start + range.start, run.start + range.end)
                }
            }
        }
        return result
    }

    /**
     * Groups the grapheme clusters of [runText] into shaped clusters, using [shapeGlyphs] to shape
     * a string with one font and return its glyph ids in visual order. Exposed for tests.
     */
    internal fun clustersOfRun(runText: String, shapeGlyphs: (String) -> ShortArray): List<TextRange> {
        val graphemes = MagicTextDiff.splitGraphemeClusters(runText)
        if (graphemes.size <= 1 || graphemes.size > MAX_GRAPHEMES_PER_RUN) {
            return listOf(TextRange(0, runText.length))
        }
        val whole = shapeGlyphs(runText)
        val result = ArrayList<TextRange>(graphemes.size)
        var clusterStart = 0
        for (i in 1 until graphemes.size) {
            val boundary = graphemes[i].start
            if (isSafeToBreak(runText, boundary, whole, shapeGlyphs)) {
                result += TextRange(clusterStart, boundary)
                clusterStart = boundary
            }
        }
        result += TextRange(clusterStart, runText.length)
        return result
    }

    private fun isSafeToBreak(
        runText: String,
        boundary: Int,
        whole: ShortArray,
        shapeGlyphs: (String) -> ShortArray,
    ): Boolean {
        val left = shapeGlyphs(runText.substring(0, boundary))
        if (left.size >= whole.size) return false
        for (i in left.indices) {
            if (left[i] != whole[i]) return false
        }
        val right = shapeGlyphs(runText.substring(boundary))
        if (left.size + right.size != whole.size) return false
        for (i in right.indices) {
            if (right[i] != whole[left.size + i]) return false
        }
        return true
    }

    /** Splits `[start, end)` at every span-style boundary that falls inside it. */
    private fun styleRuns(text: AnnotatedString, start: Int, end: Int): List<TextRange> {
        val cuts = sortedSetOf(start, end)
        for (span in text.spanStyles) {
            if (span.start in (start + 1) until end) cuts += span.start
            if (span.end in (start + 1) until end) cuts += span.end
        }
        val bounds = cuts.toIntArray()
        return (0 until bounds.size - 1).map { TextRange(bounds[it], bounds[it + 1]) }
    }

    private fun mergedSpanStyle(text: AnnotatedString, baseStyle: TextStyle, start: Int, end: Int): SpanStyle {
        var merged = baseStyle.toSpanStyle()
        for (span in text.spanStyles) {
            if (span.start < end && span.end > start) merged = merged.merge(span.item)
        }
        return merged
    }
}
