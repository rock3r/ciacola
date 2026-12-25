package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextLayoutResult
import java.util.Collections
import java.util.WeakHashMap
import org.jetbrains.skia.Font as SkiaFont
import org.jetbrains.skia.Paint as SkiaPaint
import org.jetbrains.skia.Point
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.TextBlob
import org.jetbrains.skia.Typeface as SkiaTypeface

/** Glyph runs that also know where their ink can reach, in piece coordinates. */
internal interface BoundedGlyphRuns : PieceGlyphRuns {
    val inkBounds: SkiaRect
}

/**
 * Glyph metrics and character cells that a scrambling piece reads every frame, cached.
 *
 * A scramble places every character of every animating piece each frame. Asking Skia for a
 * glyph's bounds and advance, and the paragraph for each character's cell, is a native call that
 * allocates; on a 300-word slide that is thousands of calls a frame. The answers depend only on
 * the face, size, rasterisation settings, synthetic style and glyph (or on the piece's layout), so
 * they are cached.
 */
internal object GlyphMetricsCache {
    private const val CAPACITY = 16_384

    private data class Key(val faceId: Int, val sizeBits: Int, val settings: Int, val glyph: Short)

    private val lock = Any()
    private val metrics = object : LinkedHashMap<Key, FloatArray>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, FloatArray>?): Boolean = size > CAPACITY
    }

    // Piece layouts live as long as their plan, so weak keys drop the cells with the plan.
    private val cells: MutableMap<TextLayoutResult, Array<Rect>> = Collections.synchronizedMap(WeakHashMap())

    /**
     * [glyph]'s bounds (left, top, right, bottom) and advance in [typeface] at [sizePx], as a
     * fresh [SkiaFont] configured with [raster] and [synthetic] reports them. Do not modify the array.
     *
     * Ask with [synthetic] for where the ink lands. Ask without it for advances and proportions: the
     * synthetic style must not move or resize a glyph.
     */
    fun metrics(
        typeface: SkiaTypeface,
        sizePx: Float,
        raster: AxisPiecePainter.Rasterization,
        glyph: Short,
        synthetic: SyntheticStyle = SyntheticStyle.None,
    ): FloatArray {
        val key = Key(typeface.uniqueId, sizePx.toRawBits(), rasterBits(raster) or syntheticBits(synthetic), glyph)
        synchronized(lock) { metrics[key]?.let { return it } }
        val value = SkiaFont(typeface, sizePx).use { font ->
            AxisPiecePainter.configure(font, raster)
            synthetic.applyTo(font)
            val glyphs = shortArrayOf(glyph)
            val b = font.getBounds(glyphs)[0]
            floatArrayOf(b.left, b.top, b.right, b.bottom, font.getWidths(glyphs)[0])
        }
        synchronized(lock) { metrics[key] = value }
        return value
    }

    /** The paragraph's box for every character of [layout]. Do not modify the array. */
    fun cells(layout: TextLayoutResult): Array<Rect> =
        cells.getOrPut(layout) { Array(layout.layoutInput.text.length) { layout.getBoundingBox(it) } }

    private fun rasterBits(raster: AxisPiecePainter.Rasterization): Int =
        raster.edging.ordinal or
            (raster.hinting.ordinal shl 4) or
            ((if (raster.subpixel) 1 else 0) shl 8) or
            ((if (raster.forceAutoHinting) 1 else 0) shl 9)

    // The slant has one fixed angle, so a bit is enough to tell it apart.
    private fun syntheticBits(synthetic: SyntheticStyle): Int =
        ((if (synthetic.skewX != 0f) 1 else 0) shl 10) or ((if (synthetic.embolden) 1 else 0) shl 11)
}

/**
 * A face that a scrambling piece draws with, and the [synthetic] style its glyphs need. Each face has
 * its own: a family swapped in can have a real italic where the piece's own family has none.
 */
internal class StyledFace(val typeface: SkiaTypeface, val synthetic: SyntheticStyle)

/**
 * Where a scrambling piece draws each of its glyphs this frame: [faces] index, glyph, font size,
 * horizontal squeeze, position and colour, one entry per drawn character. Drawing replays them,
 * so filling and stroking draw the same glyphs, and [inkBounds] is known before anything draws.
 */
internal class ScrambleGlyphPlacement(
    private val faces: List<StyledFace>,
    private val raster: AxisPiecePainter.Rasterization,
    private val count: Int,
    private val faceIndex: IntArray,
    private val glyphs: ShortArray,
    private val sizes: FloatArray,
    private val squeezes: FloatArray,
    private val xs: FloatArray,
    private val ys: FloatArray,
    private val colors: IntArray,
    override val inkBounds: SkiaRect,
) : BoundedGlyphRuns {

    override fun draw(canvas: org.jetbrains.skia.Canvas, stroke: SkiaPaint?) {
        val fonts = arrayOfNulls<SkiaFont>(faces.size)
        try {
            SkiaPaint().use { paint ->
                paint.isAntiAlias = true
                for (i in 0 until count) {
                    val f = faceIndex[i]
                    val font = fonts[f] ?: SkiaFont(faces[f].typeface, sizes[i]).also {
                        AxisPiecePainter.configure(it, raster)
                        faces[f].synthetic.applyTo(it)
                        fonts[f] = it
                    }
                    font.size = sizes[i]
                    font.scaleX = squeezes[i]
                    val blob = TextBlob.makeFromPos(shortArrayOf(glyphs[i]), arrayOf(Point(xs[i], ys[i])), font)
                    font.scaleX = 1f
                    if (blob == null) continue
                    PieceGlyphRuns.drawBlob(canvas, blob, colors[i], stroke, fill = paint)
                    blob.close()
                }
            }
        } finally {
            for (font in fonts) font?.close()
        }
    }

    /** Collects placements in order; [build] returns `null` when nothing was placed. */
    class Builder(private val faces: List<StyledFace>, private val raster: AxisPiecePainter.Rasterization, capacity: Int) {
        private var count = 0
        private val faceIndex = IntArray(capacity)
        private val glyphs = ShortArray(capacity)
        private val sizes = FloatArray(capacity)
        private val squeezes = FloatArray(capacity)
        private val xs = FloatArray(capacity)
        private val ys = FloatArray(capacity)
        private val colors = IntArray(capacity)
        private var left = Float.POSITIVE_INFINITY
        private var top = Float.POSITIVE_INFINITY
        private var right = Float.NEGATIVE_INFINITY
        private var bottom = Float.NEGATIVE_INFINITY

        fun add(face: Int, glyph: Short, sizePx: Float, squeeze: Float, x: Float, y: Float, argb: Int) {
            faceIndex[count] = face
            glyphs[count] = glyph
            sizes[count] = sizePx
            squeezes[count] = squeeze
            xs[count] = x
            ys[count] = y
            colors[count] = argb
            count++
            val synthetic = faces[face].synthetic
            val m = GlyphMetricsCache.metrics(faces[face].typeface, sizePx, raster, glyph, synthetic)
            // A squeeze scales the outline horizontally about the glyph's origin. Skia slants after it
            // squeezes, and adds the bold at its full width, so neither of them gets narrower.
            if (m[2] > m[0] && m[3] > m[1]) {
                val unsqueezed = 1f - squeeze
                val slantAtTop = synthetic.skewX * m[1]
                val slantAtBottom = synthetic.skewX * m[3]
                val bold = if (synthetic.embolden) sizePx * MAX_EMBOLDEN_EM else 0f
                left = minOf(left, x + m[0] * squeeze + unsqueezed * (minOf(slantAtTop, slantAtBottom) - bold))
                top = minOf(top, y + m[1])
                right = maxOf(right, x + m[2] * squeeze + unsqueezed * (maxOf(slantAtTop, slantAtBottom) + bold))
                bottom = maxOf(bottom, y + m[3])
            }
        }

        fun build(): ScrambleGlyphPlacement {
            // The same safety halo as measured piece bounds: antialiasing, hinting and sub-pixel
            // positioning can put ink a pixel or two past the outline's bounds.
            val halo = PieceInkBounds.SAFETY_HALO_PX
            val bounds = if (left <= right) {
                SkiaRect.makeLTRB(left - halo, top - halo, right + halo, bottom + halo)
            } else {
                SkiaRect.makeLTRB(0f, 0f, 0f, 0f)
            }
            return ScrambleGlyphPlacement(faces, raster, count, faceIndex, glyphs, sizes, squeezes, xs, ys, colors, bounds)
        }

        private companion object {
            /** The most that Skia's synthetic bold widens a glyph, as a share of the font size. */
            const val MAX_EMBOLDEN_EM = 1f / 24f
        }
    }
}
