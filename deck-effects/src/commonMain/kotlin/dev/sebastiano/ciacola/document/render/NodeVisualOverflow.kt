package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.HeadStyle
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LineHeads
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.effectiveStroke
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
 * centred stroke, a miter corner, a line head. Every layer that a build or an opacity can promote to
 * an offscreen buffer passes this overflow to [applyTo], so the buffer grows by [px] on each side.
 * The overflow does not change how the node draws at full opacity: an opaque layer draws straight
 * to its parent, without an offscreen buffer.
 *
 * The [LayerOutsets] value is cached per density, so a layer block reads it every frame without
 * allocating.
 */
@Stable
class NodeVisualOverflow internal constructor(val px: Float) {
    private var cachedDensity: Float = Float.NaN
    private var cachedOutsets: LayerOutsets = LayerOutsets.Zero

    /** True when the node draws nothing past its frame. */
    val isNone: Boolean get() = px <= 0f

    /** The outsets for a layer drawn at [density]: [px] on each side. */
    fun outsets(density: Density): LayerOutsets {
        if (isNone) return LayerOutsets.Zero
        if (density.density != cachedDensity) {
            cachedDensity = density.density
            cachedOutsets = LayerOutsets((px / density.density).dp)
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

    override fun equals(other: Any?): Boolean = other is NodeVisualOverflow && other.px == px

    override fun hashCode(): Int = px.hashCode()

    override fun toString(): String = "NodeVisualOverflow(px=$px)"

    companion object {
        /** A node that draws nothing past its frame. */
        val None: NodeVisualOverflow = NodeVisualOverflow(0f)

        /** The overflow of the widest of [nodes] (for example a node at two beats). */
        fun of(vararg nodes: NodeSpec?): NodeVisualOverflow {
            var raw = 0f
            for (node in nodes) {
                if (node != null) raw = max(raw, nodeOverflowPx(node))
            }
            return fromRawPx(raw)
        }

        /**
         * The overflow of the widest state [rawNode] can draw: as authored, as [settledNode], and after
         * each `change` build that sets a stroke, on it or on a node inside it. While a change plays, the
         * settled node is still the one before it, but the stroke is already growing to the one after it.
         */
        internal fun acrossBuilds(rawNode: NodeSpec, settledNode: NodeSpec): NodeVisualOverflow =
            fromRawPx(max(max(nodeOverflowPx(rawNode), nodeOverflowPx(settledNode)), changedOverflowPx(rawNode)))

        /** Rounds [raw] up to whole pixels and adds one pixel for antialiasing. */
        internal fun fromRawPx(raw: Float): NodeVisualOverflow =
            if (!(raw > 0f)) None else NodeVisualOverflow(ceil(raw) + ANTIALIAS_MARGIN_PX)
    }
}

private const val ANTIALIAS_MARGIN_PX = 1f

/** Square root of 2: how far a square stroke corner reaches, in half stroke widths. */
private const val SQRT2 = 1.4142135f

/** Compose's default stroke miter limit, in half stroke widths. */
private const val MITER_LIMIT = 4f

/**
 * Raw overflow of [node] and its descendants, in drawing pixels. A child's overflow is counted as
 * if the child touched its parent's edge, so the result is safe for any layout.
 */
internal fun nodeOverflowPx(node: NodeSpec): Float {
    var raw = 0f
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
        raw = max(raw, nodeOverflowPx(child))
    }
    return raw
}

/** Raw overflow of [node] and its descendants after each of their `change` builds that sets a stroke. */
private fun changedOverflowPx(node: NodeSpec): Float {
    var raw = 0f
    for ((index, build) in node.builds.withIndex()) {
        if (build !is Build.Change || !build.set.setsStroke()) continue
        // A patch that does not decode is reported by the deck lint.
        val after = runCatching { JsonMergePatch.resolveNodeAfterBuild(node, index) }.getOrNull() ?: continue
        raw = max(raw, nodeOverflowPx(after))
    }
    for (child in node.children) raw = max(raw, changedOverflowPx(child))
    return raw
}

/** Whether a `change` patch can make the node draw further past its frame. */
private fun JsonObject.setsStroke(): Boolean =
    "shape" in this || "connector" in this || values.any { it is JsonObject && "surface" in it }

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
