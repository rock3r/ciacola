package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.explicitPosition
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
