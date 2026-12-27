package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.MotionChannelNames
import dev.sebastiano.ciacola.effects.v2.EffectClip
import dev.sebastiano.ciacola.effects.v2.GlyphPaint
import dev.sebastiano.ciacola.effects.v2.LayerState
import dev.sebastiano.ciacola.effects.v2.LiquidDistortion
import dev.sebastiano.ciacola.effects.v2.LiquidDistortionFilter
import dev.sebastiano.ciacola.effects.v2.MotionPresets
import dev.sebastiano.ciacola.effects.v2.skiaMatrix
import org.jetbrains.skia.BlendMode as SkiaBlendMode
import org.jetbrains.skia.Canvas as SkiaCanvas
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.ColorMatrix
import org.jetbrains.skia.IRect
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.Paint as SkiaPaint
import org.jetbrains.skia.Rect as SkiaRect
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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

/** This state, turning and scaling around the letters of [piece] where it would use the middle of its box. */
internal fun LayerState.aroundLettersOf(piece: AdmittedPiece): LayerState {
    if (piece.pivotFractionY == 0.5f || transformOrigin != TransformOrigin.Center) return this
    return copy(transformOrigin = TransformOrigin(0.5f, piece.pivotFractionY))
}

/** How far below the middle of its box this piece turns, for [PieceContext.pivotShiftPx]. */
internal val AdmittedPiece.pivotShiftPx: Float get() = (pivotFractionY - 0.5f) * layout.size.height

/** [MotionPresets.trackingRunsInLine] for the pieces of [timings], when [motion] changes their tracking. */
internal fun DrawScope.trackingRunsOf(motion: MotionPresets.ResolvedMotion, timings: List<BuildPieceTiming>, ranks: IntArray): FloatArray? {
    if (MotionChannelNames.TRACKING !in motion.channels) return null
    return MotionPresets.trackingRunsInLine(
        lines = IntArray(timings.size) { timings[it].piece.line },
        ranks = ranks,
        sizes = FloatArray(timings.size) { timings[it].piece.dominantFontSizeSp.sp.toPx() },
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

    /**
     * Writes the text-space box of the local rect ([l], [t], [r], [b]) to [out] for a piece that
     * moves and scales but neither rotates nor has a 3D placement.
     */
    fun mapScaled(state: LayerState, originX: Float, originY: Float, pieceW: Float, pieceH: Float, l: Float, t: Float, r: Float, b: Float, out: FloatArray) {
        val dx = originX + state.translationX
        val dy = originY + state.translationY
        if (state.scaleX == 1f && state.scaleY == 1f) {
            out[0] = l + dx
            out[1] = t + dy
            out[2] = r + dx
            out[3] = b + dy
            return
        }
        val px = pieceW * state.transformOrigin.pivotFractionX
        val py = pieceH * state.transformOrigin.pivotFractionY
        val x0 = dx + px + (l - px) * state.scaleX
        val x1 = dx + px + (r - px) * state.scaleX
        val y0 = dy + py + (t - py) * state.scaleY
        val y1 = dy + py + (b - py) * state.scaleY
        out[0] = min(x0, x1)
        out[1] = min(y0, y1)
        out[2] = max(x0, x1)
        out[3] = max(y0, y1)
    }
}

/**
 * Puts a ripple layer on whole device pixels.
 *
 * Skia evaluates the ripple filter in the layer's own coordinates. When the canvas sits a fraction
 * of a pixel off the device grid, Skia resamples the filtered layer, and that result depends on the
 * fraction. Pieces at different fractions could then never share one filter. Moving the canvas to
 * the nearest whole pixel for the layer, and back by the same amount for the glyphs inside it,
 * keeps every glyph where it was and the ripple field where it was; only that resampling goes away.
 */
internal object LayerSnap {

    /** Turns snapping off, so tests can compare against the unsnapped layer. */
    @Volatile
    internal var enabled: Boolean = true

    /**
     * Writes to [out] the shift that moves the canvas origin onto a whole device pixel and returns
     * `true`, or returns `false` when the canvas does more than translate.
     */
    fun wholePixelShift(native: SkiaCanvas, out: FloatArray): Boolean {
        if (!enabled) return false
        val m = native.localToDeviceAsMatrix33.mat
        if (m[0] != 1f || m[1] != 0f || m[3] != 0f || m[4] != 1f || m[6] != 0f || m[7] != 0f || m[8] != 1f) return false
        out[0] = m[2].roundToInt() - m[2]
        out[1] = m[5].roundToInt() - m[5]
        return true
    }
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
 * Pieces with the same ripple and translation share one ripple filter too: the ripple is one field
 * across the text, and [LayerSnap] puts both the shared and the separate layers on whole pixels,
 * so the filter sees the same field and the same glyphs either way.
 *
 * Pieces that also scale share a layer only for a colour matrix (from darkness). That is not exact.
 * A layer's integer origin can move a scaled glyph into the neighbouring quarter-pixel position, and
 * a shared layer starts somewhere else than each piece's own layer, so now and then one glyph sits
 * a quarter pixel over. Started at the same origin, shared and separate layers draw the same
 * pixels. Other scaled pieces, rotation and 3D placement keep their own layer, as do a clip, a
 * blur and unverified ink bounds. A batch of one draws exactly as before.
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
    private val unionScratch = FloatArray(4)

    // The batch's shared layer settings, from its first member.
    private var outerLayer = false
    private var alphaByte = 0
    private var colorMatrix: FloatArray? = null
    private var glyph: GlyphPaint? = null
    private var distortion: LiquidDistortion? = null
    private var sharedTx = 0f
    private var sharedTy = 0f

    // Unions in text space: the outer layer and the glyph-paint layer.
    private val layerUnion = FloatArray(4)
    private val glyphUnion = FloatArray(4)
    private val reachUnion = FloatArray(4)
    private val snap = FloatArray(2)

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
        val pieceW = layout.size.width.toFloat().coerceAtLeast(1f)
        val pieceH = layout.size.height.toFloat().coerceAtLeast(1f)
        PieceTransform.mapScaled(
            state, originX, originY, pieceW, pieceH,
            batchInk.left - strokeExtra, batchInk.top - strokeExtra, batchInk.right + strokeExtra, batchInk.bottom + strokeExtra,
            scratch,
        )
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
                PieceTransform.apply(native, state, originX, originY, pieceW, pieceH)
                PieceTint.draw(c, layout, batchInk, state.colorMatrix!!, alpha, layerPaint)
            } finally {
                native.restore()
            }
            if (drawn) return
        }
        if (count == 0) startBatch(state)
        add(layout, originX, originY, state, batchInk, inkBounds, override, tintTried, pieceW, pieceH)
    }

    /** Draws whatever is queued. */
    fun end() {
        flush()
        canvas = null
        drawer = null
    }

    private fun batchable(state: LayerState): Boolean {
        if (state.clip != EffectClip.None || state.blurRadiusPx > 0.05f) return false
        val moves = PieceTransform.isTranslationOnly(state)
        // A scaled piece shares a layer only for a colour matrix and nothing else (from darkness).
        if (!moves && !(scaledColourSharing && state.perspective == null && state.rotationZ == 0f &&
                state.colorMatrix != null && state.glyphPaint == null && state.distortion == null)
        ) {
            return false
        }
        if (state.distortion != null && (!rippleSharing || state.glyphPaint != null)) return false
        val matrix = state.colorMatrix
        // A matrix that lifts transparent pixels would paint the gaps between pieces.
        if (matrix != null && (matrix.size != 20 || matrix[19] != 0f)) return false
        return needsOuterLayer(state) || innerGlyphLayer(state.glyphPaint)
    }

    private fun needsOuterLayer(state: LayerState): Boolean =
        state.alpha < 0.999f || state.colorMatrix != null || state.distortion != null

    private fun innerGlyphLayer(glyph: GlyphPaint?): Boolean = when (glyph) {
        is GlyphPaint.Aurora -> true
        is GlyphPaint.Outline -> glyph.fillAlpha > 0.002f && glyph.fillAlpha < 0.999f
        null -> false
    }

    // The same rule as the per-piece path: the cached raster has no ripple or blur, so a piece
    // with either must draw through its layer filter.
    private fun isTintCandidate(state: LayerState, override: PieceGlyphRuns?): Boolean =
        state.colorMatrix != null && override == null && state.glyphPaint == null &&
            state.distortion == null && state.blurRadiusPx <= 0.05f

    private fun alphaByteOf(state: LayerState): Int =
        (state.alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)

    private fun startBatch(state: LayerState) {
        outerLayer = needsOuterLayer(state)
        alphaByte = alphaByteOf(state)
        colorMatrix = state.colorMatrix
        glyph = state.glyphPaint
        distortion = state.distortion
        sharedTx = state.translationX
        sharedTy = state.translationY
        resetUnion(layerUnion)
        resetUnion(glyphUnion)
        resetUnion(reachUnion)
    }

    private fun compatible(state: LayerState): Boolean {
        if (needsOuterLayer(state) != outerLayer) return false
        if (outerLayer && alphaByteOf(state) != alphaByte) return false
        if (!(state.colorMatrix contentEquals colorMatrix)) return false
        if (state.glyphPaint != glyph) return false
        if (state.distortion != distortion) return false
        // One ripple filter is one field, seen from the text's origin less the shared translation.
        if (distortion != null && (state.translationX != sharedTx || state.translationY != sharedTy)) return false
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
        pieceW: Float,
        pieceH: Float,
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
        val amount = state.distortion?.amountPx ?: 0f
        // The bounds the per-piece path gives its outer layer (ink, widened by a stroke or ripple).
        val strokeWidth = (state.glyphPaint as? GlyphPaint.Outline)?.strokeWidthPx ?: 0f
        val layer = PieceInkBounds.expandForBlur(ink, amount + strokeWidth) ?: ink
        unionMapped(layerUnion, state, originX, originY, pieceW, pieceH, layer)
        // The aurora and outline-fill layers are bounded by the ink alone.
        unionMapped(glyphUnion, state, originX, originY, pieceW, pieceH, ink)
        // Where the ripple can push ink: what its filter must cover.
        if (amount > 0f) {
            unionMapped(reachUnion, state, originX, originY, pieceW, pieceH, PieceInkBounds.expandForBlur(ink, amount) ?: ink)
        }
        count++
    }

    private fun unionMapped(u: FloatArray, state: LayerState, ox: Float, oy: Float, w: Float, h: Float, r: SkiaRect) {
        PieceTransform.mapScaled(state, ox, oy, w, h, r.left, r.top, r.right, r.bottom, unionScratch)
        unionInto(u, unionScratch[0], unionScratch[1], unionScratch[2], unionScratch[3])
    }

    private fun flush() {
        val n = count
        if (n == 0) return
        if (n > 1 && distortion != null && !LayerSnap.wholePixelShift(canvas!!.nativeCanvas, snap)) {
            // A canvas that scales cannot be snapped: each piece keeps its own ripple layer.
            for (i in 0 until n) {
                drawer!!.draw(layouts[i]!!, origins[i * 2], origins[i * 2 + 1], states[i]!!, callerInks[i], overrides[i], !tinted[i])
            }
            clear()
            return
        }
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
            val d = distortion
            if (d != null) {
                // flush() measured the shift onto whole pixels. The filter's field is seen from
                // the text's origin less the shared translation, as each piece's own would be.
                native.save()
                native.translate(snap[0], snap[1])
                val crop = IRect.makeLTRB(
                    floor(reachUnion[0] - snap[0]).toInt(),
                    floor(reachUnion[1] - snap[1]).toInt(),
                    ceil(reachUnion[2] - snap[0]).toInt(),
                    ceil(reachUnion[3] - snap[1]).toInt(),
                )
                val ripple = LiquidDistortionFilter.make(d, snap[0] - sharedTx, snap[1] - sharedTy, filter, crop)
                if (ripple != null) {
                    filter?.close()
                    filter = ripple
                }
            }
            layerPaint.imageFilter = filter
            if (d != null) {
                native.saveLayer(
                    SkiaRect.makeLTRB(layerUnion[0] - snap[0], layerUnion[1] - snap[1], layerUnion[2] - snap[0], layerUnion[3] - snap[1]),
                    layerPaint,
                )
                native.translate(-snap[0], -snap[1])
            } else {
                native.saveLayer(if (unboundedLayersForTests) null else rectOf(layerUnion), layerPaint)
            }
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
                if (distortion != null) native.restore()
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
            PieceTransform.apply(native, state, ox, oy, layout.size.width.toFloat().coerceAtLeast(1f), layout.size.height.toFloat().coerceAtLeast(1f))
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
        distortion = null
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
        /** Lets pieces with the same ripple share one ripple layer. */
        @Volatile
        internal var rippleSharing: Boolean = true

        /** Lets scaled pieces with a colour matrix share a layer, which moves a few edge pixels. */
        @Volatile
        internal var scaledColourSharing: Boolean = true

        /**
         * Opens every piece layer, shared or not, without bounds. A layer's integer origin can move
         * a scaled glyph into the neighbouring sub-pixel position, so tests use this to compare
         * shared and separate layers that start at the same origin.
         */
        @Volatile
        internal var unboundedLayersForTests: Boolean = false

        @Volatile
        internal var batchedPiecesForTests: Int = 0

        private val local = ThreadLocal.withInitial { PieceLayerBatch() }

        /** This thread's batch; frames draw one at a time per thread. */
        fun get(): PieceLayerBatch = local.get()
    }
}
