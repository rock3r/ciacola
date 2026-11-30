package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextPainter
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.ceil
import kotlin.math.floor
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.ColorMatrix
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.Paint as SkiaPaint
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.Surface

/**
 * Colour-matrix pieces (the `tint` channel, brightness) without an offscreen layer per piece.
 *
 * The layer path paints the piece into a fresh transparent layer and filters the whole layer
 * through the matrix as it lands. Here the piece is painted the same way once, into a cached image
 * at the same device scale and sub-pixel offset, and every frame draws that image with the matrix
 * as the draw's colour filter, once the piece's scale and sub-pixel offset have held for two
 * draws in a row (a piece that keeps moving or scaling stays on the layer). The glyphs are rasterised in the piece's own colour exactly as in the
 * layer, so the pixels match it; painting the text in the transformed colour instead would not,
 * because Skia picks the glyph mask gamma from the paint's luminance and the edges would step as
 * the tint sweeps. Drawing an image with a colour filter needs no render pass of its own, which on
 * tile-based GPUs (Metal) is most of the cost of a busy tinted slide.
 */
internal object PieceTint {

    /** Forces the offscreen-layer path, so tests can compare both renderings. */
    @Volatile
    internal var layerOnlyForTests: Boolean = false

    /** Device rasters larger than this keep the layer rather than cache a big image. */
    private const val MAX_CACHED_PIXELS = 1024 * 1024

    private data class Key(
        val scaleX: Float,
        val scaleY: Float,
        val offsetX: Float,
        val offsetY: Float,
        val width: Int,
        val height: Int,
        val context: DirectContext?,
    )

    /** The key last seen for a layout, and its raster once that key held for two draws in a row. */
    private class Entry(val key: Key, val image: Image?)

    // Piece layouts live as long as their plan, so weak keys drop the images with the plan.
    private val cache: MutableMap<TextLayoutResult, Entry> = Collections.synchronizedMap(WeakHashMap())

    /** Rasters painted so far (tests check that a moving piece never rebuilds one per frame). */
    @Volatile
    internal var rastersPaintedForTests: Int = 0

    /**
     * Draws [layout] (at the canvas origin) through [matrix] at [alpha] from a cached raster, and
     * returns `true`; or returns `false`, drawing nothing, when the caller must use the layer: no
     * verified [inkBounds], a canvas that rotates, skews or mirrors, or a raster too big to cache.
     */
    fun draw(canvas: Canvas, layout: TextLayoutResult, inkBounds: SkiaRect?, matrix: FloatArray, alpha: Float, paint: SkiaPaint): Boolean {
        if (layerOnlyForTests || inkBounds == null || matrix.size != 20) return false
        val native = canvas.nativeCanvas
        val m = native.localToDeviceAsMatrix33.mat
        // Scale and translate only: the cached raster is then the same pixels the layer would hold.
        if (m[1] != 0f || m[3] != 0f || m[6] != 0f || m[7] != 0f || m[8] != 1f || !(m[0] > 0f) || !(m[4] > 0f)) return false
        val left = floor(inkBounds.left * m[0] + m[2])
        val top = floor(inkBounds.top * m[4] + m[5])
        val width = (ceil(inkBounds.right * m[0] + m[2]) - left).toInt()
        val height = (ceil(inkBounds.bottom * m[4] + m[5]) - top).toInt()
        if (width <= 0 || height <= 0) return true
        if (width.toLong() * height > MAX_CACHED_PIXELS) return false
        val context = native.recordingContext
        val key = Key(m[0], m[4], m[2] - left, m[5] - top, width, height, context)
        // A piece whose scale or sub-pixel offset keeps changing (fromDarkness scales as it
        // brightens) would need a new raster every frame, which costs more than the layer. Paint
        // one only once the key has held for two draws in a row; until then keep the layer.
        val entry = cache[layout]
        val image = when {
            entry?.key != key -> {
                cache[layout] = Entry(key, null)
                return false
            }
            entry.image != null -> entry.image
            else -> (render(layout, key) ?: return false).also { cache[layout] = Entry(key, it) }
        }

        val filter = ColorFilter.makeMatrix(ColorMatrix(matrix))
        try {
            paint.reset()
            paint.color = ((alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)) shl 24
            paint.colorFilter = filter
            native.save()
            try {
                native.resetMatrix()
                native.drawImage(image, left, top, paint)
            } finally {
                native.restore()
                paint.colorFilter = null
            }
        } finally {
            filter.close()
        }
        return true
    }

    /** The piece painted as the layer path paints it: transparent target, same scale and offset. */
    private fun render(layout: TextLayoutResult, key: Key): Image? {
        val info = ImageInfo.makeN32Premul(key.width, key.height)
        val surface = (if (key.context != null) Surface.makeRenderTarget(key.context, false, info) else null)
            ?: Surface.makeRasterN32Premul(key.width, key.height)
        rastersPaintedForTests++
        return try {
            val c = surface.canvas
            c.clear(0)
            c.setMatrix(Matrix33(key.scaleX, 0f, key.offsetX, 0f, key.scaleY, key.offsetY, 0f, 0f, 1f))
            TextPainter.paint(c.asComposeCanvas(), layout)
            surface.makeImageSnapshot()
        } finally {
            surface.close()
        }
    }

    internal fun clearForTests() = cache.clear()
}
