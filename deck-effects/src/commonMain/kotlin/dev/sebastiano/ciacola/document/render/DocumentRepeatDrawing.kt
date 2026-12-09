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
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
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
import kotlinx.serialization.json.JsonNull
import androidx.compose.ui.unit.IntSize
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * True when [node] can draw copies on some beat of its slide: it has a `repeat`, a `change` build
 * sets one, or a build plays a repeater preset. This decides only whether the node gets the repeat
 * drawing at all. Which copies it draws comes from the node resolved at the settled beat, so a
 * `change` that adds `repeat` shows copies and one that sets it to `null` hides them.
 */
internal fun usesRepeater(node: NodeSpec): Boolean =
    node.repeat != null || node.builds.any { build ->
        val effect = when (build) {
            is Build.Enter -> build.effect
            is Build.Exit -> build.effect
            is Build.Emphasis -> build.effect
            is Build.Change -> return@any build.set["repeat"].let { it != null && it !is JsonNull }
            else -> null
        }
        effect in MotionPresetDeclarations.REPEATER_PRESETS
    }

/** Margin around the measured ink bounds, for antialiasing. */
private const val AA_MARGIN: Float = 2f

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
 * The bitmap and every offscreen layer cover what the content actually draws on this frame
 * ([measuredInkBounds]), not the node frame: a path, a stroke, a shadow, overflowing text or glyph
 * paint can all reach past the frame, and the copies keep all of it, as the original does. When
 * those bounds cannot be measured, the copies take the vector path and each offscreen layer is as
 * large as the clip, so nothing is cut off.
 */
internal fun Modifier.documentRepeat(
    nodeRepeat: RepeatSpec?,
    colorResolver: DocumentColorResolver,
    motion: () -> RepeatMotion?,
): Modifier = this.drawWithCache {
    val state = RepeatDrawState(obtainGraphicsLayer())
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
        // A preset's own field (no node repeat) tiles what the node draws: short text in a wide
        // frame would otherwise be spaced by the empty frame, and its rows would run into each other.
        val fieldInk = if (nodeRepeat == null) measuredInkBounds { drawContent() }?.takeUnless { it.isEmpty } else null
        val copies = if (fieldInk == null) {
            RepeaterMath.layout(spec, size.width, size.height, effective)
        } else {
            pivotOnInk(RepeaterMath.layout(spec, fieldInk.width, fieldInk.height, effective), fieldInk.center - center)
        }
        if (spec.colors != null && colorsFor !== spec) {
            fromColor = colorResolver.resolve(spec.colors?.from, Color.Black)
            toColor = colorResolver.resolve(spec.colors?.to, Color.Black)
            colorsFor = spec
        }
        val originalAlpha = if (spec.original) (effective?.originalAlpha ?: 1f) else 0f
        drawRepeated(state, copies, fromColor, toColor, originalAlpha)
    }
}

/**
 * Moves each copy so it scales and turns around the ink's centre, which sits [inkOffset] from the
 * frame centre, instead of around the frame centre the copies are drawn about. Without this, the
 * copies of short left-aligned text in a wide frame would scale towards the frame centre and
 * overlap the ink-spaced grid.
 */
internal fun pivotOnInk(copies: List<RepeatCopy>, inkOffset: Offset): List<RepeatCopy> {
    if (inkOffset == Offset.Zero) return copies
    return copies.map { copy ->
        val rad = copy.rotationDeg * PI.toFloat() / 180f
        val cr = cos(rad)
        val sr = sin(rad)
        // Where the transform sends the ink centre, relative to the frame centre, before the copy's own offset.
        val tx = copy.scale * (cr * inkOffset.x - sr * inkOffset.y)
        val ty = copy.scale * (sr * inkOffset.x + cr * inkOffset.y)
        copy.copy(dx = copy.dx + inkOffset.x - tx, dy = copy.dy + inkOffset.y - ty)
    }
}

/**
 * Draws a matched node's copies while a Magic Move carries it from a slide where its `repeat` is
 * [from] to one where it is [to] (either may be `null`, not both). [progress] is the move progress
 * (`0` = the outgoing slide, `1` = the incoming one), read at draw time.
 *
 * Both ends are laid out by [RepeaterMath.layout] at the node's current (moving) size and blended
 * by [RepeaterMath.blend]: paired copies move and change between the two layouts, and copies that
 * only one end has fade in or out. A side without a repeat has no copies, so they all fade. The
 * colour ramp's ends blend from one spec's to the other's, and the original fades between the two
 * specs' `original`. Copies are drawn at rest: build-level repeater motion does not play during a
 * slide transition.
 */
internal fun Modifier.documentRepeatTransition(
    from: RepeatSpec?,
    to: RepeatSpec?,
    colorResolver: DocumentColorResolver,
    progress: () -> Float,
): Modifier = this.drawWithCache {
    val state = RepeatDrawState(obtainGraphicsLayer())
    val fromA = from?.colors?.let { colorResolver.resolve(it.from, Color.Black) }
    val toA = from?.colors?.let { colorResolver.resolve(it.to, Color.Black) }
    val fromB = to?.colors?.let { colorResolver.resolve(it.from, Color.Black) }
    val toB = to?.colors?.let { colorResolver.resolve(it.to, Color.Black) }
    val emptyCopies = emptyList<RepeatCopy>()
    onDrawWithContent {
        val p = progress().coerceIn(0f, 1f)
        val a = from?.let { RepeaterMath.layout(it, size.width, size.height) } ?: emptyCopies
        val b = to?.let { RepeaterMath.layout(it, size.width, size.height) } ?: emptyCopies
        val copies = RepeaterMath.blend(a, b, p)
        val rampFrom = blendColor(fromA, fromB, p)
        val rampTo = blendColor(toA, toB, p)
        val originalA = if (from?.original == false) 0f else 1f
        val originalB = if (to?.original == false) 0f else 1f
        drawRepeated(state, copies, rampFrom, rampTo, originalA + (originalB - originalA) * p)
    }
}

/** One end of a colour ramp mid-transition: both specs' ends blended, or the one spec that has a ramp. */
private fun blendColor(a: Color?, b: Color?, p: Float): Color = when {
    a != null && b != null -> lerp(a, b, p)
    else -> a ?: b ?: Color.Black
}

/** Per-modifier drawing state: the recorded content, a reusable paint and the copy bitmap. */
private class RepeatDrawState(val content: GraphicsLayer) {
    val layerPaint = Paint()
    val sprite = RepeatSprite()
}

/**
 * Records the content once, draws [copies] (from the bitmap when there are many, as vectors
 * otherwise), then the original on top at [originalAlpha].
 */
private fun ContentDrawScope.drawRepeated(
    state: RepeatDrawState,
    copies: List<RepeatCopy>,
    fromColor: Color,
    toColor: Color,
    originalAlpha: Float,
) {
    val content = state.content
    content.record { this@drawRepeated.drawContent() }
    val ink = measuredInkBounds { this@drawRepeated.drawContent() }?.inflate(AA_MARGIN)
    if (ink != null && copies.size >= SPRITE_MIN_COPIES && state.sprite.fits(ink)) {
        state.sprite.raster(this, content, ink)
        for (copy in copies) state.sprite.drawCopy(this, copy, fromColor, toColor)
    } else {
        drawCopies(content, copies, fromColor, toColor, state.layerPaint, ink)
    }
    val alpha = originalAlpha.coerceIn(0f, 1f)
    when {
        alpha >= 0.999f -> drawLayer(content)
        alpha > 0.001f -> withPaintLayer(inkBounds(listOf(IDENTITY_COPY), ink), state.layerPaint.also {
            it.alpha = alpha
            it.colorFilter = null
        }) { drawLayer(content) }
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
private fun DrawScope.drawCopies(
    content: GraphicsLayer,
    copies: List<RepeatCopy>,
    from: Color,
    to: Color,
    paint: Paint,
    ink: Rect?,
) {
    var i = 0
    val n = copies.size
    while (i < n) {
        val first = copies[i]
        val band = colorBand(first)
        val tint = if (band >= 0) lerp(from, to, band / (COLOR_BANDS - 1f)) else null
        val alpha = first.alpha.coerceIn(0f, 1f)
        if (alpha <= 0.001f || !first.drawsInk()) {
            i++
            continue
        }
        if (alpha < OPAQUE || (tint != null && tint.alpha < OPAQUE)) {
            paint.alpha = alpha
            paint.colorFilter = tint?.let { ColorFilter.tint(it, BlendMode.SrcIn) }
            withPaintLayer(inkBounds(copies.subList(i, i + 1), ink), paint) { drawCopy(content, first) }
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
            withPaintLayer(inkBounds(copies.subList(i, j), ink), paint) {
                for (k in i until j) drawCopy(content, copies[k])
            }
        }
        i = j
    }
}

private fun colorBand(copy: RepeatCopy): Int =
    if (copy.colorT.isNaN()) -1 else (copy.colorT.coerceIn(0f, 1f) * (COLOR_BANDS - 1)).roundToInt()

/**
 * False for a copy that would draw nothing: its scale is zero (it has shrunk to a point while a wave
 * passes through zero) or not a finite number. Such a copy is skipped, not drawn with a degenerate
 * transform. A negative scale is drawn: it mirrors the copy about its centre.
 */
private fun RepeatCopy.drawsInk(): Boolean = scale.isFinite() && abs(scale) >= MIN_SCALE

/** Below this scale magnitude a copy is smaller than a pixel of any stage and is skipped. */
private const val MIN_SCALE: Float = 1e-4f

private fun DrawScope.drawCopy(content: GraphicsLayer, copy: RepeatCopy) {
    if (!copy.drawsInk()) return
    val c = center
    withTransform({
        translate(copy.dx, copy.dy)
        if (copy.rotationDeg != 0f) rotate(copy.rotationDeg, c)
        if (copy.scale != 1f) scale(copy.scale, copy.scale, c)
    }) {
        drawLayer(content)
    }
}

/**
 * Bounds that hold every copy in [copies] whatever its turn, given the content's measured [ink]
 * bounds. Without measured bounds the layer is unbounded, so it covers the whole clip.
 */
private fun DrawScope.inkBounds(copies: List<RepeatCopy>, ink: Rect?): Rect {
    if (ink == null) return UNBOUNDED
    // The farthest ink corner from the centre the copies turn and scale about.
    val c = center
    val reach = maxOf(
        hypot(ink.left - c.x, ink.top - c.y),
        hypot(ink.right - c.x, ink.top - c.y),
        hypot(ink.left - c.x, ink.bottom - c.y),
        hypot(ink.right - c.x, ink.bottom - c.y),
    )
    var l = Float.POSITIVE_INFINITY
    var t = Float.POSITIVE_INFINITY
    var r = Float.NEGATIVE_INFINITY
    var b = Float.NEGATIVE_INFINITY
    for (copy in copies) {
        val cx = center.x + copy.dx
        val cy = center.y + copy.dy
        // A negative scale mirrors the copy about the centre; it reaches as far as its magnitude.
        val radius = reach * abs(copy.scale)
        l = min(l, cx - radius)
        t = min(t, cy - radius)
        r = max(r, cx + radius)
        b = max(b, cy + radius)
    }
    return Rect(Offset(l, t), Offset(r, b))
}

/** A layer rectangle larger than any stage: the canvas clips it to the visible area. */
private val UNBOUNDED = Rect(-1e7f, -1e7f, 1e7f, 1e7f)

private inline fun DrawScope.withPaintLayer(bounds: Rect, paint: Paint, block: DrawScope.() -> Unit) {
    val canvas = drawContext.canvas
    canvas.saveLayer(bounds, paint)
    try {
        block()
    } finally {
        canvas.restore()
    }
}

/** Counts bitmap draws, so tests can tell which path drew the copies. */
internal object RepeatSpriteStats {
    var rasters: Int = 0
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
    private var originX = 0f
    private var originY = 0f
    private var dstSize = IntSize.Zero

    /** True when [ink] (local units) has an area and its bitmap stays within [SPRITE_MAX_PIXELS]. */
    fun fits(ink: Rect): Boolean {
        // Two negative sizes would multiply to a positive area.
        if (!(ink.width > 0f && ink.height > 0f)) return false
        val w = ceil(ink.width).toLong() * SPRITE_SCALE
        val h = ceil(ink.height).toLong() * SPRITE_SCALE
        return w * h in 1..SPRITE_MAX_PIXELS
    }

    /** Draws [content] into the bitmap, which covers [ink] in the node's local units. */
    fun raster(target: DrawScope, content: GraphicsLayer, ink: Rect) {
        RepeatSpriteStats.rasters++
        originX = floor(ink.left)
        originY = floor(ink.top)
        dstSize = IntSize(ceil(ink.right - originX).toInt(), ceil(ink.bottom - originY).toInt())
        val w = dstSize.width * SPRITE_SCALE
        val h = dstSize.height * SPRITE_SCALE
        val bitmap = image?.takeIf { it.width == w && it.height == h } ?: ImageBitmap(w, h).also { image = it }
        val ox = originX
        val oy = originY
        scope.draw(target, target.layoutDirection, Canvas(bitmap), Size(w.toFloat(), h.toFloat())) {
            drawRect(Color.Transparent, blendMode = BlendMode.Clear)
            scale(SPRITE_SCALE.toFloat(), SPRITE_SCALE.toFloat(), pivot = Offset.Zero) {
                translate(-ox, -oy) { drawLayer(content) }
            }
        }
    }

    fun drawCopy(target: DrawScope, copy: RepeatCopy, from: Color, to: Color) {
        val bitmap = image ?: return
        if (copy.alpha <= 0.001f || !copy.drawsInk()) return
        val tint = if (copy.colorT.isNaN()) null else tintFor(copy.colorT, from, to)
        val c = target.center
        target.withTransform({
            translate(copy.dx, copy.dy)
            if (copy.rotationDeg != 0f) rotate(copy.rotationDeg, c)
            if (copy.scale != 1f) scale(copy.scale, copy.scale, c)
            translate(originX, originY)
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

}
