package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.TextLayoutResult
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint as SkiaPaint
import org.jetbrains.skia.Rect as SkiaRect
import org.jetbrains.skia.Surface as SkiaSurface

/**
 * Brings the ink weight of a size-change move's vector frames closer to the text at rest (#56).
 *
 * The text at rest is drawn from glyph masks. Skia corrects mask coverage for the text luminance,
 * and on macOS CoreText also emboldens the masks a little. The vector frames fill glyph outlines,
 * which get neither, so light text looked 8-24% lighter than at rest and thinned at the hand-off.
 *
 * The outlines stay paths, so the motion is unchanged. At plan time [VectorCoverageRemap] compares
 * the coverage of the outlines with the coverage of the text at rest at both endpoints, and builds
 * a lookup table that moves the first part of the way towards the second. While drawing, the
 * vector frames go into a layer whose colour filter applies that table to their alpha.
 */
internal object VectorGlyphCoverage {
    /** Turns the coverage remap off, so tests and benchmarks can compare against plain outlines. */
    @Volatile
    internal var enabled: Boolean = true

    /** Steps between the endpoint tables; a sixteenth of the way is below what the eye can tell apart. */
    internal const val STEPS: Int = 16

    /** Fewer ink pixels than this give a table too noisy to trust. */
    private const val MIN_INK_PIXELS: Int = 64

    /**
     * How far the tables go from plain outline coverage towards the text at rest. A full match
     * (1.0) closes the ink gap, but it lifts faint edge pixels over half coverage. Where that
     * happens depends on the sub-pixel phase, so moving edges wobble. On Metal the measured edge
     * trajectory gets worse than plain outlines from about 0.3 and passes 0.5 px from about 0.4.
     * At 0.2 the edges stay as steady as plain outlines, and about a fifth of the gap closes.
     */
    private const val STRENGTH: Float = 0.2f

    /** Half-width, in coverage levels, of the averaging window over the table. */
    private const val SMOOTH_LEVELS: Int = 16

    /** Moves [table] part of the way from identity towards the matched coverage. */
    fun weaken(table: ByteArray): ByteArray = ByteArray(256) { v ->
        val matched = table[v].toInt() and 0xFF
        (v + (matched - v) * STRENGTH).roundToInt().coerceIn(0, 255).toByte()
    }

    /**
     * Whether the coverage remap may sample and draw [runs]. Runs must be in an opaque colour, so
     * that their alpha is pure coverage, and must have no background, which would swamp it. A
     * translucent span would otherwise read as missing coverage and be corrected a second time.
     */
    fun remappable(runs: List<VectorGlyphRun>?): Boolean =
        runs != null && runs.all { (it.argbColor ushr 24) == 0xFF && it.backgroundRect == null }

    /**
     * Whether every run a size-change move draws can take the coverage remap. A move with its own
     * target layout must have target runs too: without them the target draws as a raster mask
     * (a shadow, say), whose coverage is already right.
     */
    fun remappable(asset: SizeMorphAsset): Boolean =
        remappable(asset.fromVectorRuns) &&
            (if (asset.toLargeLayout == null) asset.toVectorRuns == null else remappable(asset.toVectorRuns))

    /** Adds the alpha of every pixel of an RGBA buffer to [histogram] (256 bins). */
    fun addAlphas(rgba: ByteArray, histogram: IntArray) {
        var i = 3
        while (i < rgba.size) {
            histogram[rgba[i].toInt() and 0xFF]++
            i += 4
        }
    }

    /**
     * Maps each outline coverage level to the at-rest coverage of the same rank: the brightest
     * outline pixels take the values of the brightest at-rest pixels, and so on down. Ink the
     * masks add outside the outlines (the macOS emboldening) has no outline pixel to land on, so
     * it is left out. Returns null when either render has too little ink.
     */
    fun matchQuantiles(path: IntArray, rest: IntArray): ByteArray? {
        var pathInk = 0L
        var restInk = 0L
        for (v in 1..255) {
            pathInk += path[v]
            restInk += rest[v]
        }
        if (pathInk < MIN_INK_PIXELS || restInk < MIN_INK_PIXELS) return null
        val mapped = FloatArray(256) { -1f }
        mapped[0] = 0f
        var restLevel = 255
        var restLeft = rest[255].toLong()
        for (v in 255 downTo 1) {
            val count = path[v].toLong()
            if (count == 0L) continue
            var need = count
            var sum = 0.0
            while (need > 0) {
                while (restLevel > 0 && restLeft == 0L) {
                    restLevel--
                    restLeft = if (restLevel > 0) rest[restLevel].toLong() else Long.MAX_VALUE
                }
                // Past the last at-rest ink pixel, the rest of the outline pixels map to clear.
                val take = min(need, restLeft)
                sum += take.toDouble() * restLevel
                need -= take
                restLeft -= take
            }
            mapped[v] = (sum / count).toFloat()
        }
        // Levels no outline pixel used: interpolate between their neighbours (255 maps to 255).
        if (mapped[255] < 0f) mapped[255] = 255f
        var known = 0
        for (v in 1..255) {
            if (mapped[v] < 0f) continue
            for (u in known + 1 until v) mapped[u] = mapped[known] + (mapped[v] - mapped[known]) * (u - known) / (v - known)
            known = v
        }
        // Outline edges at one sub-pixel phase pile up on a few coverage levels, so a per-level
        // table fits that phase too closely. Average each level with its neighbours, weighted by
        // how many outline pixels they hold, so other phases map alike.
        val smooth = FloatArray(256)
        for (v in 1..254) {
            var weight = 0.0
            var sum = 0.0
            for (u in max(1, v - SMOOTH_LEVELS)..min(255, v + SMOOTH_LEVELS)) {
                val w = path[u] + 0.5
                weight += w
                sum += w * mapped[u]
            }
            smooth[v] = (sum / weight).toFloat()
        }
        smooth[255] = mapped[255]
        // Keep the table monotonic, so a brighter outline pixel never ends up darker.
        var floor = 0f
        return ByteArray(256) { v ->
            floor = max(floor, smooth[v])
            floor.roundToInt().coerceIn(0, 255).toByte()
        }
    }
}

/**
 * One size-change move's coverage histograms. The text at rest comes from the calibration's own
 * render of the piece; the outlines are rendered here at the fitted endpoint scale, because the
 * move draws them slightly larger or smaller than nominal to match the at-rest ink box.
 */
internal class CoverageSamples {
    val restFrom = IntArray(256)
    val restTo = IntArray(256)
    private val outlinesFrom = IntArray(256)
    private val outlinesTo = IntArray(256)
    private var fromOk = false
    private var toOk = false

    fun sampleFrom(
        restBox: SubpixelInkBox?,
        runs: List<VectorGlyphRun>?,
        layout: TextLayoutResult,
        baselinePx: Float,
        sx: Float,
        sy: Float,
        fracX: Float,
        fracBaselineY: Float,
    ) {
        fromOk = restBox != null && VectorGlyphCoverage.remappable(runs) &&
            renderOutlines(runs!!, layout, baselinePx, sx, sy, fracX, fracBaselineY, blend = 0f, outlinesFrom)
    }

    fun sampleTo(
        restBox: SubpixelInkBox?,
        runs: List<VectorGlyphRun>?,
        layout: TextLayoutResult,
        baselinePx: Float,
        sx: Float,
        sy: Float,
        fracX: Float,
        fracBaselineY: Float,
    ) {
        toOk = restBox != null && VectorGlyphCoverage.remappable(runs) &&
            renderOutlines(runs!!, layout, baselinePx, sx, sy, fracX, fracBaselineY, blend = 1f, outlinesTo)
    }

    /** Adds each endpoint whose at-rest and outline renders both succeeded to [remap]. */
    fun commitTo(remap: VectorCoverageRemap) {
        if (fromOk) {
            add(restFrom, remap.restAtFrom)
            add(outlinesFrom, remap.outlinesAtFrom)
        }
        if (toOk) {
            add(restTo, remap.restAtTo)
            add(outlinesTo, remap.outlinesAtTo)
        }
    }

    private fun add(from: IntArray, into: IntArray) {
        for (v in 0..255) into[v] += from[v]
    }

    private fun renderOutlines(
        runs: List<VectorGlyphRun>,
        layout: TextLayoutResult,
        baselinePx: Float,
        sx: Float,
        sy: Float,
        fracX: Float,
        fracBaselineY: Float,
        blend: Float,
        histogram: IntArray,
    ): Boolean {
        val pad = 24
        val w = ceil(layout.size.width.coerceAtLeast(1) * sx).toInt() + pad * 2 + 2
        val h = ceil(layout.size.height.coerceAtLeast(1) * sy).toInt() + pad * 2 + 2
        if (w.toLong() * h.toLong() > MAX_SAMPLE_PIXELS) return false
        val surface = SkiaSurface.makeRasterN32Premul(w, h)
        val bmp = Bitmap()
        val paint = SkiaPaint().apply {
            isAntiAlias = true
            color = -1
        }
        return try {
            val native = surface.canvas
            native.clear(0)
            native.translate(pad + fracX, pad + floor(baselinePx * sy) + fracBaselineY)
            native.scale(sx, sy)
            for (run in runs) {
                for (g in run.glyphs) {
                    native.save()
                    native.translate(g.xAt(blend), g.y)
                    native.drawPath(g.path, paint)
                    native.restore()
                }
                run.drawDecoration(native, blend, paint)
            }
            val info = ImageInfo(w, h, ColorType.RGBA_8888, ColorAlphaType.PREMUL)
            if (!bmp.allocPixels(info) || !surface.readPixels(bmp, 0, 0)) return false
            val rgba = bmp.readPixels(info, w * 4, 0, 0) ?: return false
            VectorGlyphCoverage.addAlphas(rgba, histogram)
            true
        } catch (_: Throwable) {
            false
        } finally {
            paint.close()
            bmp.close()
            surface.close()
        }
    }

    companion object {
        /**
         * The outlines are measured in opaque white and the text at rest in its own colour, so
         * only opaque text compares like for like.
         */
        fun sampleable(from: AdmittedPartition, to: AdmittedPartition): Boolean =
            opaque(from.effectiveStyle.color) && opaque(to.effectiveStyle.color)

        private fun opaque(color: Color): Boolean = color.isSpecified && color.alpha >= 0.999f

        private const val MAX_SAMPLE_PIXELS = 4_000_000L
    }
}

/**
 * The coverage tables of one morph plan: one at the `from` endpoint size and one at the `to`
 * endpoint size, pooled over every size-change move in the plan, so that moves animating together
 * share one colour filter and therefore one layer.
 */
class VectorCoverageRemap internal constructor() {
    internal val restAtFrom = IntArray(256)
    internal val outlinesAtFrom = IntArray(256)
    internal val restAtTo = IntArray(256)
    internal val outlinesAtTo = IntArray(256)

    private var fromTable: ByteArray? = null
    private var toTable: ByteArray? = null
    private val filters = arrayOfNulls<ColorFilter>(VectorGlyphCoverage.STEPS + 1)

    /** Builds the tables from the sampled histograms; null when there was too little ink to sample. */
    internal fun finish(): VectorCoverageRemap? {
        val from = VectorGlyphCoverage.matchQuantiles(outlinesAtFrom, restAtFrom)?.let(VectorGlyphCoverage::weaken)
        val to = VectorGlyphCoverage.matchQuantiles(outlinesAtTo, restAtTo)?.let(VectorGlyphCoverage::weaken)
        if (from == null && to == null) return null
        fromTable = from ?: to
        toTable = to ?: from
        return this
    }

    /** The colour filter for eased progress [t], blending the endpoint tables in [VectorGlyphCoverage.STEPS] steps. */
    internal fun filterAt(t: Float): ColorFilter {
        val step = (t.coerceIn(0f, 1f) * VectorGlyphCoverage.STEPS).roundToInt()
        filters[step]?.let { return it }
        val from = fromTable!!
        val to = toTable!!
        val f = step.toFloat() / VectorGlyphCoverage.STEPS
        val alpha = ByteArray(256) { v ->
            val a = (from[v].toInt() and 0xFF) * (1f - f) + (to[v].toInt() and 0xFF) * f
            a.roundToInt().coerceIn(0, 255).toByte()
        }
        // Colour filters work on unpremultiplied colour: only the alpha changes, as coverage would.
        return ColorFilter.makeTableARGB(alpha, null, null, null).also { filters[step] = it }
    }
}

/**
 * Queues consecutive size-change moves that use the same coverage filter and draws them into one
 * filtered layer, as [PieceLayerBatch] does for build pieces. One layer per move would cost a
 * render pass each on a tile-based GPU.
 *
 * The filter maps alpha pixel by pixel, so one layer gives the same pixels as one layer per move
 * wherever their ink does not touch. Where two neighbouring words' ink shares a pixel, the shared
 * layer remaps their joint coverage, as it would for two glyphs of one word.
 */
internal class VectorCoverageBatch {
    private var scope: DrawScope? = null
    private var elapsedMs = 0f
    private var filter: ColorFilter? = null
    private val groups = ArrayList<DrawableGroup>()
    private val union = FloatArray(4)
    private val paint = SkiaPaint()

    // Takes the draw scope rather than a drawing lambda, so a frame allocates nothing here.
    fun begin(scope: DrawScope, elapsedMs: Float) {
        this.scope = scope
        this.elapsedMs = elapsedMs
        groups.clear()
        filter = null
    }

    /** Queues [group] when its vector frames need a coverage layer; returns false when it does not. */
    fun add(group: DrawableGroup): Boolean {
        val asset = group.sizeMorphAsset ?: return false
        val remap = asset.coverageRemap ?: return false
        if (!VectorGlyphCoverage.enabled || !group.sizeChanged || asset.fromVectorRuns == null) return false
        val t = group.easedProgressAt(elapsedMs)
        val f = remap.filterAt(t)
        if (groups.isNotEmpty() && f !== filter) flush()
        if (groups.isEmpty()) {
            filter = f
            union[0] = Float.POSITIVE_INFINITY
            union[1] = Float.POSITIVE_INFINITY
            union[2] = Float.NEGATIVE_INFINITY
            union[3] = Float.NEGATIVE_INFINITY
        }
        unionBounds(asset, t)
        groups += group
        return true
    }

    /** Draws the queued moves in one filtered layer. */
    fun flush() {
        if (groups.isEmpty()) return
        val scope = scope!!
        val native = scope.drawContext.canvas.nativeCanvas
        paint.reset()
        paint.colorFilter = filter
        native.saveLayer(SkiaRect.makeLTRB(union[0], union[1], union[2], union[3]), paint)
        try {
            with(MagicTextV2Drawing) {
                for (i in 0 until groups.size) scope.drawMoveGroup(groups[i], elapsedMs)
            }
        } finally {
            native.restore()
            paint.colorFilter = null
            groups.clear()
            filter = null
        }
    }

    fun end() {
        flush()
        scope = null
    }

    // Where the move draws at progress t (as drawMoveGroup places it), widened by half the
    // large layout's height on every side for italic overhang, decorations and antialiasing.
    private fun unionBounds(asset: SizeMorphAsset, t: Float) {
        val x = asset.fromCalibratedX + (asset.toCalibratedX - asset.fromCalibratedX) * t
        val baselineY = asset.fromCalibratedBaselineY + (asset.toCalibratedBaselineY - asset.fromCalibratedBaselineY) * t
        val sx = (asset.fromScaleX + (asset.toScaleX - asset.fromScaleX) * t).coerceAtLeast(1e-4f)
        val sy = (asset.fromScaleY + (asset.toScaleY - asset.fromScaleY) * t).coerceAtLeast(1e-4f)
        val to = asset.toLargeLayout
        val blend = asset.spacingBlendAt(t, sx)
        val fromWidth = asset.fromSpacing?.widthAt(blend) ?: asset.fromLargeLayout.size.width.toFloat()
        val toWidth = asset.toSpacing?.widthAt(blend) ?: (to?.size?.width ?: 0).toFloat()
        val width = max(fromWidth, toWidth)
        val height = max(asset.fromLargeLayout.size.height, to?.size?.height ?: 0).toFloat()
        val baseline = max(asset.fromLargePaintedBaselinePx, asset.toLargePaintedBaselinePx)
        val pad = height * 0.5f
        val l = x - pad * sx
        val r = x + (width + pad) * sx
        val top = baselineY - (baseline + pad) * sy
        val bottom = baselineY + (height + pad) * sy
        if (l < union[0]) union[0] = l
        if (top < union[1]) union[1] = top
        if (r > union[2]) union[2] = r
        if (bottom > union[3]) union[3] = bottom
    }

    companion object {
        private val local = ThreadLocal.withInitial { VectorCoverageBatch() }

        /** This thread's batch; frames draw one at a time per thread. */
        fun get(): VectorCoverageBatch = local.get()
    }
}
