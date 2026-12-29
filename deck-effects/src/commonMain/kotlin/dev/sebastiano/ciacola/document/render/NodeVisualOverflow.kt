package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.HeadStyle
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LineHeads
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.effectiveStroke
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.effects.connectorBendOverflowPx
import dev.sebastiano.ciacola.effects.deckHeadLengthPx
import kotlin.math.ceil
import kotlin.math.max
import kotlinx.serialization.json.JsonObject

/**
 * How far a node draws past its frame, in the node's own drawing pixels, on every side.
 *
 * A graphics layer draws into an offscreen buffer the size of the node frame when it has an alpha
 * below 1 or a render effect. Everything past the frame is lost in that buffer: the outer half of a
 * centred stroke, a miter corner, a line head, the corner of a turned element in a group, the last lines
 * of a text that is longer than its frame. Every layer that a build or an opacity can promote to an
 * offscreen buffer passes this overflow to [applyTo], so the buffer grows by [reachPx] on each side.
 * The overflow does not change how the node draws at full opacity: an opaque layer draws straight
 * to its parent, without an offscreen buffer.
 *
 * The [LayerOutsets] value is cached per density, so a layer block reads it every frame without
 * allocating.
 */
@Stable
class NodeVisualOverflow internal constructor(
    /** What the node draws past its frame, without text. A wipe also travels over this part. */
    val px: Float,
    /** [px], or more when text runs past the frame. This part is a guess ([TextReach]), so it does not change the pace of a wipe. */
    val reachPx: Float = px,
) {
    private var cachedDensity: Float = Float.NaN
    private var cachedOutsets: LayerOutsets = LayerOutsets.Zero

    /** True when the node draws nothing past its frame. */
    val isNone: Boolean get() = reachPx <= 0f

    /** The outsets for a layer drawn at [density]: [reachPx] on each side. */
    fun outsets(density: Density): LayerOutsets {
        if (isNone) return LayerOutsets.Zero
        if (density.density != cachedDensity) {
            cachedDensity = density.density
            cachedOutsets = LayerOutsets((reachPx / density.density).dp)
        }
        return cachedOutsets
    }

    /**
     * The whole pixels the layer grows by on its left and top edges. The recorded content shifts by
     * this amount inside the layer, which matters to render effects that read pixel positions.
     */
    fun outsetPx(density: Density): Int = with(density) { outsets(density).left.roundToPx() }

    /** Sets this overflow as the layer's outsets. */
    fun applyTo(scope: GraphicsLayerScope) {
        if (!isNone) scope.outsets = outsets(scope)
    }

    /** Sets this overflow and [morePx] on top of it as the layer's outsets. */
    internal fun applyTo(scope: GraphicsLayerScope, morePx: Float) {
        if (morePx <= 0f) applyTo(scope) else scope.outsets = LayerOutsets(((reachPx + morePx) / scope.density).dp)
    }

    override fun equals(other: Any?): Boolean = other is NodeVisualOverflow && other.px == px && other.reachPx == reachPx

    override fun hashCode(): Int = 31 * px.hashCode() + reachPx.hashCode()

    override fun toString(): String = "NodeVisualOverflow(px=$px, reachPx=$reachPx)"

    companion object {
        /** A node that draws nothing past its frame. */
        val None: NodeVisualOverflow = NodeVisualOverflow(0f)

        /** The overflow of the widest of [nodes] (for example a node at two beats). */
        internal fun of(vararg nodes: NodeSpec?, text: TextReach? = null): NodeVisualOverflow {
            fun widest(text: TextReach?): Float = nodes.maxOf { if (it == null) 0f else nodeOverflowPx(it, text) }
            return fromRawPx(widest(null), if (text == null) 0f else widest(text))
        }

        /**
         * The overflow of the widest state [rawNode] can draw: as authored, as [settledNode], and after
         * each `change` build that sets a stroke, or moves an element in a group, on it or on a node
         * inside it. While a change plays, the settled node is still the one before it, but the stroke
         * is already growing to the one after it.
         */
        internal fun acrossBuilds(rawNode: NodeSpec, settledNode: NodeSpec, text: TextReach? = null): NodeVisualOverflow {
            fun widest(text: TextReach?): Float =
                max(max(nodeOverflowPx(rawNode, text), nodeOverflowPx(settledNode, text)), changedOverflowPx(rawNode, text))
            return fromRawPx(widest(null), if (text == null) 0f else widest(text))
        }

        /** Rounds [raw] and [rawReach] up to whole pixels and adds one pixel for antialiasing. */
        internal fun fromRawPx(raw: Float, rawReach: Float = raw): NodeVisualOverflow {
            fun whole(value: Float): Float = if (value > 0f) ceil(value) + ANTIALIAS_MARGIN_PX else 0f
            return if (raw > 0f || rawReach > 0f) NodeVisualOverflow(whole(raw), whole(max(raw, rawReach))) else None
        }
    }
}

private const val ANTIALIAS_MARGIN_PX = 1f

/**
 * How far [node] draws past its frame at most, on any step, in its own units: strokes, line heads, and content
 * outside a group. The lines of a text that do not fit are not in it.
 */
fun nodeReachPx(node: NodeSpec): Float = NodeVisualOverflow.acrossBuilds(node, node).px

/** Square root of 2: how far a square stroke corner reaches, in half stroke widths. */
private const val SQRT2 = 1.4142135f

/** Compose's default stroke miter limit, in half stroke widths. */
private const val MITER_LIMIT = 4f

/** The keys of a `change` patch that move an element or change its size. */
private val PLACE_KEYS = setOf("frame", "offset", "rotation", "scale", "origin")

/** A reach below this is a rounding error of a turned box that ends exactly on the edge. */
private const val MIN_REACH_PX = 0.01

/**
 * Raw overflow of [node] and its descendants, in drawing pixels. A child's overflow is counted as
 * if the child touched its parent's edge, so the result is safe for any layout. A child that is itself
 * partly outside its container, for example because it is turned, adds that part ([childReachPx]).
 * With [text], the lines of a text that do not fit in its frame count as well.
 */
internal fun nodeOverflowPx(node: NodeSpec, text: TextReach? = null): Float {
    var raw = text?.pastFrame(node)?.coerceAtLeast(0f) ?: 0f
    node.shape?.let { shape ->
        raw = max(raw, strokeOverflowPx(shape.effectiveStroke, minStrokePx = 0.5f, geometry = shape.geometry, heads = shape.drawnHeads))
    }
    for (surface in listOf(node.text?.surface, node.code?.surface, node.stack?.surface, node.row?.surface, node.column?.surface)) {
        raw = max(raw, surfaceStrokeOverflowPx(surface))
    }
    node.connector?.let { connector ->
        // Connectors draw a default 4 px accent stroke and, for most styles, a filled end head.
        val heads = connector.heads ?: LineHeads(HeadStyle.None, HeadStyle.Filled)
        val stroke = connector.effectiveStroke
        // A bend outside two elements at the edge of a container is outside the container too.
        val bend = connectorBendOverflowPx(connector, stroke.width.toFloat().coerceAtLeast(1f))
        raw = max(raw, bend + strokeOverflowPx(stroke, minStrokePx = 1f, geometry = null, heads = heads))
    }
    for (child in node.children) {
        val childOverflow = nodeOverflowPx(child, text)
        raw = max(raw, max(childOverflow, childReachPx(node, child, childOverflow, text)))
    }
    return raw
}

/**
 * How far [child], with [childOverflow] around it, reaches past the frame of its container [parent]. Its
 * place, turn and scale count. A group keeps its size when the author turns or moves an element in it.
 *
 * A row, a column or an `align` places a child without a position, so only its own turn, scale and offset
 * count. A size that only layout knows is at most the room that is left in the container, and the lines of a
 * text that need more run past it.
 */
private fun childReachPx(parent: NodeSpec, child: NodeSpec, childOverflow: Float, text: TextReach?): Float {
    val container = parent.stack ?: parent.row ?: parent.column ?: return 0f
    // A connector and a mark follow other elements, and a loupe fills its container.
    if (container.clip || child.connector != null || child.mark != null || child.loupe != null) return 0f
    val padding = combinePadding(container.padding, container.surface?.padding)
    val position = if (parent.stack != null) child.frame.explicitPosition else null
    val x = if (position != null) padding.left + position.x else 0.0
    val y = if (position != null) padding.top + position.y else 0.0
    val parentW = parent.frame?.w
    val parentH = parent.layoutFrameHeight
    val w = child.frame?.w ?: ((parentW ?: 0.0) - x).coerceAtLeast(0.0)
    val h = child.layoutFrameHeight ?: ((parentH ?: 0.0) - y).coerceAtLeast(0.0)
    val right = parentW.takeIf { position != null } ?: (x + w)
    val bottom = parentH.takeIf { position != null } ?: (y + h)

    val transform = CrossSlideGeometry.nodeLocalTransform(child, x, y, w, h)
    val moreLines = if (child.layoutFrameHeight == null && parentH != null) text?.naturalHeight(child, room = w)?.minus(h) ?: 0.0 else 0.0
    val o = max(childOverflow.toDouble(), moreLines)
    var reach = 0.0
    for (cornerX in doubleArrayOf(-o, w + o)) for (cornerY in doubleArrayOf(-o, h + o)) {
        val corner = transform.mapPoint(cornerX, cornerY)
        reach = maxOf(reach, maxOf(-corner.x, corner.x - right), maxOf(-corner.y, corner.y - bottom))
    }
    return if (reach < MIN_REACH_PX) 0f else reach.toFloat()
}

/** Raw overflow of [node] and its descendants after each of their `change` builds that sets a stroke or a place. */
private fun changedOverflowPx(node: NodeSpec, text: TextReach?): Float {
    var raw = 0f
    for ((index, build) in node.builds.withIndex()) {
        if (build !is Build.Change || !build.set.canReachFurther(node)) continue
        // A patch that does not decode is reported by the deck lint.
        val after = runCatching { JsonMergePatch.resolveNodeAfterBuild(node, index) }.getOrNull() ?: continue
        raw = max(raw, nodeOverflowPx(after, text))
    }
    for (child in node.children) {
        raw = max(raw, changedOverflowPx(child, text))
        for ((index, build) in child.builds.withIndex()) {
            if (build !is Build.Change || PLACE_KEYS.none { it in build.set }) continue
            val after = runCatching { JsonMergePatch.resolveNodeAfterBuild(child, index) }.getOrNull() ?: continue
            raw = max(raw, childReachPx(node, after, nodeOverflowPx(after, text), text))
        }
    }
    return raw
}

/** Whether a `change` patch can make [node] draw further past its frame. A smaller container leaves its children outside. */
private fun JsonObject.canReachFurther(node: NodeSpec): Boolean =
    "shape" in this || "connector" in this || "text" in this || values.any { it is JsonObject && "surface" in it } ||
        ("frame" in this && (node.children.isNotEmpty() || node.text != null))

/** The heads this shape draws. A closed shape keeps its heads, but only a line or a path has ends to draw them on. */
internal val ShapePayload.drawnHeads: LineHeads?
    get() = heads?.takeIf { geometry == ShapeGeometry.Line || geometry is ShapeGeometry.Path }

/**
 * How far a surface stroke reaches past the frame. A solid stroke is a `border`, drawn inside the
 * edge; a dashed one is a round rect centred on the edge, so its outer half sits outside the frame.
 * Keep in step with `applyDocumentSurfaceChrome`.
 */
private fun surfaceStrokeOverflowPx(surface: SurfaceSpec?): Float {
    val stroke = surface?.stroke ?: return 0f
    if (!(stroke.width > 0.0) || stroke.dash.isNullOrEmpty()) return 0f
    val half = stroke.width.toFloat() / 2f
    // Square caps on a dash reach the corner of the stroke's square; a round rect has no joins.
    return if (stroke.cap?.lowercase() == "square") half * SQRT2 else half
}

/**
 * How far a stroke drawn by `drawStrokedPathWithHeads` reaches past the path it follows. Keep in
 * step with that function: its width floor, its head length and its head angle.
 */
private fun strokeOverflowPx(stroke: StrokeSpec?, minStrokePx: Float, geometry: ShapeGeometry?, heads: LineHeads?): Float {
    if (stroke == null || !(stroke.width > 0.0)) return 0f
    val width = stroke.width.toFloat().coerceAtLeast(minStrokePx)
    val half = width / 2f
    val miter = stroke.join?.lowercase() == "miter"
    // A round join reaches half the width. A square cap or a right-angled miter reaches the corner of
    // the stroke's square, and a sharper miter on a free path reaches up to the miter limit.
    var reach = if (miter && (geometry == null || geometry is ShapeGeometry.Path)) half * MITER_LIMIT else half * SQRT2
    val hasHeads = heads != null && (heads.start != HeadStyle.None || heads.end != HeadStyle.None)
    if (hasHeads) {
        // Heads are drawn 26.565 degrees off the line, so each wing is half the head length wide,
        // plus its own stroke. The tip sits on the path's end point, which can be on the frame edge.
        val headLength = deckHeadLengthPx(width)
        reach = max(reach, headLength / 2f + width * 2f)
    }
    return reach
}
