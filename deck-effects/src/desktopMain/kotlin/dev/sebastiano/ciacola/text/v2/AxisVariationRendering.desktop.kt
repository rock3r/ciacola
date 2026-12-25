package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.FontHinting as ComposeFontHinting
import androidx.compose.ui.text.FontRasterizationSettings
import androidx.compose.ui.text.FontSmoothing
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.isUnspecified
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.effects.v2.GlyphScramble
import java.text.Bidi
import kotlin.math.floor
import kotlin.math.round
import kotlin.math.roundToInt
import org.jetbrains.skia.Font as SkiaFont
import org.jetbrains.skia.FontEdging
import org.jetbrains.skia.FontHinting
import org.jetbrains.skia.FontVariation as SkiaFontVariation
import org.jetbrains.skia.Paint as SkiaPaint
import org.jetbrains.skia.Point
import org.jetbrains.skia.TextBlob
import org.jetbrains.skia.Typeface as SkiaTypeface
import org.jetbrains.skia.shaper.HbIcuScriptRunIterator
import org.jetbrains.skia.shaper.IcuBidiRunIterator
import org.jetbrains.skia.shaper.RunHandler
import org.jetbrains.skia.shaper.RunInfo
import org.jetbrains.skia.shaper.Shaper
import org.jetbrains.skia.shaper.ShapingOptions
import org.jetbrains.skia.shaper.TrivialFontRunIterator
import org.jetbrains.skia.shaper.TrivialLanguageRunIterator

/**
 * Bounded cache of Skia typeface clones at animated variable-axis coordinates.
 *
 * Axis animation never goes through Compose's `FontFamily` cache: each frame asks for a clone of the
 * piece's resting typeface at quantized coordinates. Every axis is split into [STEPS_PER_RANGE]
 * buckets, which puts a 100 to 900 `wght` axis on 4 unit steps: below what the eye can tell apart
 * at projector sizes, and few enough distinct values that a per-character wave keeps hitting the
 * cache instead of cloning. Settled text never comes here (an offset that rounds to rest returns
 * `null`, and callers draw the exact resting face).
 *
 * At most [CAPACITY] clones are kept in LRU order. Clones cost about 14 KB of native memory each and
 * Skia does not return it when they are closed, so the cache is bounded rather than keyed by exact
 * values; [CAPACITY] is sized above the distinct values one axis can take ([STEPS_PER_RANGE] + 1),
 * because an LRU smaller than the set of values a wave cycles through misses on every lookup and
 * re-clones every glyph every frame. Evicted clones are closed only after [RETIRED_LIMIT] further
 * evictions, so a clone fetched by a concurrent renderer (for example a video export) is never freed
 * while it is being drawn (a Skia `Font` keeps its typeface alive once created). Native handles
 * therefore stay bounded at `CAPACITY + RETIRED_LIMIT` however long a looping animation runs.
 */
internal object AxisVariationCache {
    const val CAPACITY: Int = 512
    const val RETIRED_LIMIT: Int = 64
    const val STEPS_PER_RANGE: Int = 200

    private data class Key(val restId: Int, val coordinates: List<Pair<String, Float>>)

    private val lock = Any()
    private val clones = LinkedHashMap<Key, SkiaTypeface>(64, 0.75f, true)
    private val retired = ArrayDeque<SkiaTypeface>()
    private var hitCount = 0L
    private var missCount = 0L

    /** Lookups served from the cache since the last [clearForTests]. */
    val hits: Long
        get() = synchronized(lock) { hitCount }

    /** Lookups that had to clone since the last [clearForTests]. */
    val misses: Long
        get() = synchronized(lock) { missCount }

    /** The quantization step, in axis units, for an axis spanning [minValue] to [maxValue]. */
    fun stepFor(minValue: Float, maxValue: Float): Float = ((maxValue - minValue) / STEPS_PER_RANGE).coerceAtLeast(1e-3f)

    /** Live native clones held by the cache, including retired ones not yet closed. */
    val liveCount: Int
        get() = synchronized(lock) { clones.size + retired.size }

    /**
     * Returns [rest] with [offsets] (axis units, keyed by tag) added to its coordinates and clamped
     * to each axis's range, or `null` when none of [offsets] hits an axis the face has or every
     * offset rounds to the resting coordinate.
     */
    fun withOffsets(rest: SkiaTypeface, offsets: Map<String, Float>): SkiaTypeface? {
        if (offsets.isEmpty()) return null
        val axes = rest.variationAxes ?: return null
        if (axes.isEmpty()) return null
        val current = HashMap<String, Float>()
        rest.variations?.forEach { current[it.tag] = it.value }

        val coordinates = ArrayList<Pair<String, Float>>(axes.size)
        var moved = false
        for (axis in axes) {
            val restValue = current[axis.tag] ?: axis.defaultValue
            val offset = offsets[axis.tag]
            val target = if (offset == null) restValue else (restValue + offset).coerceIn(axis.minValue, axis.maxValue)
            val step = stepFor(axis.minValue, axis.maxValue)
            // Buckets start at the axis minimum, so an axis takes at most STEPS_PER_RANGE + 1 values.
            val quantized = (axis.minValue + ((target - axis.minValue) / step).roundToInt() * step).coerceIn(axis.minValue, axis.maxValue)
            if (offset != null && (quantized - restValue).let { it > step / 2f || it < -step / 2f }) moved = true
            coordinates += axis.tag to quantized
        }
        if (!moved) return null
        return lookup(rest, coordinates)
    }

    /**
     * Returns [rest] cloned at exactly [coordinates] (every axis of the face, in `fvar` order), from
     * the same bounded LRU as [withOffsets] but without quantizing. Callers pass coordinates that are
     * already on a coarse grid (whole-run axis interpolation snaps its progress), so the set of
     * distinct values stays small, and the LRU bounds it either way.
     */
    fun at(rest: SkiaTypeface, coordinates: List<Pair<String, Float>>): SkiaTypeface? = lookup(rest, coordinates)

    private fun lookup(rest: SkiaTypeface, coordinates: List<Pair<String, Float>>): SkiaTypeface? {
        val key = Key(rest.uniqueId, coordinates)
        synchronized(lock) {
            clones[key]?.let {
                hitCount++
                return it
            }
            missCount++
        }
        val clone = try {
            rest.makeClone(coordinates.map { (tag, value) -> SkiaFontVariation(tag, value) }.toTypedArray(), 0)
        } catch (_: Throwable) {
            return null
        }
        synchronized(lock) {
            clones[key]?.let {
                clone.close()
                return it
            }
            clones[key] = clone
            while (clones.size > CAPACITY) {
                val eldest = clones.entries.iterator()
                val entry = eldest.next()
                eldest.remove()
                retired.addLast(entry.value)
            }
            while (retired.size > RETIRED_LIMIT) {
                retired.removeFirst().close()
            }
        }
        return clone
    }

    fun clearForTests() {
        synchronized(lock) {
            clones.values.forEach { it.close() }
            clones.clear()
            retired.forEach { it.close() }
            retired.clear()
            hitCount = 0
            missCount = 0
        }
    }
}

/** Glyphs, pen positions (x, y pairs) and total advance of one shaped line. */
internal class ShapedGlyphLine(val glyphs: ShortArray, val positions: FloatArray, val width: Float)

/**
 * Shapes a line in exactly one font, for pieces drawn glyph by glyph every frame.
 *
 * Skia's `Shaper.shapeLine` builds a font-fallback run iterator over the default font manager on
 * every call, which costs several milliseconds per call (a per-character axis wave calls it twice
 * per glyph per frame) and returns glyph ids of fallback faces that a single-font text blob cannot
 * draw anyway. This shapes with the same bidi, script and language iterators but a single font
 * run, at microseconds per call. Callers check [covers] first, so no character needs fallback,
 * and pass left-to-right options only.
 */
internal object SingleFaceShaper {
    // The language shapeLine's default iterator reports (the process's C++ std::locale).
    private const val LANGUAGE = "C"

    // ICU's UBIDI_DEFAULT_LTR, as shapeLine passes it for left-to-right options. Every caller
    // shapes left-to-right pieces only (right-to-left and mixed-direction pieces keep their paint).
    private const val DEFAULT_LTR = 0xFE

    /** True when [typeface] has a glyph for every character of [text]. */
    fun covers(typeface: SkiaTypeface, text: String): Boolean =
        typeface.getStringGlyphs(text).none { it == 0.toShort() }

    fun shape(text: String, font: SkiaFont, options: ShapingOptions): ShapedGlyphLine {
        if (text.isEmpty()) return ShapedGlyphLine(ShortArray(0), FloatArray(0), 0f)
        val collector = Collector()
        val shaper = Shaper.makeShapeDontWrapOrReorder()
        try {
            val bidi = IcuBidiRunIterator(text, DEFAULT_LTR)
            val script = HbIcuScriptRunIterator(text)
            try {
                shaper.shape(
                    text,
                    TrivialFontRunIterator(text, font),
                    bidi,
                    script,
                    TrivialLanguageRunIterator(text, LANGUAGE),
                    options,
                    Float.POSITIVE_INFINITY,
                    collector,
                )
            } finally {
                bidi.close()
                script.close()
            }
        } finally {
            shaper.close()
        }
        return collector.line()
    }

    private class Collector : RunHandler {
        private val glyphs = ArrayList<Short>()
        private val positions = ArrayList<Float>()
        private var pen = 0f

        override fun beginLine() = Unit

        override fun runInfo(info: RunInfo?) = Unit

        override fun commitRunInfo() = Unit

        override fun runOffset(info: RunInfo?): Point = Point(pen, 0f)

        override fun commitRun(info: RunInfo?, glyphs: ShortArray?, positions: Array<Point?>?, clusters: IntArray?) {
            glyphs?.forEach { this.glyphs += it }
            positions?.forEach { p ->
                this.positions += p?.x ?: 0f
                this.positions += p?.y ?: 0f
            }
            pen += info?.advanceX ?: 0f
        }

        override fun commitLine() = Unit

        fun line() = ShapedGlyphLine(glyphs.toShortArray(), positions.toFloatArray(), pen)
    }
}

/**
 * Draws one admitted piece glyph for glyph instead of painting its prebuilt paragraph layout, with
 * variable-axis offsets and substitute (scrambled) glyphs applied.
 *
 * With axis offsets alone the piece keeps its resting horizontal centre while the axis changes its
 * advance, and stays on its painted baseline. With a scramble, every character is placed in its own
 * resting cell from the paragraph layout and substitutes are centred in the cell they replace
 * (condensed when wider than it), so the line never reflows or overlaps while it decodes. Only plain single-style, left-to-right pieces qualify
 * (no shadow, brush, decoration or background); anything else keeps its normal paint and simply
 * does not animate its axes or scramble.
 *
 * A family without an italic or bold face gets the paragraph's [SyntheticStyle]. It is set only on
 * the fonts that draw, after shaping and measuring, so it never moves a glyph.
 */
internal object AxisPiecePainter {

    /**
     * A paint routine for [piece] at [offsets] with [scramble], or `null` when the piece cannot be
     * drawn glyph by glyph (or neither has anything to draw).
     */
    fun prepare(
        piece: AdmittedPiece,
        offsets: Map<String, Float>,
        density: Density,
        fontResolver: DeckFontResolver?,
        scramble: GlyphScramble? = null,
    ): PieceGlyphRuns? {
        if (offsets.isEmpty() && scramble == null) return null
        if (piece.isRtl) return null
        val layout = piece.layout
        val text = layout.layoutInput.text
        val raw = text.text
        if (raw.isEmpty()) return null
        // Mixed-direction pieces are admitted with isRtl = false; shaping them as one LTR run here
        // would bypass the paragraph's bidi reordering.
        if (Bidi.requiresBidi(raw.toCharArray(), 0, raw.length)) return null
        val baseStyle = layout.layoutInput.style
        var style: SpanStyle = baseStyle.toSpanStyle()
        for (span in text.spanStyles) {
            // A span that does not cover the whole piece means mixed styling: keep the normal paint.
            if (span.start > 0 || span.end < raw.length) return null
            style = style.merge(span.item)
        }
        if (style.brush != null || style.shadow != null || style.background.isSpecified) return null
        if (style.textDecoration != null && style.textDecoration != TextDecoration.None) return null
        if (style.baselineShift != null) return null

        val weight = style.fontWeight ?: FontWeight.Normal
        val fontStyle = style.fontStyle ?: FontStyle.Normal
        val rest = SkiaTypefaceCache.resolve(
            fontFamily = style.fontFamily,
            weight = weight,
            style = fontStyle,
            fontResolver = fontResolver,
            fontFamilyResolver = layout.layoutInput.fontFamilyResolver,
        ) ?: return null
        // Glyph-by-glyph drawing has only the piece's own face: a character it lacks needs the
        // paragraph's font fallback, so such a piece keeps its normal paint.
        if (!SingleFaceShaper.covers(rest, raw)) return null
        val varies = rest.variationAxes?.any { it.tag in offsets } == true
        if (!varies && scramble == null) return null
        // An offset that rounds to rest still draws here, with the rest face: switching to the
        // paragraph paint for a frame mid-animation shows as a twitch, however closely the two match.
        val varied = if (varies) AxisVariationCache.withOffsets(rest, offsets) ?: rest else rest
        val synthetic = SyntheticStyle.of(rest, weight, fontStyle)
        val raster = rasterization(baseStyle)

        val pxPerSp = density.density * density.fontScale
        val sizePx = if (style.fontSize.isUnspecified) piece.dominantFontSizeSp * pxPerSp else style.fontSize.value * pxPerSp
        val letterSpacingPx = when {
            style.letterSpacing.isUnspecified -> 0f
            style.letterSpacing.type == TextUnitType.Sp -> style.letterSpacing.value * pxPerSp
            style.letterSpacing.type == TextUnitType.Em -> style.letterSpacing.value * sizePx
            else -> 0f
        }
        val color = style.color.takeIf { it.isSpecified } ?: Color.Black
        val argb = color.toArgb()
        val baselineLocal = piece.paintedBaselineY - piece.originY
        val options = VectorGlyphOutlineBuilder.parseShapingOptions(style.fontFeatureSettings, isRtl = false)
        if (scramble != null) {
            // Locked characters draw their nominal glyphs one by one, which only matches the resting
            // paragraph when shaping maps each character to its own glyph (no ligatures or
            // contextual substitutions); otherwise the piece keeps its normal paint.
            if (!ScrambleGlyphs.shapesOneToOne(raw, varied, sizePx, style.fontFeatureSettings, options)) return null
            // Resolve through the same path as the node's own face, so declared system families
            // (which have no bundled typeface) fall through to the Compose font resolver.
            val swapFace: (String) -> StyledFace? = { family ->
                fontResolver?.resolveFamily(family)?.let { resolved ->
                    // Clamped as for text set in that family, which gets no synthetic bold either.
                    val swapWeight = resolved.clampWeight(weight, fontStyle)
                    SkiaTypefaceCache.resolve(
                        fontFamily = resolved.fontFamily,
                        weight = swapWeight,
                        style = fontStyle,
                        fontResolver = fontResolver,
                        fontFamilyResolver = layout.layoutInput.fontFamilyResolver,
                    )?.let { StyledFace(it, SyntheticStyle.of(it, swapWeight, fontStyle)) }
                }
            }
            return prepareScramble(piece, raw, scramble, StyledFace(varied, synthetic), sizePx, raster, argb, baselineLocal, moved = varies, swapFace)
        }

        // Only plain pieces skip shaping. Explicit font features can reposition a lone glyph (for
        // example cpsp), which a cached glyph id cannot carry, and fonts with GSUB FeatureVariations
        // (a dollar sign that drops its bar at heavy weights) pick glyphs by axis position: both
        // keep shaping the varied face every frame.
        val singleGlyph = if (
            raw.length == 1 &&
            !raw[0].isSurrogate() &&
            style.fontFeatureSettings.isNullOrBlank() &&
            !ScrambleGlyphs.hasFeatureVariations(rest)
        ) {
            ScrambleGlyphs.shapedSingleGlyph(raw, rest, sizePx, style.fontFeatureSettings, options)
        } else {
            null
        }
        if (singleGlyph != null) {
            // Per-character delivery: the piece's glyph (with its default substitutions) is shaped
            // once and cached, so a 48-glyph wave only looks up advances each frame. Variation
            // clones share the resting face's glyph ids, and without FeatureVariations the axis
            // position cannot change which glyph shaping picks.
            return PieceGlyphRuns paint@{ canvas, stroke ->
                val glyphs = shortArrayOf(singleGlyph)
                val restAdvance = SkiaFont(rest, sizePx).use { font ->
                    configure(font, raster)
                    font.getWidths(glyphs)[0]
                }
                SkiaFont(varied, sizePx).use { font ->
                    configure(font, raster)
                    val advance = font.getWidths(glyphs)[0]
                    synthetic.applyTo(font)
                    val blob = TextBlob.makeFromPos(
                        glyphs,
                        arrayOf(Point((restAdvance - advance) / 2f, baselineLocal)),
                        font,
                    ) ?: return@paint
                    PieceGlyphRuns.drawBlob(canvas, blob, argb, stroke)
                    blob.close()
                }
            }
        }

        return PieceGlyphRuns paint@{ canvas, stroke ->
            val restAdvance = SkiaFont(rest, sizePx).use { font ->
                configure(font, raster)
                SingleFaceShaper.shape(raw, font, options).width
            }
            SkiaFont(varied, sizePx).use { font ->
                configure(font, raster)
                val line = SingleFaceShaper.shape(raw, font, options)
                synthetic.applyTo(font)
                val glyphs = line.glyphs
                if (glyphs.isEmpty()) return@paint
                val positions = line.positions
                val shift = (restAdvance - line.width) / 2f
                val placed = Array(glyphs.size) { gi ->
                    Point(
                        shift + positions[gi * 2] + gi * letterSpacingPx,
                        baselineLocal + positions[gi * 2 + 1],
                    )
                }
                val blob = TextBlob.makeFromPos(glyphs, placed, font) ?: return@paint
                PieceGlyphRuns.drawBlob(canvas, blob, argb, stroke)
                blob.close()
            }
        }
    }

    /**
     * Per-character paint for a scrambling piece: locked characters draw their own glyph at their
     * resting cell, the trailing [GlyphScramble.scrambledCount] draw a substitute centred in theirs,
     * and the trailing [GlyphScramble.fontSwappedCount] draw in a substitute family resolved through
     * [swapFace] (falling back to the piece's own face for an unknown family or a missing glyph).
     * Returns `null` (normal paint) when nothing is substituted and nothing moves, or when the piece
     * holds characters that cannot be drawn one by one (surrogate pairs or combining marks).
     */
    private fun prepareScramble(
        piece: AdmittedPiece,
        raw: String,
        scramble: GlyphScramble,
        ownFace: StyledFace,
        sizePx: Float,
        raster: Rasterization,
        argb: Int,
        baselineLocal: Float,
        moved: Boolean,
        swapFace: (String) -> StyledFace?,
    ): PieceGlyphRuns? {
        val typeface = ownFace.typeface
        if (raw.any { it.isSurrogate() || it.isCombiningMark() }) return null
        val candidates = raw.indices.filter { !raw[it].isWhitespace() }
        val scrambled = scramble.scrambledCount(candidates.size)
        val swapped = scramble.fontSwappedCount(candidates.size)
        if (scrambled == 0 && swapped == 0 && !moved) return null
        val firstScrambled = if (scrambled == 0) Int.MAX_VALUE else candidates[candidates.size - scrambled]
        val firstSwapped = if (swapped == 0) Int.MAX_VALUE else candidates[candidates.size - swapped]
        // Resolved once per frame: a handful of families, each looked up by name.
        val swapFaces = if (swapped == 0) emptyList() else scramble.fonts.map(swapFace)
        val cells = GlyphMetricsCache.cells(piece.layout)
        val alpha = (argb ushr 24) and 0xFF
        val dimArgb = (((alpha * scramble.dim.coerceIn(0f, 1f)) + 0.5f).toInt().coerceIn(0, 255) shl 24) or (argb and 0xFFFFFF)
        val substitutes = ScrambleGlyphs.cached(typeface, scramble.characters)
            ?: SkiaFont(typeface, sizePx).use { font ->
                configure(font, raster)
                ScrambleGlyphs.available(font, typeface, scramble.characters)
            }

        // Face 0 is the piece's own; swapped families follow, each once.
        val faces = ArrayList<StyledFace>(1 + swapFaces.size)
        faces += ownFace
        val swapIndex = IntArray(swapFaces.size) { k ->
            val face = swapFaces[k]
            when {
                face == null || face.typeface === typeface -> 0
                else -> faces.indexOfFirst { it.typeface === face.typeface }.takeIf { it >= 0 } ?: faces.size.also { faces += face }
            }
        }
        val placed = ScrambleGlyphPlacement.Builder(faces, raster, raw.length)
        for (i in raw.indices) {
            val c = raw[i]
            if (c.isWhitespace()) continue
            val cell = cells[i]
            val isScrambled = i >= firstScrambled && substitutes.isNotEmpty()
            val swapFace = if (i >= firstSwapped) swapIndex.getOrNull(scramble.fontIndex(i)) ?: 0 else 0
            var glyph = if (isScrambled) {
                substitutes.pickFitting(cell.width / sizePx) { scramble.substituteIndex(i, it) }
            } else {
                faces[swapFace].typeface.getUTF32Glyph(c.code)
            }
            var glyphFace = swapFace
            if (swapFace != 0 && glyph.toInt() == 0) {
                glyph = typeface.getUTF32Glyph(c.code)
                glyphFace = 0
            } else if (swapFace != 0 && isScrambled) {
                // Substitute ids come from the piece's own face.
                glyphFace = 0
            }
            val isSubstituted = isScrambled || glyphFace != 0
            var baselineY = baselineLocal
            var glyphSize = sizePx
            if (glyphFace != 0) {
                // Families differ in proportions and in where they sit on the baseline: match the
                // swapped glyph's ink height and ink bottom to the piece's own glyph for the same
                // character.
                val own = GlyphMetricsCache.metrics(typeface, sizePx, raster, typeface.getUTF32Glyph(c.code))
                val swappedInk = GlyphMetricsCache.metrics(faces[glyphFace].typeface, sizePx, raster, glyph)
                val ownHeight = own[3] - own[1]
                val swappedHeight = swappedInk[3] - swappedInk[1]
                if (ownHeight > 0f && swappedHeight > 0f) {
                    val scale = quantizeScale((ownHeight / swappedHeight).coerceIn(MIN_SWAP_SCALE, MAX_SWAP_SCALE))
                    glyphSize = sizePx * scale
                    baselineY += own[3] - swappedInk[3] * scale
                }
            }
            val advance = GlyphMetricsCache.metrics(faces[glyphFace].typeface, glyphSize, raster, glyph)[4]
            // A substitute wider than the cell it replaces (W, M, @ in place of an i, or a wider
            // family) is condensed to fit, so neighbours never overlap. Rounded down to a few
            // steps: each distinct scale is its own glyph cache entry, and a per-cell scale would
            // churn that cache every frame.
            val squeeze = if (isSubstituted && advance > cell.width && cell.width > 0f) {
                (floor(cell.width / advance * SCALE_STEPS) / SCALE_STEPS).coerceAtLeast(1f / SCALE_STEPS)
            } else {
                1f
            }
            // Locked glyphs sit where the paragraph put them unless an axis changed their advance;
            // substitutes and varied glyphs centre in the resting cell.
            val x = if (!isSubstituted && !moved) cell.left else cell.left + (cell.width - advance * squeeze) / 2f
            placed.add(glyphFace, glyph, glyphSize, squeeze, x, baselineY, if (isScrambled) dimArgb else argb)
        }
        return placed.build()
    }

    /** Bounds on how far a swapped family's glyph is scaled to match the piece's own ink height. */
    private const val MIN_SWAP_SCALE: Float = 0.6f
    private const val MAX_SWAP_SCALE: Float = 1.8f

    /**
     * Steps per unit for the scales a scramble draws substitutes at. Skia caches rasterised glyphs
     * per font size and horizontal scale, so continuous per-cell scales on a busy slide overflow that
     * cache and re-rasterise glyphs every frame; a sixteenth is below what the eye can tell apart.
     */
    private const val SCALE_STEPS: Float = 16f

    private fun quantizeScale(scale: Float): Float = round(scale * SCALE_STEPS) / SCALE_STEPS

    private fun Char.isCombiningMark(): Boolean = when (Character.getType(this).toByte()) {
        Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
        else -> false
    }

    /** Skia font settings matching what Compose applies to the piece's paragraph. */
    internal class Rasterization(
        val edging: FontEdging,
        val hinting: FontHinting,
        val subpixel: Boolean,
        val forceAutoHinting: Boolean,
    )

    @OptIn(ExperimentalTextApi::class)
    internal fun rasterization(style: TextStyle): Rasterization {
        val resolved = style.platformStyle?.paragraphStyle?.fontRasterizationSettings
            ?: FontRasterizationSettings.PlatformDefault
        return Rasterization(
            edging = when (resolved.smoothing) {
                FontSmoothing.None -> FontEdging.ALIAS
                FontSmoothing.AntiAlias -> FontEdging.ANTI_ALIAS
                FontSmoothing.SubpixelAntiAlias -> FontEdging.SUBPIXEL_ANTI_ALIAS
            },
            hinting = when (resolved.hinting) {
                ComposeFontHinting.None -> FontHinting.NONE
                ComposeFontHinting.Slight -> FontHinting.SLIGHT
                ComposeFontHinting.Normal -> FontHinting.NORMAL
                ComposeFontHinting.Full -> FontHinting.FULL
            },
            subpixel = resolved.subpixelPositioning,
            forceAutoHinting = resolved.autoHintingForced,
        )
    }

    internal fun configure(font: SkiaFont, raster: Rasterization) {
        font.isSubpixel = raster.subpixel
        font.hinting = raster.hinting
        font.edging = raster.edging
        font.isAutoHintingForced = raster.forceAutoHinting
    }
}

/**
 * Substitute glyph sets filtered to the glyphs a typeface actually has, so a scramble never draws
 * a missing-glyph box. Bounded: one entry per (typeface, character set) in use.
 */
internal object ScrambleGlyphs {
    private const val CAPACITY = 64
    private const val ONE_TO_ONE_CAPACITY = 8192

    /**
     * Glyph ids of the usable substitutes, with the characters they came from and their ink widths
     * in em (sorted narrowest first, so a cell can pick among the glyphs whose ink suits it).
     */
    class GlyphSet(val glyphs: ShortArray, val asString: String, val inkEm: FloatArray) {
        val size: Int get() = glyphs.size
        fun isNotEmpty(): Boolean = glyphs.isNotEmpty()
        operator fun get(index: Int): Short = glyphs[index]

        /**
         * A substitute for a cell [cellEm] wide: [pick] chooses among the glyphs whose ink is
         * between [MIN_FIT] and [MAX_FIT] times the cell's width, widened towards the closest widths
         * until there are at least [MIN_CHOICES], so a W never stands in for an i and an M cell
         * does not flicker through slivers such as `:` or `|`.
         */
        fun pickFitting(cellEm: Float, pick: (count: Int) -> Int): Short {
            val n = glyphs.size
            var lo = 0
            while (lo < n && inkEm[lo] < cellEm * MIN_FIT) lo++
            var hi = lo
            while (hi < n && inkEm[hi] <= cellEm * MAX_FIT) hi++
            val want = minOf(MIN_CHOICES, n)
            while (hi - lo < want) {
                // Grow towards whichever neighbour is closer to the cell's width.
                val below = if (lo > 0) cellEm - inkEm[lo - 1] else Float.MAX_VALUE
                val above = if (hi < n) inkEm[hi] - cellEm else Float.MAX_VALUE
                if (below <= above) lo-- else hi++
            }
            return glyphs[lo + pick(hi - lo).coerceIn(0, hi - lo - 1)]
        }

        private companion object {
            const val MIN_FIT = 0.45f
            const val MAX_FIT = 1.05f
            const val MIN_CHOICES = 6
        }
    }

    private val lock = Any()
    private val cache = object : LinkedHashMap<Pair<Int, String>, GlyphSet>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<Int, String>, GlyphSet>?): Boolean = size > CAPACITY
    }

    // One entry per distinct multi-character piece drawn, and every piece of a build is drawn each
    // frame, so this must hold a whole busy slide: an LRU smaller than the piece count misses on
    // every lookup and reshapes every piece every frame.
    private val oneToOne = object : LinkedHashMap<String, Boolean>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > ONE_TO_ONE_CAPACITY
    }

    /**
     * True when shaping [text] in [typeface] yields exactly one glyph per character, each the
     * character's nominal glyph, so drawing characters one by one reproduces the shaped run.
     */
    fun shapesOneToOne(
        text: String,
        typeface: SkiaTypeface,
        sizePx: Float,
        featureSettings: String?,
        options: ShapingOptions,
    ): Boolean {
        if (text.length <= 1) return true
        val key = "${typeface.uniqueId}|${featureSettings.orEmpty()}|$text"
        synchronized(lock) { oneToOne[key]?.let { return it } }
        val result = SkiaFont(typeface, sizePx).use { font ->
            val nominal = font.getStringGlyphs(text)
            SingleFaceShaper.shape(text, font, options).glyphs.contentEquals(nominal)
        }
        synchronized(lock) { oneToOne[key] = result }
        return result
    }

    private val featureVariations = object : LinkedHashMap<Int, Boolean>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Boolean>?): Boolean = size > CAPACITY
    }

    /**
     * True when [typeface]'s GSUB table carries FeatureVariations (GSUB 1.1 with a non-zero
     * `featureVariationsOffset`), so the glyphs shaping picks can depend on axis coordinates. An
     * unreadable table counts as true, which keeps the always-correct per-frame shaping.
     */
    fun hasFeatureVariations(typeface: SkiaTypeface): Boolean {
        synchronized(lock) { featureVariations[typeface.uniqueId]?.let { return it } }
        val result = try {
            val table = typeface.getTableData("GSUB")
            if (table == null) {
                false
            } else {
                val bytes = table.use { it.bytes }
                fun u16(at: Int) = ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)
                when {
                    bytes.size < 10 -> true
                    u16(2) < 1 -> false
                    bytes.size < 14 -> true
                    else -> (0 until 4).any { bytes[10 + it].toInt() != 0 }
                }
            }
        } catch (_: Throwable) {
            true
        }
        synchronized(lock) { featureVariations[typeface.uniqueId] = result }
        return result
    }

    private val singleGlyphs = object : LinkedHashMap<String, Short>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Short>?): Boolean = size > ONE_TO_ONE_CAPACITY
    }
    private const val NOT_SINGLE: Short = -1

    /**
     * The one glyph shaping [text] in [typeface] with [options] produces (honouring stylistic sets
     * and other single substitutions), or `null` when it shapes to more or fewer glyphs. Cached per
     * face, features and text, since every piece of a per-character build asks every frame.
     */
    fun shapedSingleGlyph(
        text: String,
        typeface: SkiaTypeface,
        sizePx: Float,
        featureSettings: String?,
        options: ShapingOptions,
    ): Short? {
        val key = "${typeface.uniqueId}|${featureSettings.orEmpty()}|$text"
        synchronized(lock) { singleGlyphs[key]?.let { return it.takeIf { g -> g != NOT_SINGLE } } }
        val glyph = SkiaFont(typeface, sizePx).use { font -> SingleFaceShaper.shape(text, font, options).glyphs.singleOrNull() }
        synchronized(lock) { singleGlyphs[key] = glyph ?: NOT_SINGLE }
        return glyph
    }

    /** The substitutes [available] found earlier for [typeface] and [characters], if any. */
    fun cached(typeface: SkiaTypeface, characters: String): GlyphSet? =
        synchronized(lock) { cache[typeface.uniqueId to characters] }

    fun available(font: SkiaFont, typeface: SkiaTypeface, characters: String): GlyphSet {
        val key = typeface.uniqueId to characters
        synchronized(lock) { cache[key]?.let { return it } }
        val found = ArrayList<Pair<Char, Short>>(characters.length)
        for (c in characters) {
            if (c.isSurrogate()) continue
            val g = font.getUTF32Glyph(c.code)
            if (g.toInt() == 0) continue
            found += c to g
        }
        val size = font.size.takeIf { it > 0f } ?: 1f
        val bounds = font.getBounds(ShortArray(found.size) { found[it].second })
        val widths = FloatArray(found.size) { bounds[it].width }
        // Stable sort keeps the character set's order among equally wide glyphs.
        val order = found.indices.sortedBy { widths[it] }
        val set = GlyphSet(
            glyphs = ShortArray(order.size) { found[order[it]].second },
            asString = order.joinToString("") { found[it].first.toString() },
            inkEm = FloatArray(order.size) { widths[order[it]] / size },
        )
        synchronized(lock) { cache[key] = set }
        return set
    }
}
