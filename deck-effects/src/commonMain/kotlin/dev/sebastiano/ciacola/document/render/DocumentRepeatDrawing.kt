package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RepeatCopy
import dev.sebastiano.ciacola.document.RepeatMotion
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.RepeaterMath
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** True when [node] draws copies: it has a `repeat`, or a build plays a repeater preset. */
internal fun usesRepeater(node: NodeSpec): Boolean =
    node.repeat != null || node.builds.any { build ->
        val effect = when (build) {
            is Build.Enter -> build.effect
            is Build.Exit -> build.effect
            is Build.Emphasis -> build.effect
            else -> null
        }
        effect in MotionPresetDeclarations.REPEATER_PRESETS
    }

/**
 * True when everything [node] draws stays near its frame: it has no children and is not a particles
 * system. Only such a node may draw its copies from a bitmap of the frame (see [documentRepeat]).
 */
internal fun hasBoundedContent(node: NodeSpec): Boolean = node.children.isEmpty() && node.particles == null

/**
 * True when [node] or a node inside it draws repeat copies. Copies land outside the node frame, so a
 * fade on such a node must not use a translucent graphics layer, which would cut them to the frame
 * (see [unboundedFade]).
 */
internal fun containsRepeater(node: NodeSpec): Boolean = usesRepeater(node) || node.children.any(::containsRepeater)

/**
 * Draws the node's content again for each copy of its `repeat` (or of a repeater preset's default
 * repeat while [motion] borrows one), then the original on top.
 *
 * The content is recorded once per frame into a graphics layer. A few copies (a depth stack) replay
 * that layer per copy with a translate, rotate and scale, so they stay sharp at any output size.
 * Copies that need a colour or an opacity are drawn inside an offscreen layer whose paint tints
 * (`SrcIn`, so each copy takes one solid colour and keeps its alpha) and fades them. Consecutive
 * opaque copies with the same quantised, opaque colour share one layer, so an opaque 30-copy depth
 * stack costs at most [COLOR_BANDS] layers rather than 30. A translucent copy, or one with a
 * translucent tint, gets a layer of its own, so overlapping copies blend copy by copy, as on the
 * bitmap path.
 *
 * Many copies (a letter field) would need one offscreen layer each, which costs far more than a
 * frame. From [SPRITE_MIN_COPIES] copies on, the content is instead drawn once per frame into a
 * bitmap at [SPRITE_SCALE]× (sharp up to 4K output) and every copy is one image draw whose paint
 * fades and tints it, with no offscreen layer at all.
 *
 * [nodeRepeat] and [motion] are read at draw time, so an animating repeat redraws without
 * recomposing. Nodes without a repeat never get this modifier, so their drawing is unchanged.
 *
 * The bitmap covers the node frame plus a fixed padding for glyph overhang. Pass [boundedContent]
 * false when the content can draw further out (a container with children, which may overflow or
 * carry their own copies, or particles): such a node always keeps the vector path.
 */
internal fun Modifier.documentRepeat(
    nodeRepeat: RepeatSpec?,
    colorResolver: DocumentColorResolver,
    boundedContent: Boolean = true,
    motion: () -> RepeatMotion?,
): Modifier = this.drawWithCache {
    val content = obtainGraphicsLayer()
    val layerPaint = Paint()
    val sprite = RepeatSprite()
    var colorsFor: RepeatSpec? = null
    var fromColor = Color.Unspecified
    var toColor = Color.Unspecified
    onDrawWithContent {
        val m = motion()
        val spec = nodeRepeat ?: m?.fallback
        if (spec == null) {
            drawContent()
            return@onDrawWithContent
        }
        // A preset's fade of its borrowed copies does not apply to the node's own repeat.
        val effective = if (nodeRepeat != null && m != null && m.copiesAlpha != 1f) m.copy(copiesAlpha = 1f) else m
        // Node space is in stage units (one unit per px, see toStageDp), the repeat's own unit.
        val copies = RepeaterMath.layout(spec, size.width, size.height, effective)
        if (spec.colors != null && colorsFor !== spec) {
            fromColor = colorResolver.resolve(spec.colors?.from, Color.Black)
            toColor = colorResolver.resolve(spec.colors?.to, Color.Black)
            colorsFor = spec
        }
        content.record { this@onDrawWithContent.drawContent() }
        if (boundedContent && copies.size >= SPRITE_MIN_COPIES && sprite.fits(size)) {
            sprite.raster(this, content)
            for (copy in copies) sprite.drawCopy(this, copy, fromColor, toColor)
        } else {
            drawCopies(content, copies, fromColor, toColor, layerPaint)
        }
        if (spec.original) {
            val originalAlpha = (effective?.originalAlpha ?: 1f).coerceIn(0f, 1f)
            when {
                originalAlpha >= 0.999f -> drawLayer(content)
                originalAlpha > 0.001f -> withPaintLayer(inkBounds(listOf(IDENTITY_COPY)), layerPaint.also {
                    it.alpha = originalAlpha
                    it.colorFilter = null
                }) { drawLayer(content) }
            }
        }
    }
}

/** Colour steps a ramp is quantised to, so neighbouring copies can share one offscreen layer. */
internal const val COLOR_BANDS: Int = 16

/** At or above this, a copy's opacity (and its tint's alpha) counts as fully opaque. */
private const val OPAQUE: Float = 0.999f

private val IDENTITY_COPY = RepeatCopy(0f, 0f, 1f, 0f, 1f, Float.NaN)

/**
 * Draws [copies] in order. Only fully opaque copies may share an offscreen layer: both the copy's
 * opacity and the alpha of its tint must be 1. A layer's paint applies its alpha (and a translucent
 * tint's alpha, through `SrcIn`) once to everything inside it, so translucent copies that shared
 * one would not blend where they overlap. Each translucent copy therefore gets its own layer with
 * its exact opacity, as on the bitmap path.
 */
private fun DrawScope.drawCopies(content: GraphicsLayer, copies: List<RepeatCopy>, from: Color, to: Color, paint: Paint) {
    var i = 0
    val n = copies.size
    while (i < n) {
        val first = copies[i]
        val band = colorBand(first)
        val tint = if (band >= 0) lerp(from, to, band / (COLOR_BANDS - 1f)) else null
        val alpha = first.alpha.coerceIn(0f, 1f)
        if (alpha <= 0.001f) {
            i++
            continue
        }
        if (alpha < OPAQUE || (tint != null && tint.alpha < OPAQUE)) {
            paint.alpha = alpha
            paint.colorFilter = tint?.let { ColorFilter.tint(it, BlendMode.SrcIn) }
            withPaintLayer(inkBounds(copies.subList(i, i + 1)), paint) { drawCopy(content, first) }
            i++
            continue
        }
        var j = i + 1
        while (j < n && copies[j].alpha >= OPAQUE && colorBand(copies[j]) == band) j++
        if (tint == null) {
            for (k in i until j) drawCopy(content, copies[k])
        } else {
            // Opaque copies with an opaque tint can share a layer: the pixels are the same either way.
            paint.alpha = 1f
            paint.colorFilter = ColorFilter.tint(tint, BlendMode.SrcIn)
            withPaintLayer(inkBounds(copies.subList(i, j)), paint) {
                for (k in i until j) drawCopy(content, copies[k])
            }
        }
        i = j
    }
}

private fun colorBand(copy: RepeatCopy): Int =
    if (copy.colorT.isNaN()) -1 else (copy.colorT.coerceIn(0f, 1f) * (COLOR_BANDS - 1)).roundToInt()

private fun DrawScope.drawCopy(content: GraphicsLayer, copy: RepeatCopy) {
    val c = center
    withTransform({
        translate(copy.dx, copy.dy)
        if (copy.rotationDeg != 0f) rotate(copy.rotationDeg, c)
        if (copy.scale != 1f) scale(copy.scale, copy.scale, c)
    }) {
        drawLayer(content)
    }
}

/** Bounds that hold every copy in [copies] whatever its turn, padded for glyph overhang. */
private fun DrawScope.inkBounds(copies: List<RepeatCopy>): Rect {
    val half = hypot(size.width, size.height) / 2f
    val pad = max(size.height * 0.35f, 8f)
    var l = Float.POSITIVE_INFINITY
    var t = Float.POSITIVE_INFINITY
    var r = Float.NEGATIVE_INFINITY
    var b = Float.NEGATIVE_INFINITY
    for (copy in copies) {
        val cx = center.x + copy.dx
        val cy = center.y + copy.dy
        val radius = half * copy.scale + pad
        l = min(l, cx - radius)
        t = min(t, cy - radius)
        r = max(r, cx + radius)
        b = max(b, cy + radius)
    }
    return Rect(Offset(l, t), Offset(r, b))
}

private inline fun DrawScope.withPaintLayer(bounds: Rect, paint: Paint, block: DrawScope.() -> Unit) {
    val canvas = drawContext.canvas
    canvas.saveLayer(bounds, paint)
    try {
        block()
    } finally {
        canvas.restore()
    }
}

/** Copies from which the repeater draws a bitmap of the content instead of replaying it as vectors. */
internal const val SPRITE_MIN_COPIES: Int = 48

/** Pixels per stage unit of that bitmap: 2 keeps text sharp on a 4K (3840×2160) output. */
internal const val SPRITE_SCALE: Int = 2

/** Largest bitmap the repeater draws (pixels); a bigger node keeps the vector path. */
private const val SPRITE_MAX_PIXELS: Long = 4_000_000L

/** The per-frame bitmap of a node's content and the draw scope that fills it. */
private class RepeatSprite {
    private val scope = CanvasDrawScope()
    private var image: ImageBitmap? = null
    private var pad = 0f
    private var dstSize = IntSize.Zero

    fun fits(size: Size): Boolean {
        val p = padFor(size)
        val w = ceil(size.width + 2 * p).toLong() * SPRITE_SCALE
        val h = ceil(size.height + 2 * p).toLong() * SPRITE_SCALE
        return w * h in 1..SPRITE_MAX_PIXELS
    }

    fun raster(target: DrawScope, content: GraphicsLayer) {
        pad = padFor(target.size)
        dstSize = IntSize(ceil(target.size.width + 2 * pad).toInt(), ceil(target.size.height + 2 * pad).toInt())
        val w = dstSize.width * SPRITE_SCALE
        val h = dstSize.height * SPRITE_SCALE
        val bitmap = image?.takeIf { it.width == w && it.height == h } ?: ImageBitmap(w, h).also { image = it }
        val p = pad
        scope.draw(target, target.layoutDirection, Canvas(bitmap), Size(w.toFloat(), h.toFloat())) {
            drawRect(Color.Transparent, blendMode = BlendMode.Clear)
            scale(SPRITE_SCALE.toFloat(), SPRITE_SCALE.toFloat(), pivot = Offset.Zero) {
                translate(p, p) { drawLayer(content) }
            }
        }
    }

    fun drawCopy(target: DrawScope, copy: RepeatCopy, from: Color, to: Color) {
        val bitmap = image ?: return
        if (copy.alpha <= 0.001f) return
        val tint = if (copy.colorT.isNaN()) null else tintFor(copy.colorT, from, to)
        val c = target.center
        target.withTransform({
            translate(copy.dx, copy.dy)
            if (copy.rotationDeg != 0f) rotate(copy.rotationDeg, c)
            if (copy.scale != 1f) scale(copy.scale, copy.scale, c)
            translate(-pad, -pad)
        }) {
            drawImage(
                bitmap,
                srcSize = IntSize(bitmap.width, bitmap.height),
                dstSize = dstSize,
                alpha = copy.alpha.coerceIn(0f, 1f),
                colorFilter = tint,
                filterQuality = FilterQuality.Medium,
            )
        }
    }

    private val tints = arrayOfNulls<ColorFilter>(COLOR_BANDS)
    private var tintFrom = Color.Unspecified
    private var tintTo = Color.Unspecified

    /** One tint per colour band, reused across copies and frames so each draw shares its filter. */
    private fun tintFor(t: Float, from: Color, to: Color): ColorFilter {
        if (from != tintFrom || to != tintTo) {
            tints.fill(null)
            tintFrom = from
            tintTo = to
        }
        val band = (t.coerceIn(0f, 1f) * (COLOR_BANDS - 1)).roundToInt()
        return tints[band] ?: ColorFilter.tint(lerp(from, to, band / (COLOR_BANDS - 1f)), BlendMode.SrcIn).also { tints[band] = it }
    }

    private fun padFor(size: Size): Float = max(size.height * 0.35f, 8f)
}
