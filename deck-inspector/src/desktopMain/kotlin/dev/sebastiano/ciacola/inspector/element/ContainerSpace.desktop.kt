package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeDrawTransform
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.inspector.document.snapHalfUnit
import dev.sebastiano.ciacola.inspector.stageAncestorIdsOf
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * The space a node's `frame` is written in, seen from the stage: [linear] is the scale and rotation
 * its containers draw it through, or `null` when they add none. The node's own transform is not
 * part of it, because the renderer places the node before it applies that one.
 */
internal class ContainerSpace(private val linear: Affine2D?) {

    /**
     * The move of the `frame` (and of the drag preview, which the renderer applies in the same
     * space) that moves the node by [drawn] on the stage. No move when a container is scaled to 0:
     * nothing in it can follow the pointer.
     */
    fun toFrame(drawn: Offset): Offset {
        val m = linear ?: return drawn
        val det = m.a * m.d - m.b * m.c
        if (abs(det) < 1e-9) return Offset.Zero
        return Offset(
            ((m.d * drawn.x - m.c * drawn.y) / det).toFloat(),
            ((m.a * drawn.y - m.b * drawn.x) / det).toFloat(),
        )
    }

    /** Whether the containers mirror what they draw: a turn inside them then shows the other way round. */
    val mirrors: Boolean get() = linear != null && linear.a * linear.d - linear.b * linear.c < 0.0

    /**
     * Rounds a position or a size to write: to half units, as everywhere, or to thousandths under a scale or
     * rotation. There a half unit is not a half unit on the stage: in a container at scale 4, a
     * 1-unit nudge is a quarter unit, which half units would round to a double step or to none.
     */
    fun snap(value: Double): Double = if (linear == null) snapHalfUnit(value) else (value * 1000.0).roundToLong() / 1000.0

    companion object {
        /** The space of a node on [slide] at [beat]: its containers' transforms on that build. */
        fun of(slide: SlideSpec?, beat: Int, nodeId: String): ContainerSpace {
            if (slide == null) return ContainerSpace(null)
            val parentId = stageAncestorIdsOf(slide.nodes, nodeId).lastOrNull() ?: return ContainerSpace(null)
            val m = CrossSlideGeometry.computeDocumentLinearTransform(slide, parentId, beat) ?: return ContainerSpace(null)
            // A full turn leaves only floating-point noise.
            val identity = abs(m.a - 1.0) < 1e-9 && abs(m.b) < 1e-9 && abs(m.c) < 1e-9 && abs(m.d - 1.0) < 1e-9
            return ContainerSpace(if (identity) null else m)
        }
    }
}

/**
 * How far [nodeId]'s layout box ([DocumentElementArrangeOps.nodeChromeLayoutBounds]) moves when a
 * drag moves [movedId], the node itself or one of its containers, by [drawn] on the stage. A box
 * placed from its frame moves with the frame; a measured one is already in stage coordinates.
 */
internal fun DocumentElementInspectorController.layoutMoveOf(nodeId: String, drawn: Offset, movedId: String = nodeId): Offset {
    val slide = chromeSlide() ?: return drawn
    val chain = DocumentElementArrangeOps.findAncestorChain(slide.nodes, nodeId) ?: return drawn
    val node = JsonMergePatch.resolveNodeAtBeat(chain.last(), activeBeat)
    if (!DocumentElementArrangeOps.isPlacedFromFrame(node, chain)) return drawn
    return ContainerSpace.of(slide, activeBeat, movedId).toFrame(drawn)
}

/**
 * The box of [chain]'s last node inside its container's content box, before the container's layers,
 * for a node with no full position of its own (its container aligns it) under containers with a
 * transform. Its measured stage bounds already include those layers, so they are no position to
 * write to its `frame`. `null` when the frame or the measured bounds can be used as they are, or
 * when the layers cannot be inverted.
 */
internal fun DocumentElementInspectorController.alignedBoxInContainer(chain: List<NodeSpec>): Rect? {
    if (chain.size < 2) return null
    val ops = DocumentElementArrangeOps
    val provider = stageBoundsProvider
    val node = JsonMergePatch.resolveNodeAtBeat(chain.last(), activeBeat)
    if (ops.isPlacedFromFrame(node, chain)) return null
    val layout = ops.nodeChromeLayoutBounds(this, node.id, provider) ?: return null
    val (nodeToStage, size) = ops.measuredLocalMap(this, chain, node, layout, provider) ?: return null
    node.frame.explicitPosition?.let { return Rect(Offset(it.x.toFloat(), it.y.toFloat()), size) }

    val parent = JsonMergePatch.resolveNodeAtBeat(chain[chain.lastIndex - 1], activeBeat)
    val (m, _) = ops.nodeDrawnStageMap(this, parent.id, provider, layoutOverride = null) ?: return null
    val det = m.a * m.d - m.b * m.c
    if (abs(det) < 1e-9) return null
    val corner = nodeToStage.mapPoint(0.0, 0.0)
    val dx = corner.x - m.tx
    val dy = corner.y - m.ty
    val (padLeft, padTop) = ops.containerContentInset(parent)
    val left = (m.d * dx - m.c * dy) / det - padLeft
    val top = (m.a * dy - m.b * dx) / det - padTop
    return Rect(Offset(left.toFloat(), top.toFloat()), size)
}

/**
 * What the containers around a node do to it: [contentOrigin] is where the content box of the nearest
 * one starts before any container's transform, and [layers] is the product of those transforms on the
 * stage, or `null` when there are none.
 */
internal class ContainerPlacement(val contentOrigin: Offset, val layers: Affine2D?)

/** The [ContainerPlacement] of [chain]'s last node at [beat], walking its containers from the outermost one. */
internal fun containerPlacement(
    chain: List<NodeSpec>,
    beat: Int,
    stageBoundsProvider: ((String) -> Rect?)?,
): ContainerPlacement {
    var x = 0.0
    var y = 0.0
    var layers: Affine2D? = null
    for (idx in 0 until chain.lastIndex) {
        val container = JsonMergePatch.resolveNodeAtBeat(chain[idx], beat)
        val frame = container.frame
        // A row or a column places its children itself and ignores their frame.x and frame.y.
        val inFlow = idx > 0 && (chain[idx - 1].row != null || chain[idx - 1].column != null)
        val frameX = if (inFlow) null else frame?.x
        val frameY = if (inFlow) null else frame?.y
        val outerLayers = layers
        val measured by lazy(LazyThreadSafetyMode.NONE) {
            stageBoundsProvider?.invoke(container.id)?.let { boxBeforeLayers(it, outerLayers, frame) }
        }
        x = if (frameX != null) x + frameX else measured?.left?.toDouble() ?: x
        y = if (frameY != null) y + frameY else measured?.top?.toDouble() ?: y
        if (NodeDrawTransform.hasTransform(container) && (frame != null || measured != null)) {
            val w = frame?.w ?: measured?.width?.toDouble() ?: DocumentElementArrangeOps.DEFAULT_W
            val h = frame?.h ?: measured?.height?.toDouble() ?: DocumentElementArrangeOps.DEFAULT_H
            // The container's layer, as a map of the stage about the container's own layout box.
            val box = Rect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())
            val layer = NodeDrawTransform.matrix(container, box) * Affine2D.translation(-box.left.toDouble(), -box.top.toDouble())
            layers = if (outerLayers == null) layer else outerLayers * layer
        }
        val (padLeft, padTop) = DocumentElementArrangeOps.containerContentInset(container)
        x += padLeft
        y += padTop
    }
    return ContainerPlacement(Offset(x.toFloat(), y.toFloat()), layers)
}

/** The frame that layout uses: a height stored on a text box is left out (see [layoutFrameHeight]). */
internal val NodeSpec.layoutFrame: FrameSpec? get() = frame?.copy(h = layoutFrameHeight)

/**
 * The layout box that [layers] draws at the stage bounds [measured]. A known size in [frame] is kept.
 * Returns [measured] when there are no layers, or when they cannot be inverted.
 */
internal fun boxBeforeLayers(measured: Rect, layers: Affine2D?, frame: FrameSpec?): Rect {
    if (layers == null) return measured
    val det = layers.a * layers.d - layers.b * layers.c
    if (abs(det) < 1e-9) return measured
    val frameW = frame?.w
    val frameH = frame?.h
    val (w, h) = if (frameW != null && frameH != null) {
        frameW to frameH
    } else {
        DocumentElementArrangeOps.unlayeredSize(layers, measured.width.toDouble(), measured.height.toDouble(), frameW, frameH) ?: return measured
    }
    // The centre of a box draws at the centre of its bounds, also when it is turned.
    val dx = measured.center.x - layers.tx
    val dy = measured.center.y - layers.ty
    val left = (layers.d * dx - layers.c * dy) / det - w / 2.0
    val top = (layers.a * dy - layers.b * dx) / det - h / 2.0
    return Rect(left.toFloat(), top.toFloat(), (left + w).toFloat(), (top + h).toFloat())
}

/**
 * The box for a copy of [chain]'s last node outside its containers: the node's own size, centred on
 * the place where they draw it. `null` when they have no transform, so its layout box is that place.
 */
internal fun DocumentElementInspectorController.boxOutsideContainers(chain: List<NodeSpec>): Rect? {
    val ops = DocumentElementArrangeOps
    val provider = stageBoundsProvider
    val layers = ops.ancestorLayers(this, chain, provider) ?: return null
    val node = JsonMergePatch.resolveNodeAtBeat(chain.last(), activeBeat)
    val layout = ops.nodeChromeLayoutBounds(this, node.id, provider) ?: return null
    val size = ops.measuredLocalMap(this, chain, node, layout, provider)?.second ?: layout.size
    val center = if (ops.isPlacedFromFrame(node, chain)) {
        layers.mapPoint(layout.center.x.toDouble(), layout.center.y.toDouble()).let { Offset(it.x.toFloat(), it.y.toFloat()) }
    } else {
        layout.center // Measured on the stage: it is already where the containers draw it.
    }
    return Rect(center - Offset(size.width / 2f, size.height / 2f), size)
}
