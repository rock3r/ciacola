package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.TextLayoutResult
import dev.sebastiano.ciacola.effects.v2.EffectClip
import dev.sebastiano.ciacola.effects.v2.GlyphPaint
import dev.sebastiano.ciacola.effects.v2.LayerState
import dev.sebastiano.ciacola.effects.v2.skiaMatrix
import org.jetbrains.skia.BlendMode as SkiaBlendMode
import org.jetbrains.skia.Canvas as SkiaCanvas
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.ColorMatrix
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint as SkiaPaint
import org.jetbrains.skia.Rect as SkiaRect

/** Draws one piece on its own, exactly as the per-piece path does. [allowTint] is false once the cached tint was tried. */
internal fun interface SinglePieceDrawer {
    fun draw(
        layout: TextLayoutResult,
        originX: Float,
        originY: Float,
        state: LayerState,
        inkBounds: SkiaRect?,
        override: PieceGlyphRuns?,
        allowTint: Boolean,
    )
}

/**
 * A piece's own transform: its translation, scale and rotation around its pivot, or its 3D
 * placement. [PieceLayerBatch] only takes pieces that just move ([isTranslationOnly]), for which
 * this is the single `translate` the batch also makes.
 */
internal object PieceTransform {

    fun apply(native: SkiaCanvas, state: LayerState, originX: Float, originY: Float, pieceW: Float, pieceH: Float) {
        val pivotX = pieceW * state.transformOrigin.pivotFractionX
        val pivotY = pieceH * state.transformOrigin.pivotFractionY
        val perspective = state.perspective
        if (perspective != null) {
            // In-plane rotation and scale first, then the 3D placement, which also carries the
            // translation so it shrinks with depth like the piece does.
            native.translate(originX + pivotX, originY + pivotY)
            native.concat(perspective.skiaMatrix(state.translationX, state.translationY))
            if (state.rotationZ != 0f) native.rotate(state.rotationZ)
            if (state.scaleX != 1f || state.scaleY != 1f) native.scale(state.scaleX, state.scaleY)
            native.translate(-pivotX, -pivotY)
        } else {
            native.translate(originX + state.translationX, originY + state.translationY)
            if (state.scaleX != 1f || state.scaleY != 1f || state.rotationZ != 0f) {
                native.translate(pivotX, pivotY)
                if (state.rotationZ != 0f) native.rotate(state.rotationZ)
                if (state.scaleX != 1f || state.scaleY != 1f) native.scale(state.scaleX, state.scaleY)
                native.translate(-pivotX, -pivotY)
            }
        }
    }

    /** True when the piece only moves: no scale, rotation or 3D placement. */
    fun isTranslationOnly(state: LayerState): Boolean =
        state.perspective == null && state.scaleX == 1f && state.scaleY == 1f && state.rotationZ == 0f
}

/**
 * Shares one offscreen layer between consecutive text pieces that would each open the same layer.
 *
 * On a tile-based GPU (Metal) every layer is its own render pass, so a busy slide whose 300 words
 * all fade or glow at once spends most of its frame switching render targets. Pieces whose layers
 * are identical (same opacity, colour matrix and glyph paint) and whose ink does not overlap draw
 * into one layer instead, which gives the same pixels:
 * - opacity and colour matrices work pixel by pixel, so on disjoint ink one layer equals many;
 * - the aurora and outline-fill layers recolour or fill only where a piece has ink, and the aurora
 *   is one field across the text, so its pieces also share their translation.
 *
 * Only pieces that just move share a layer. Under a scale or rotation a glyph's sub-pixel position
 * can round differently in a layer with another origin, and under perspective the GPU resamples a
 * piece's own layer; either would change pixels. The liquid ripple is evaluated in device space
 * with each piece's own origin, so one filter cannot stand in for several. A clip, a blur, a
 * ripple or unverified ink bounds also keep the piece on its own layer. A batch of one draws
 * exactly as before.
 */
internal class PieceLayerBatch {

    private var canvas: Canvas? = null
    private var drawer: SinglePieceDrawer? = null

    private var count = 0
    private var layouts = arrayOfNulls<TextLayoutResult>(INITIAL)
    private var states = arrayOfNulls<LayerState>(INITIAL)
    private var inks = arrayOfNulls<SkiaRect>(INITIAL)
    private var callerInks = arrayOfNulls<SkiaRect>(INITIAL)
    private var overrides = arrayOfNulls<PieceGlyphRuns>(INITIAL)
    private var origins = FloatArray(INITIAL * 2)
    private var tinted = BooleanArray(INITIAL)

    /** Text-space ink rects of the members, 4 floats each, for the overlap test and the aurora. */
    private var inkRects = FloatArray(INITIAL * 4)
    private val scratch = FloatArray(4)

    // The batch's shared layer settings, from its first member.
    private var outerLayer = false
    private var alphaByte = 0
    private var colorMatrix: FloatArray? = null
    private var glyph: GlyphPaint? = null
    private var sharedTx = 0f
    private var sharedTy = 0f

    // Unions in text space: the outer layer and the glyph-paint layer.
    private val layerUnion = FloatArray(4)
    private val glyphUnion = FloatArray(4)

    private val layerPaint = SkiaPaint()
    private val innerPaint = SkiaPaint()

    /** Starts a frame on [canvas]; [drawer] draws pieces that cannot share a layer. */
    fun begin(canvas: Canvas, drawer: SinglePieceDrawer) {
        this.canvas = canvas
        this.drawer = drawer
        clear()
    }

    /**
     * Draws or queues one piece. [inkBounds] is what the per-piece path bounds its layer with;
     * glyph runs that replace the piece's paint ([override]) share a layer only when they know
     * their own ink ([BoundedGlyphRuns]). Call [end] after the last piece.
     */
    fun draw(
        layout: TextLayoutResult,
        originX: Float,
        originY: Float,
        state: LayerState,
        inkBounds: SkiaRect?,
        override: PieceGlyphRuns?,
    ) {
        val alpha = state.alpha.coerceIn(0f, 1f)
        // Nothing to draw: leave the batch open.
        if (alpha <= 0.0005f) return
        val batchInk = if (override == null) inkBounds else (override as? BoundedGlyphRuns)?.inkBounds
        if (!enabled || batchInk == null || !batchable(state)) {
            flush()
            drawer!!.draw(layout, originX, originY, state, inkBounds, override, true)
            return
        }
        // A stroke reaches half its width (and a pixel of antialiasing) past the glyph outlines,
        // beyond what the bounds' safety halo already covers.
        val strokeWidth = (state.glyphPaint as? GlyphPaint.Outline)?.strokeWidthPx ?: 0f
        val strokeExtra = (strokeWidth / 2f + 1f - PieceInkBounds.SAFETY_HALO_PX).coerceAtLeast(0f)
        val dx = originX + state.translationX
        val dy = originY + state.translationY
        scratch[0] = batchInk.left - strokeExtra + dx
        scratch[1] = batchInk.top - strokeExtra + dy
        scratch[2] = batchInk.right + strokeExtra + dx
        scratch[3] = batchInk.bottom + strokeExtra + dy
        if (count > 0 && (!compatible(state) || overlapsMembers())) flush()

        var tintTried = false
        if (isTintCandidate(state, override)) {
            // The cached tint raster draws without a layer: try it as the per-piece path would. It
            // draws now, ahead of the queued pieces, which is safe because their ink is disjoint.
            tintTried = true
            val c = canvas!!
            val native = c.nativeCanvas
            native.save()
            val drawn = try {
                native.translate(dx, dy)
                PieceTint.draw(c, layout, batchInk, state.colorMatrix!!, alpha, layerPaint)
            } finally {
                native.restore()
            }
            if (drawn) return
        }
        if (count == 0) startBatch(state)
        add(layout, originX, originY, state, batchInk, inkBounds, override, tintTried)
    }

    /** Draws whatever is queued. */
    fun end() {
        flush()
        canvas = null
        drawer = null
    }

    private fun batchable(state: LayerState): Boolean {
        if (!PieceTransform.isTranslationOnly(state)) return false
        if (state.clip != EffectClip.None || state.blurRadiusPx > 0.05f || state.distortion != null) return false
        val matrix = state.colorMatrix
        // A matrix that lifts transparent pixels would paint the gaps between pieces.
        if (matrix != null && (matrix.size != 20 || matrix[19] != 0f)) return false
        return needsOuterLayer(state) || innerGlyphLayer(state.glyphPaint)
    }

    private fun needsOuterLayer(state: LayerState): Boolean = state.alpha < 0.999f || state.colorMatrix != null

    private fun innerGlyphLayer(glyph: GlyphPaint?): Boolean = when (glyph) {
        is GlyphPaint.Aurora -> true
        is GlyphPaint.Outline -> glyph.fillAlpha > 0.002f && glyph.fillAlpha < 0.999f
        null -> false
    }

    private fun isTintCandidate(state: LayerState, override: PieceGlyphRuns?): Boolean =
        state.colorMatrix != null && override == null && state.glyphPaint == null

    private fun alphaByteOf(state: LayerState): Int =
        (state.alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)

    private fun startBatch(state: LayerState) {
        outerLayer = needsOuterLayer(state)
        alphaByte = alphaByteOf(state)
        colorMatrix = state.colorMatrix
        glyph = state.glyphPaint
        sharedTx = state.translationX
        sharedTy = state.translationY
        resetUnion(layerUnion)
        resetUnion(glyphUnion)
    }

    private fun compatible(state: LayerState): Boolean {
        if (needsOuterLayer(state) != outerLayer) return false
        if (outerLayer && alphaByteOf(state) != alphaByte) return false
        if (!(state.colorMatrix contentEquals colorMatrix)) return false
        if (state.glyphPaint != glyph) return false
        // The aurora is one field across the text, seen from each piece's resting origin.
        if (glyph is GlyphPaint.Aurora && (state.translationX != sharedTx || state.translationY != sharedTy)) return false
        return true
    }

    private fun overlapsMembers(): Boolean {
        val l = scratch[0]
        val t = scratch[1]
        val r = scratch[2]
        val b = scratch[3]
        for (i in 0 until count) {
            val o = i * 4
            if (l < inkRects[o + 2] && inkRects[o] < r && t < inkRects[o + 3] && inkRects[o + 1] < b) return true
        }
        return false
    }

    private fun add(
        layout: TextLayoutResult,
        originX: Float,
        originY: Float,
        state: LayerState,
        ink: SkiaRect,
        callerInk: SkiaRect?,
        override: PieceGlyphRuns?,
        tintTried: Boolean,
    ) {
        ensureCapacity(count + 1)
        val i = count
        layouts[i] = layout
        states[i] = state
        inks[i] = ink
        callerInks[i] = callerInk
        overrides[i] = override
        origins[i * 2] = originX
        origins[i * 2 + 1] = originY
        tinted[i] = tintTried
        System.arraycopy(scratch, 0, inkRects, i * 4, 4)
        val dx = originX + state.translationX
        val dy = originY + state.translationY
        // The bounds the per-piece path gives its outer layer (ink, widened by a stroke).
        val strokeWidth = (state.glyphPaint as? GlyphPaint.Outline)?.strokeWidthPx ?: 0f
        val layer = PieceInkBounds.expandForBlur(ink, strokeWidth) ?: ink
        unionInto(layerUnion, layer.left + dx, layer.top + dy, layer.right + dx, layer.bottom + dy)
        // The aurora and outline-fill layers are bounded by the ink alone.
        unionInto(glyphUnion, ink.left + dx, ink.top + dy, ink.right + dx, ink.bottom + dy)
        count++
    }

    private fun flush() {
        val n = count
        if (n == 0) return
        if (n == 1) {
            drawer!!.draw(layouts[0]!!, origins[0], origins[1], states[0]!!, callerInks[0], overrides[0], !tinted[0])
        } else {
            drawBatch(n)
            batchedPiecesForTests += n
        }
        clear()
    }

    private fun drawBatch(n: Int) {
        val c = canvas!!
        val native = c.nativeCanvas
        var filter: ImageFilter? = null
        if (outerLayer) {
            layerPaint.reset()
            layerPaint.color = alphaByte shl 24
            filter = colorMatrix?.let { matrix ->
                val cf = ColorFilter.makeMatrix(ColorMatrix(matrix))
                try {
                    ImageFilter.makeColorFilter(cf, null, null)
                } finally {
                    cf.close()
                }
            }
            layerPaint.imageFilter = filter
            native.saveLayer(rectOf(layerUnion), layerPaint)
        }
        try {
            when (val g = glyph) {
                is GlyphPaint.Aurora -> drawAurora(c, native, n, g)
                is GlyphPaint.Outline -> drawOutline(c, native, n, g)
                null -> for (i in 0 until n) drawMember(c, native, i, null)
            }
        } finally {
            if (outerLayer) {
                native.restore()
                layerPaint.imageFilter = null
                filter?.close()
            }
        }
    }

    private fun drawMember(c: Canvas, native: SkiaCanvas, i: Int, glyph: GlyphPaint?) {
        val layout = layouts[i]!!
        val state = states[i]!!
        val ox = origins[i * 2]
        val oy = origins[i * 2 + 1]
        native.save()
        try {
            native.translate(ox + state.translationX, oy + state.translationY)
            TextGlyphPainter.paint(c, layout, glyph, ox, oy, inks[i], overrides[i])
        } finally {
            native.restore()
        }
    }

    private fun drawAurora(c: Canvas, native: SkiaCanvas, n: Int, g: GlyphPaint.Aurora) {
        // One field across the text: seen from the text's origin, less the shared translation.
        val shader = AuroraShader.make(g, -sharedTx, -sharedTy)
        if (shader == null) {
            for (i in 0 until n) drawMember(c, native, i, null)
            return
        }
        native.saveLayer(rectOf(glyphUnion), null)
        try {
            for (i in 0 until n) drawMember(c, native, i, null)
            innerPaint.reset()
            innerPaint.shader = shader
            // Source-atop keeps the glyph coverage and moves its colour `mix` of the way to the light.
            innerPaint.blendMode = SkiaBlendMode.SRC_ATOP
            innerPaint.alpha = (g.mix.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
            // Each piece's own box, as the per-piece path shades it: the gaps hold no ink.
            for (i in 0 until n) {
                val o = i * 4
                native.drawRect(SkiaRect.makeLTRB(inkRects[o], inkRects[o + 1], inkRects[o + 2], inkRects[o + 3]), innerPaint)
            }
            innerPaint.shader = null
        } finally {
            native.restore()
            shader.close()
        }
    }

    private fun drawOutline(c: Canvas, native: SkiaCanvas, n: Int, g: GlyphPaint.Outline) {
        val fill = g.fillAlpha.coerceIn(0f, 1f)
        if (fill <= 0.002f || fill >= 0.999f) {
            // No fill layer of its own: each piece fills and strokes as usual.
            for (i in 0 until n) drawMember(c, native, i, g)
            return
        }
        innerPaint.reset()
        innerPaint.color = ((fill * 255f + 0.5f).toInt().coerceIn(0, 255)) shl 24
        native.saveLayer(rectOf(glyphUnion), innerPaint)
        try {
            for (i in 0 until n) drawMember(c, native, i, null)
        } finally {
            native.restore()
        }
        // Then the strokes alone, over the fills: the pieces' ink is disjoint, so the order across
        // pieces does not matter.
        val strokes = g.copy(fillAlpha = 0f)
        for (i in 0 until n) drawMember(c, native, i, strokes)
    }

    private fun clear() {
        for (i in 0 until count) {
            layouts[i] = null
            states[i] = null
            inks[i] = null
            callerInks[i] = null
            overrides[i] = null
        }
        count = 0
        colorMatrix = null
        glyph = null
    }

    private fun ensureCapacity(size: Int) {
        if (size <= layouts.size) return
        val cap = maxOf(size, layouts.size * 2)
        layouts = layouts.copyOf(cap)
        states = states.copyOf(cap)
        inks = inks.copyOf(cap)
        callerInks = callerInks.copyOf(cap)
        overrides = overrides.copyOf(cap)
        origins = origins.copyOf(cap * 2)
        tinted = tinted.copyOf(cap)
        inkRects = inkRects.copyOf(cap * 4)
    }

    private fun resetUnion(u: FloatArray) {
        u[0] = Float.POSITIVE_INFINITY
        u[1] = Float.POSITIVE_INFINITY
        u[2] = Float.NEGATIVE_INFINITY
        u[3] = Float.NEGATIVE_INFINITY
    }

    private fun unionInto(u: FloatArray, l: Float, t: Float, r: Float, b: Float) {
        if (l < u[0]) u[0] = l
        if (t < u[1]) u[1] = t
        if (r > u[2]) u[2] = r
        if (b > u[3]) u[3] = b
    }

    private fun rectOf(u: FloatArray): SkiaRect = SkiaRect.makeLTRB(u[0], u[1], u[2], u[3])

    companion object {
        private const val INITIAL = 64

        /** Turns batching off, so tests can compare against one layer per piece. */
        @Volatile
        internal var enabled: Boolean = true

        /** Pieces drawn in shared layers so far (tests check that batching happened). */
        @Volatile
        internal var batchedPiecesForTests: Int = 0

        private val local = ThreadLocal.withInitial { PieceLayerBatch() }

        /** This thread's batch; frames draw one at a time per thread. */
        fun get(): PieceLayerBatch = local.get()
    }
}
