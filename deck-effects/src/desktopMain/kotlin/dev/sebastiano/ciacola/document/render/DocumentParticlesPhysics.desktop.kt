package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asSkiaPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PhysicsBodySpec
import dev.sebastiano.ciacola.sim.BodyShape
import dev.sebastiano.ciacola.sim.RigidState
import dev.sebastiano.ciacola.text.v2.SkiaTypefaceCache
import kotlin.math.ceil
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontHinting
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.Path
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.PathOp
import org.jetbrains.skia.Rect
import org.jetbrains.skia.TextLine

internal actual fun physicsTextPieces(
    spec: PhysicsBodySpec,
    particlesNode: NodeSpec,
    ctx: DocumentNodeRenderContext,
    fontFamilyResolver: Any?,
): PhysicsTextPieces? {
    val targetId = spec.text ?: return null
    val resolver = fontFamilyResolver as? FontFamily.Resolver ?: return null
    val textNode = findSlideNode(ctx.slide.nodes, targetId) ?: return null
    val payload = textNode.text ?: return null
    val frame = textNode.frame
    // Measure in slide units: one unit per pixel at density 1, as the goal-field targets do.
    val density = Density(1f, 1f)
    val padding = payload.surface?.padding
    val maxWidth = textContentMaxWidth(textNode, ctx)
    val layout = measureDocumentTextLayoutForAudit(
        payload = payload,
        document = ctx.document,
        theme = ctx.theme,
        colorResolver = ctx.colorResolver,
        fontResolver = ctx.fontResolverHandle as? DeckFontResolver,
        density = density,
        measurer = TextMeasurer(resolver, density, LayoutDirection.Ltr, cacheSize = 0),
        maxWidthPx = ceil(maxWidth).toInt(),
        // An explicit width is also the layout's minimum on stage, which places aligned lines.
        minWidthPx = if (frame?.w != null) ceil(maxWidth).toInt() else 0,
    )
    // Both positions in slide coordinates, as the goal-field targets do.
    val (textX, textY) = slideOrigin(ctx.slide.nodes, targetId) ?: ((frame?.x ?: 0.0) to (frame?.y ?: 0.0))
    val (systemX, systemY) = slideOrigin(ctx.slide.nodes, particlesNode.id)
        ?: ((particlesNode.frame?.x ?: 0.0) to (particlesNode.frame?.y ?: 0.0))
    val offsetX = (textX + (padding?.left ?: 0.0) - systemX).toFloat()
    val offsetY = (textY + (padding?.top ?: 0.0) - systemY).toFloat()
    val fallback = ctx.colorResolver.resolve("text", Color.White).toArgb()
    val boxes = ArrayList<Float>()
    val outlines = ArrayList<Any>()
    val colors = ArrayList<Int>()
    val fontResolver = ctx.fontResolverHandle as? DeckFontResolver
    // The crop is authored in the text node's units; the layout starts inside its padding.
    val crop = spec.crop?.let { cropRect(it, padding?.left ?: 0.0, padding?.top ?: 0.0) }
    for (range in pieceRanges(layout, spec.by ?: "character")) {
        val uncropped = glyphOutline(layout, range, fontResolver)
            ?: layout.getPathForRange(range.first, range.last + 1).asSkiaPath()
        val laidOut = if (crop == null) uncropped else cropOutline(uncropped, crop).also { uncropped.close() } ?: continue
        val b = laidOut.bounds
        // Pieces without ink (spaces, empty lines) would be zero-size bodies; skip them.
        if (b.width <= 0f || b.height <= 0f) continue
        val cx = (b.left + b.right) / 2f
        val cy = (b.top + b.bottom) / 2f
        // Skia paths are immutable: the centred outline is a translated copy.
        val outline = PathBuilder(laidOut).use { it.offset(-cx, -cy).detach() }
        laidOut.close()
        boxes += cx + offsetX
        boxes += cy + offsetY
        boxes += b.width
        boxes += b.height
        outlines += outline
        colors += colorAt(layout, range.first) ?: fallback
    }
    return PhysicsTextPieces(boxes.toFloatArray(), outlines, colors.toIntArray())
}

/**
 * A `crop` in layout coordinates: [c] is in the text node's units, and the layout starts
 * [padLeft], [padTop] inside the node. An omitted side is unbounded, except that a `w` or `h`
 * without its `x` or `y` starts at the node's edge (0), so the crop keeps a finite size.
 */
internal fun cropRect(c: FrameSpec, padLeft: Double, padTop: Double): Rect {
    val left = (c.x ?: if (c.w != null) 0.0 else Double.NEGATIVE_INFINITY) - padLeft
    val top = (c.y ?: if (c.h != null) 0.0 else Double.NEGATIVE_INFINITY) - padTop
    return Rect.makeLTRB(
        left.toFloat().coerceAtLeast(-CROP_UNBOUNDED),
        top.toFloat().coerceAtLeast(-CROP_UNBOUNDED),
        c.w?.let { (left + it).toFloat() } ?: CROP_UNBOUNDED,
        c.h?.let { (top + it).toFloat() } ?: CROP_UNBOUNDED,
    )
}

/** Far enough to stand in for an unbounded crop side without overflowing Skia's path maths. */
private const val CROP_UNBOUNDED = 1.0e6f

/**
 * The part of [outline] inside [crop] (both in layout coordinates), or `null` when nothing is left.
 * The cut edges are straight, as if the letters were sliced along the rectangle.
 */
internal fun cropOutline(outline: Path, crop: Rect): Path? {
    val result = PathBuilder().use { rect -> rect.addRect(crop).detach() }.use { rect ->
        Path.makeCombining(outline, rect, PathOp.INTERSECT)
    } ?: return null
    if (result.bounds.width <= 0f || result.bounds.height <= 0f) {
        result.close()
        return null
    }
    return result
}

/**
 * The glyph outlines of [range] in [layout] coordinates, or `null` when a glyph has no outline (a
 * bitmap emoji) or a font cannot be resolved. The text's own selection region is a box around the
 * line, so it cannot stand in for the letters.
 *
 * The piece is shaped in runs that share one line and one style, each placed where the layout put
 * its first character, so wrapped words and mixed fonts or sizes stay where the text draws them.
 * Tracked runs are placed one character at a time, so letter spacing is kept too.
 */
internal fun glyphOutline(layout: TextLayoutResult, range: IntRange, fontResolver: DeckFontResolver?): Path? {
    val text = layout.layoutInput.text
    val chars = text.text
    PathBuilder().use { out ->
        var i = range.first
        while (i <= range.last) {
            val span = spanStyleAt(layout, i)
            val tracked = span.letterSpacing.isSpecified && span.letterSpacing.value != 0f
            val line = layout.getLineForOffset(i)
            // The run ends at a line break, a style change, or after one character when tracked.
            var end = i + charSize(chars, i, range.last)
            if (!tracked) {
                while (end <= range.last && layout.getLineForOffset(end) == line && spanStyleAt(layout, end) == span) {
                    end += charSize(chars, end, range.last)
                }
            }
            val piece = chars.substring(i, end)
            if (piece.isNotBlank()) {
                val typeface = SkiaTypefaceCache.resolve(
                    fontFamily = span.fontFamily,
                    weight = span.fontWeight ?: FontWeight.Normal,
                    style = span.fontStyle ?: FontStyle.Normal,
                    fontResolver = fontResolver,
                    fontFamilyResolver = layout.layoutInput.fontFamilyResolver,
                ) ?: return null
                val density = layout.layoutInput.density
                val sizePx = if (span.fontSize.isSpecified) span.fontSize.value * density.density * density.fontScale else DEFAULT_TEXT_PX
                Font(typeface, sizePx).use { font ->
                    font.isSubpixel = true
                    font.hinting = FontHinting.NONE
                    if (!addShaped(out, font, typeface.uniqueId, piece, layout, i)) return null
                }
            }
            i = end
        }
        return out.detach()
    }
}

/** The text's base style merged with every span covering [offset], in span order. */
private fun spanStyleAt(layout: TextLayoutResult, offset: Int): SpanStyle {
    var span = layout.layoutInput.style.toSpanStyle()
    for (item in layout.layoutInput.text.spanStyles) {
        if (offset >= item.start && offset < item.end) span = span.merge(item.item)
    }
    return span
}

/** 2 for a surrogate pair starting at [i] (within [last]), else 1. */
private fun charSize(text: String, i: Int, last: Int): Int = if (text[i].isHighSurrogate() && i < last) 2 else 1

/** Adds [chars] shaped with [font] at the layout position of [offset] to [out]; false when a glyph has no outline. */
private fun addShaped(out: PathBuilder, font: Font, typefaceId: Int, chars: String, layout: TextLayoutResult, offset: Int): Boolean {
    val originX = layout.getHorizontalPosition(offset, usePrimaryDirection = true)
    val baseline = layout.getLineBaseline(layout.getLineForOffset(offset))
    val shaped = shapeRun(font, typefaceId, chars)
    val glyphs = shaped.glyphs
    val positions = shaped.positions
    for (g in glyphs.indices) {
        // A space has no outline and no ink: skip it. A glyph with ink but no outline (a bitmap
        // emoji) cannot be drawn as a shape, so the whole piece falls back.
        val path = font.getPath(glyphs[g]) ?: if (font.getBounds(shortArrayOf(glyphs[g]))[0].isEmpty) continue else return false
        out.addPath(path, originX + positions[g * 2], baseline + positions[g * 2 + 1])
        path.close()
    }
    return true
}

/** The glyph IDs of a shaped run and their `x, y` positions, as [TextLine] returns them. */
internal class ShapedRun(val glyphs: ShortArray, val positions: FloatArray)

/**
 * Shapes [chars] with [font] (whose typeface has [typefaceId]), reusing an earlier result for the same typeface, size and text.
 *
 * Shaping every piece again costs tens of milliseconds on the first frame of a physics slide, and
 * each render session (the warm-up, the stage, the presenter's preview) builds its own bodies. The
 * font settings that change shaping are fixed by [glyphOutline], so the key needs only the typeface,
 * the size and the text. Callers must not change the returned arrays.
 */
internal fun shapeRun(font: Font, typefaceId: Int, chars: String): ShapedRun {
    val key = ShapeKey(typefaceId, font.size.toRawBits(), chars)
    synchronized(shapedRuns) { shapedRuns[key] }?.let { return it }
    val run = TextLine.make(chars, font).use { ShapedRun(it.glyphs, it.positions) }
    synchronized(shapedRuns) { shapedRuns[key] = run }
    return run
}

private data class ShapeKey(val typefaceId: Int, val sizeBits: Int, val chars: String)

private const val SHAPED_RUN_CACHE_SIZE = 4096

/** Least recently used shaped runs, shared by every render session. */
private val shapedRuns = object : LinkedHashMap<ShapeKey, ShapedRun>(256, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ShapeKey, ShapedRun>): Boolean = size > SHAPED_RUN_CACHE_SIZE
}

private const val DEFAULT_TEXT_PX = 16f

/** Character ranges of each `character`, `word` or `line` piece of [layout]'s text, whitespace excluded. */
internal fun pieceRanges(layout: TextLayoutResult, by: String): List<IntRange> {
    val text = layout.layoutInput.text.text
    val out = ArrayList<IntRange>()
    when (by) {
        "line" -> for (line in 0 until layout.lineCount) {
            val start = layout.getLineStart(line)
            val end = layout.getLineEnd(line, visibleEnd = true)
            if (end > start) out += start until end
        }
        "word" -> {
            var i = 0
            while (i < text.length) {
                if (text[i].isWhitespace()) {
                    i++
                    continue
                }
                val start = i
                while (i < text.length && !text[i].isWhitespace()) i++
                out += start until i
            }
        }
        else -> {
            var i = 0
            while (i < text.length) {
                val size = if (text[i].isHighSurrogate() && i + 1 < text.length) 2 else 1
                if (!text[i].isWhitespace()) out += i until i + size
                i += size
            }
        }
    }
    return out
}

private fun colorAt(layout: TextLayoutResult, offset: Int): Int? {
    val spans = layout.layoutInput.text.spanStyles
    for (k in spans.indices.reversed()) {
        val span = spans[k]
        if (offset >= span.start && offset < span.end && span.item.color.isSpecified) return span.item.color.toArgb()
    }
    return layout.layoutInput.style.color.takeIf { it.isSpecified }?.toArgb()
}

private val bodyPaint = ThreadLocal.withInitial { Paint().apply { isAntiAlias = true } }

internal actual fun DrawScope.drawPhysicsBodies(bodies: RigidState, visuals: PhysicsVisuals, scale: Float) {
    val defs = visuals.bodies
    val paint = bodyPaint.get()
    drawIntoCanvas { canvas ->
        val c = canvas.nativeCanvas
        // The world appends its ground walls after the declared bodies; those are never drawn.
        for (i in 0 until minOf(bodies.count, visuals.colors.size)) {
            val color = visuals.colorOf(i, bodies)
            if (color == 0) continue
            val shape = defs[i].shape
            paint.color = color
            paint.mode = PaintMode.FILL
            c.save()
            // An attached body rides on its parent at its fixed offset in the parent's frame.
            val parent = visuals.mapping.attachedTo.getOrElse(i) { -1 }
            if (parent >= 0) {
                val o = visuals.mapping.attachOffsets
                val pa = bodies.angle[parent]
                val cos = kotlin.math.cos(pa)
                val sin = kotlin.math.sin(pa)
                val ox = o[i * 3]
                val oy = o[i * 3 + 1]
                c.translate((bodies.x[parent] + cos * ox - sin * oy) * scale, (bodies.y[parent] + sin * ox + cos * oy) * scale)
                c.rotate(Math.toDegrees((pa + o[i * 3 + 2]).toDouble()).toFloat())
            } else {
                c.translate(bodies.x[i] * scale, bodies.y[i] * scale)
                c.rotate(Math.toDegrees(bodies.angle[i].toDouble()).toFloat())
            }
            c.scale(scale, scale)
            when {
                visuals.outlines[i] != null -> c.drawPath(visuals.outlines[i] as Path, paint)
                shape is BodyShape.Circle -> c.drawCircle(0f, 0f, shape.radius, paint)
                shape is BodyShape.Polygon && shape.count == 2 -> {
                    paint.mode = PaintMode.STROKE
                    paint.strokeWidth = SEGMENT_STROKE
                    c.drawLine(shape.x[0], shape.y[0], shape.x[1], shape.y[1], paint)
                }
                shape is BodyShape.Polygon -> {
                    val path = PathBuilder().use { b ->
                        b.moveTo(shape.x[0], shape.y[0])
                        for (k in 1 until shape.count) b.lineTo(shape.x[k], shape.y[k])
                        b.closePath().detach()
                    }
                    visuals.outlines[i] = path
                    c.drawPath(path, paint)
                }
            }
            c.restore()
        }
    }
}

/** Stroke width, in node units, of a drawn `path` collider. */
private const val SEGMENT_STROKE = 3f
