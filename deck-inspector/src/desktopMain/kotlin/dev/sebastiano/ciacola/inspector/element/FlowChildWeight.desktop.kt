package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.math.abs

/** The size of a child that its `weight` sets: along the row or the column that holds it. */
internal enum class WeightedSide { Width, Height }

/** The size of [child], as one build shows it, that its `weight` sets in [parent], or `null` when it sets none. */
internal fun weightedSide(parent: NodeSpec?, child: NodeSpec): WeightedSide? = when {
    parent == null || (child.weight ?: 0.0) <= 0.0 -> null
    parent.row != null -> WeightedSide.Width
    parent.column != null -> WeightedSide.Height
    else -> null
}

/** The container that holds [nodeId] directly on this slide, or `null` for an element of the slide itself. */
internal fun SlideSpec.parentOf(nodeId: String): NodeSpec? =
    DocumentElementArrangeOps.findAncestorChain(nodes, nodeId)?.let { it.getOrNull(it.lastIndex - 1) }

/** The size of [nodeId] on [slide] that its `weight` sets on [beat]. A build can change the weight. */
internal fun weightedSideOf(slide: SlideSpec?, nodeId: String, beat: Int): WeightedSide? {
    val chain = slide?.let { DocumentElementArrangeOps.findAncestorChain(it.nodes, nodeId) } ?: return null
    val parent = chain.getOrNull(chain.lastIndex - 1) ?: return null
    return weightedSide(parent, JsonMergePatch.resolveNodeAtBeat(chain.last(), beat))
}

/**
 * [weightedSideOf] as the size of a level box around [nodeId] on the stage: a quarter turn swaps width and
 * height. At any other angle each side of the box changes both sizes, so there is none.
 */
internal fun DocumentElementInspectorController.weightedStageSideOf(nodeId: String): WeightedSide? {
    val slide = chromeSlide() ?: return null
    val side = weightedSideOf(slide, nodeId, activeBeat) ?: return null
    val toStage = CrossSlideGeometry.computeDocumentLinearTransform(slide, nodeId, activeBeat) ?: return side
    fun isNone(vararg parts: Double) = parts.all { abs(it) < LEVEL_SLACK }
    return when {
        isNone(toStage.b, toStage.c) -> side
        isNone(toStage.a, toStage.d) -> if (side == WeightedSide.Width) WeightedSide.Height else WeightedSide.Width
        else -> null
    }
}

/** What the W or the H field edits, see [sizeFieldOf]. */
internal class SizeField(
    val targets: List<EditTarget>,
    val enabled: Boolean = true,
    /** Replaces the usual tooltip of the field. */
    val tooltip: String? = null,
    /** Whether Reset takes the size itself away, so the weight sets it again. */
    val resetClears: Boolean = false,
)

/**
 * What the field for [side] edits when [targets] are selected. A child whose `weight` sets that size is
 * left out, and with no other element the field is disabled.
 *
 * A child can also have a size of its own there, from a file or an earlier edit. The renderer then keeps
 * the child's share of the container and draws the child at its own size, so that size does count: the
 * field stays enabled to change it, and Reset clears it.
 */
internal fun DocumentElementInspectorController.sizeFieldOf(targets: List<EditTarget>, side: WeightedSide): SizeField {
    val weighted = targets.filterTo(HashSet()) { weightedSideOf(activeSlide(), it.id, activeBeat) == side }
    if (weighted.isEmpty()) return SizeField(targets)
    val editable = targets.filter { it !in weighted || it.resolved.ownSize(side) != null }
    val (name, container) = if (side == WeightedSide.Width) "Width" to "row" else "Height" to "column"
    return when {
        editable.isEmpty() -> SizeField(targets, enabled = false, tooltip = "$name is set by the weight in the parent $container")
        editable.all { it in weighted } ->
            SizeField(editable, tooltip = "$name (stage units), in place of the one from the weight. Reset clears it.", resetClears = true)
        else -> SizeField(editable)
    }
}

private fun NodeSpec.ownSize(side: WeightedSide): Double? = if (side == WeightedSide.Width) frame?.w else frame?.h
