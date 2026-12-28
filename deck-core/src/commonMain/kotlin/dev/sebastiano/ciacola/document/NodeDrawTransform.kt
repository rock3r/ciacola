package dev.sebastiano.ciacola.document

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LayoutCoordinates
import dev.sebastiano.ciacola.inspector.layoutBoundsOf

/**
 * The transform the renderer applies to a node's own layer, and the bounds it draws.
 *
 * The renderer lays a node out at its frame, then draws it through one graphics layer: `offset` as
 * a translation, then `rotation` and `scale` about `origin` (the centre when unset). Studio chrome
 * (selection outline, resize handles, hit testing, marquee, smart guides, and review targets) must
 * use the same transform, or it outlines the layout frame instead of what the audience sees.
 * Every chrome call site goes through this object.
 *
 * The matrix is [CrossSlideGeometry.nodeLocalTransform], which Magic Move also uses, so there is
 * one definition of a node's own transform.
 */
object NodeDrawTransform {

    /** Whether [node] draws through a transform other than the identity. */
    fun hasTransform(node: NodeSpec): Boolean {
        val sx = node.scale?.scaleX ?: 1.0
        val sy = node.scale?.scaleY ?: 1.0
        val ox = node.offset?.x ?: 0.0
        val oy = node.offset?.y ?: 0.0
        return sx != 1.0 || sy != 1.0 || node.rotation % 360.0 != 0.0 || ox != 0.0 || oy != 0.0
    }

    /** The transform that maps [node]'s layout rect [layout] to where it draws, in the space of [layout]. */
    fun matrix(node: NodeSpec, layout: Rect): Affine2D = CrossSlideGeometry.nodeLocalTransform(
        node = node,
        x = layout.left.toDouble(),
        y = layout.top.toDouble(),
        w = layout.width.toDouble(),
        h = layout.height.toDouble(),
    )

    /**
     * The axis-aligned bounds of what [node] draws when it is laid out at [layout] (same space).
     *
     * With [content] (see [NodeContentExtent]), only that part of the box from its top-left corner
     * is drawn. The transform still pivots about the full [layout] box, as the renderer's layer
     * does, and only the corners of the drawn part are mapped through it.
     */
    fun drawnBounds(node: NodeSpec, layout: Rect, content: Size? = null): Rect {
        val drawn = NodeContentExtent.clip(Rect(0f, 0f, layout.width, layout.height), content)
        if (!hasTransform(node)) return drawn.translate(layout.left, layout.top)
        return mappedBounds(matrix(node, layout), drawn.width, drawn.height)
    }

    /**
     * The layout rect whose drawn bounds are [drawn], where [forward] maps a layout rect to the
     * bounds it draws at (for example [drawnBounds], or the same through ancestor layers).
     *
     * Resize handles sit on the drawn bounds, so a handle drag gives new drawn bounds and this maps
     * them back to the authored frame: the size divides by the scale, and the position moves so
     * the `origin` lands where the drawn rect needs it. Each axis is solved on its own from the
     * linear map [forward] makes around [reference]. That is exact without rotation; a rotated node
     * couples the axes, so its handles follow the pointer only approximately.
     */
    fun layoutForDrawn(forward: (Rect) -> Rect, reference: Rect, drawn: Rect): Rect {
        val base = forward(reference)
        // Probe steps as large as the rect keep the slopes precise in Float at stage coordinates.
        val stepX = reference.width.coerceAtLeast(1f)
        val stepY = reference.height.coerceAtLeast(1f)
        val dx = forward(reference.translate(stepX, 0f))
        val dw = forward(Rect(reference.left, reference.top, reference.right + stepX, reference.bottom))
        val dy = forward(reference.translate(0f, stepY))
        val dh = forward(Rect(reference.left, reference.top, reference.right, reference.bottom + stepY))
        val (x, w) = solveAxis(
            dLdX = (dx.left - base.left) / stepX, dLdW = (dw.left - base.left) / stepX,
            dRdX = (dx.right - base.right) / stepX, dRdW = (dw.right - base.right) / stepX,
            needL = drawn.left - base.left, needR = drawn.right - base.right,
            fallbackScale = base.width / reference.width,
        )
        val (y, h) = solveAxis(
            dLdX = (dy.top - base.top) / stepY, dLdW = (dh.top - base.top) / stepY,
            dRdX = (dy.bottom - base.bottom) / stepY, dRdW = (dh.bottom - base.bottom) / stepY,
            needL = drawn.top - base.top, needR = drawn.bottom - base.bottom,
            fallbackScale = base.height / reference.height,
        )
        val left = reference.left + x
        val top = reference.top + y
        return Rect(left, top, left + reference.width + w, top + reference.height + h)
    }

    /** [layoutForDrawn] for [node]'s own layer only. */
    fun layoutForDrawn(node: NodeSpec, drawn: Rect): Rect =
        if (!hasTransform(node)) drawn else layoutForDrawn({ drawnBounds(node, it) }, drawn, drawn)

    /** Solves the 2 × 2 system for one axis: the position and size change that moves both drawn edges as needed. */
    private fun solveAxis(
        dLdX: Float,
        dLdW: Float,
        dRdX: Float,
        dRdW: Float,
        needL: Float,
        needR: Float,
        fallbackScale: Float,
    ): Pair<Float, Float> {
        val det = dLdX * dRdW - dLdW * dRdX
        if (kotlin.math.abs(det) < 1e-6f) {
            val s = fallbackScale.takeIf { it.isFinite() && it > 1e-6f } ?: 1f
            return needL / s to (needR - needL) / s
        }
        return (needL * dRdW - dLdW * needR) / det to (dLdX * needR - needL * dRdX) / det
    }

    /**
     * The bounds in [root] of what [node] draws, given [coordinates] taken before the node's own
     * graphics layer (where `onPlaced` modifiers ahead of it in the chain sit). Ancestor layers are
     * already in [coordinates]; this adds the node's own layer by mapping the four corners of its
     * transformed box. With a `null` [node] it is the plain layout bounding box.
     *
     * With [content] (see [NodeContentExtent]), the box is first clipped to the part the node draws
     * in. The node's own transform still uses its full box, as the renderer's layer does.
     */
    fun drawnBoundsIn(
        root: LayoutCoordinates,
        coordinates: LayoutCoordinates,
        node: NodeSpec?,
        content: Size? = null,
    ): Rect {
        val boxW = coordinates.size.width.toFloat()
        val boxH = coordinates.size.height.toFloat()
        if ((node == null || !hasTransform(node)) && content == null) return root.layoutBoundsOf(coordinates)
        val clipped = NodeContentExtent.clip(Rect(0f, 0f, boxW, boxH), content)
        val w = clipped.width
        val h = clipped.height
        val m = if (node != null && hasTransform(node)) matrix(node, Rect(0f, 0f, boxW, boxH)) else Affine2D.Identity
        val corners = listOf(m.mapPoint(0.0, 0.0), m.mapPoint(w.toDouble(), 0.0), m.mapPoint(0.0, h.toDouble()), m.mapPoint(w.toDouble(), h.toDouble()))
            .map { root.localPositionOf(coordinates, Offset(it.x.toFloat(), it.y.toFloat())) }
        return Rect(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
    }

    /**
     * The axis-aligned bounds of a `width × height` box at the origin after [m]. A nested node
     * passes the product of its ancestors' [matrix] and its own, so the bounds follow every layer.
     */
    fun mappedBounds(m: Affine2D, width: Float, height: Float): Rect {
        val w = width.toDouble()
        val h = height.toDouble()
        val corners = listOf(m.mapPoint(0.0, 0.0), m.mapPoint(w, 0.0), m.mapPoint(0.0, h), m.mapPoint(w, h))
        return Rect(
            corners.minOf { it.x }.toFloat(),
            corners.minOf { it.y }.toFloat(),
            corners.maxOf { it.x }.toFloat(),
            corners.maxOf { it.y }.toFloat(),
        )
    }
}
