package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.document.isWidthlessTextBox
import dev.sebastiano.ciacola.document.parseBoxAlignment
import dev.sebastiano.ciacola.document.render.combinePadding
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos

/**
 * The resize handles of [nodeId] whose own edges move when it gets larger, or `null` when all of them do.
 *
 * A row or a column decides where its child goes, so a new size moves the edges that the layout leaves
 * free: with everything at the start, only the right and the bottom one. A handle on another edge would
 * change the size on the far side. When both edges move, as for a centred child, both keep their handles.
 * A corner needs both of its edges. An element of the slide or of a stack keeps every handle.
 *
 * With [turned], the handles sit on the element's own sides (see [StageTurnedFrame]). Otherwise they sit
 * on the sides of its box on the stage, and a mirrored container swaps them.
 */
internal fun DocumentElementInspectorController.handlesWithMovingEdges(nodeId: String, turned: Boolean): Set<StageResizeHandle>? {
    val slide = chromeSlide() ?: return null
    val chain = DocumentElementArrangeOps.findAncestorChain(slide.nodes, nodeId) ?: return null
    if (!DocumentElementArrangeOps.isFlowChild(slide, nodeId)) return null
    val toStage = CrossSlideGeometry.computeDocumentLinearTransform(slide, nodeId, activeBeat) ?: return null
    // A skewed element has its handles on the level box around it, and those follow no edge of its own.
    if (!turned && (abs(toStage.b) > LEVEL_SLACK || abs(toStage.c) > LEVEL_SLACK)) return null

    val (startX, endX) = movingEdges(chain, WeightedSide.Width)
    val (startY, endY) = movingEdges(chain, WeightedSide.Height)
    val swapX = !turned && toStage.a < 0.0
    val swapY = !turned && toStage.d < 0.0
    return StageResizeHandle.entries.filterTo(HashSet()) { handle ->
        fun moves(side: Int, start: Boolean, end: Boolean, swap: Boolean) = side == 0 || if ((side < 0) != swap) start else end
        moves(handle.localDirX, startX, endX, swapX) && moves(handle.localDirY, startY, endY, swapY)
    }
}

/** Whether the start and the end edge of [chain]'s last node move outwards on the stage when it grows along [axis]. */
private fun DocumentElementInspectorController.movingEdges(chain: List<NodeSpec>, axis: WeightedSide): Pair<Boolean, Boolean> {
    val node = resolved(chain.last())
    val (turn, scale, origin) = node.ownTransform(axis)
    val outward = startShares(chain, axis).map { share ->
        // The element turns and scales about its origin, which the new size moves by this much.
        val pivot = (origin - share) * turn
        val size = abs(scale)
        val side = if (scale < 0.0) -pivot else pivot
        (size * origin - side) to (size * (1.0 - origin) + side)
    }
    val least = LEAST_MOVE * abs(scale)
    return outward.any { it.first > least } to outward.any { it.second > least }
}

/**
 * How far the start edge of [chain]'s last node moves back in its container for each unit that the node
 * grows along [axis]: 0 when that edge stays, 1 when the end edge stays, 0.5 when both move alike. The
 * renderer's layout decides it. There are two values when growing and shrinking differ, or when the
 * stage has not measured what decides.
 */
private fun DocumentElementInspectorController.startShares(chain: List<NodeSpec>, axis: WeightedSide): List<Double> {
    val node = resolved(chain.last())
    val parent = chain.getOrNull(chain.lastIndex - 1)?.let { resolved(it) }
    val flow = parent?.let { it.row ?: it.column }
    if (parent == null || flow == null) {
        // The slide and a stack put it at its position, or align it.
        val share = if (node.frame.explicitPosition != null) 0.0 else boxAlignShare(node.align ?: parent?.stack?.alignItems, axis)
        return listOf(share)
    }
    val parentChain = chain.dropLast(1)
    val inner = sizeAlong(parentChain, axis)?.let { it - flow.paddingAlong(axis) }
    val own = sizeAlong(chain, axis)
    val hugs = hugsContent(parent, axis)
    val siblings = flow.children.map { resolved(it) }
    val index = siblings.indexOfFirst { it.id == node.id }.coerceAtLeast(0)
    fun sizeOf(sibling: NodeSpec): Double? = sizeAlong(parentChain + sibling, axis)

    val mainAxis = if (parent.row != null) WeightedSide.Width else WeightedSide.Height
    if (axis != mainAxis) {
        // Larger than its container: the renderer centres it there.
        if (inner != null && own != null && own > inner + SIZE_SLACK) return listOf(0.5)
        val aligned = listOf(flowShare(flow.alignItems))
        if (!hugs) return aligned
        // The container is as large as its largest child, and grows with that one only.
        val others = siblings.filter { it.id != node.id }.map { sizeOf(it) }
        val largest = others.filterNotNull().maxOrNull()
        return when {
            others.isEmpty() -> containerShares(parentChain, axis)
            own == null || largest == null || null in others || abs(own - largest) <= SIZE_SLACK -> containerShares(parentChain, axis) + aligned
            own > largest -> containerShares(parentChain, axis)
            else -> aligned
        }
    }

    val justify = flow.justify?.lowercase()
    val gap = if (justify in SPACE_MODES) 0.0 else flow.gap ?: 0.0
    fun List<NodeSpec>.fixedSize(): Double? = filterNot { it.hasWeight }.map { sizeOf(it) ?: return null }.sum()
    // Each child gets the space that those before it leave. A larger one is centred in that space.
    val before = siblings.take(index).fixedSize()
    if (inner != null && own != null && before != null && own > inner - before - gap * index + SIZE_SLACK) return listOf(0.5)
    val free = siblings.fixedSize()?.let { used -> inner?.let { it - used - gap * siblings.lastIndex } }
    val isFull = free != null && free < -SIZE_SLACK
    val weights = siblings.sumOf { if (it.hasWeight) it.weight ?: 0.0 else 0.0 }
    return when {
        // The children after it give way.
        isFull -> listOf(0.0)
        // The children with a weight share what is left, so those before it move it back.
        weights > 0.0 -> listOf(siblings.take(index).sumOf { if (it.hasWeight) it.weight ?: 0.0 else 0.0 } / weights)
        hugs -> containerShares(parentChain, axis)
        else -> {
            val placed = when (justify) {
                "spacebetween" -> if (siblings.size > 1) index.toDouble() / siblings.lastIndex else 0.0
                "spacearound" -> (index + 0.5) / siblings.size
                "spaceevenly" -> (index + 1.0) / (siblings.size + 1.0)
                else -> flowShare(justify)
            }
            // Exactly full: it grows into the children after it, and shrinks as the container places it.
            if (free != null && free <= SIZE_SLACK) listOf(0.0, placed) else listOf(placed)
        }
    }
}

/** [startShares] of a container that grows with its child, seen along the container's own axis, after its turn and scale. */
private fun DocumentElementInspectorController.containerShares(chain: List<NodeSpec>, axis: WeightedSide): List<Double> {
    val (turn, scale, origin) = resolved(chain.last()).ownTransform(axis)
    return startShares(chain, axis).map { share -> if (abs(scale) < LEVEL_SLACK) share else origin - (origin - share) * turn / scale }
}

/** Whether [container] is as large as what it holds along [axis]: neither a size of its own nor a `weight` sets it. */
private fun DocumentElementInspectorController.hugsContent(container: NodeSpec, axis: WeightedSide): Boolean =
    container.ownSizeAlong(axis) == null && weightedSideOf(chromeSlide(), container.id, activeBeat) != axis

/** What the layout can change along one side of the stage while elements are resized. */
internal class ResizeReflow {
    /** Elements that can move, with everything in them. */
    val moved = HashSet<String>()

    /** Containers that can grow with what is resized. Some of what they hold can stay where it is. */
    val grown = HashSet<String>()

    /** Elements that can change size: a `weight` gives them, or a container around them, what the resized ones leave. */
    val shared = HashSet<String>()
}

/** What the rows and columns around [ids] change along each side of the stage while those elements are resized. */
internal fun DocumentElementInspectorController.resizeReflow(ids: Set<String>): Map<WeightedSide, ResizeReflow> {
    val bySide = WeightedSide.entries.associateWith { ResizeReflow() }
    val nodes = chromeSlide()?.nodes ?: return bySide
    for (id in ids) {
        val chain = DocumentElementArrangeOps.findAncestorChain(nodes, id) ?: continue
        // Under a turn, a side of the element is not the same side of the stage: what changes counts for both.
        val isLevel = chain.all { abs(resolved(it).rotation % 180.0) < LEVEL_SLACK }
        for (side in WeightedSide.entries) {
            addReflow(chain, side, if (isLevel) listOf(bySide.getValue(side)) else bySide.values.toList())
        }
    }
    return bySide
}

/** Adds to [into] what changes along [axis] when [chain]'s last node grows, up to the first container that keeps its size. */
private fun DocumentElementInspectorController.addReflow(chain: List<NodeSpec>, axis: WeightedSide, into: List<ResizeReflow>) {
    var child = chain
    while (child.size > 1) {
        val parentChain = child.dropLast(1)
        val parent = resolved(parentChain.last())
        // A stack gives each child its own place.
        val flow = parent.row ?: parent.column ?: return
        val siblings = flow.children.map { resolved(it) }
        val index = siblings.indexOfFirst { it.id == child.last().id }
        val hugs = hugsContent(parent, axis)
        val isMainAxis = axis == if (parent.row != null) WeightedSide.Width else WeightedSide.Height
        // The largest child sets the height of a row. When that is another one, the resize changes nothing around it.
        if (hugs && !isMainAxis && hasLargerSibling(child, siblings, axis)) return
        // Across the row, they only move when the container grows and does not take them along by their own alignment.
        val stayAcross = !hugs || containerShares(parentChain, axis).all { isSameShare(it, flowShare(flow.alignItems)) }
        fun stays(i: Int, sibling: NodeSpec): Boolean = when {
            !isMainAxis -> stayAcross
            // Its size changes too.
            sibling.hasWeight -> false
            // The share of the sibling tells how far the space that is lost before it moves it back. The new size
            // pushes those after the element by one whole unit, so they stay when they move back by as much.
            else -> startShares(parentChain + sibling, axis).all { isSameShare(it, if (i < index) 0.0 else 1.0) }
        }
        val moved = siblings.filterIndexed { i, sibling -> i != index && !stays(i, sibling) }
        val shared = if (isMainAxis) siblings.filterIndexed { i, sibling -> i != index && sibling.hasWeight } else emptyList()
        for (reflow in into) {
            moved.mapTo(reflow.moved) { it.id }
            for (sibling in shared) addFlexible(sibling, axis, reflow.shared)
        }
        // Children with a weight already take all the space there is.
        if (!hugs || (isMainAxis && siblings.any { it.hasWeight })) return
        for (reflow in into) reflow.grown += parent.id
        child = parentChain
    }
}

/** Adds [node] and what it holds to [into], without those that keep their size along [axis] in any space. */
private fun DocumentElementInspectorController.addFlexible(node: NodeSpec, axis: WeightedSide, into: MutableSet<String>) {
    if (node.ownSizeAlong(axis) != null || node.hugsTextAlong(axis)) return
    into += node.id
    for (child in node.children) addFlexible(resolved(child), axis, into)
}

/** Whether one of [siblings], the children of its container, is larger than [chain]'s last node along [axis], as far as sizes are known. */
private fun DocumentElementInspectorController.hasLargerSibling(chain: List<NodeSpec>, siblings: List<NodeSpec>, axis: WeightedSide): Boolean {
    val own = sizeAlong(chain, axis) ?: return false
    return siblings.any { sibling ->
        sibling.id != chain.last().id && (sizeAlong(chain.dropLast(1) + sibling, axis) ?: 0.0) > own + SIZE_SLACK
    }
}

private fun isSameShare(a: Double, b: Double): Boolean = abs(a - b) < LEVEL_SLACK

private fun DocumentElementInspectorController.resolved(node: NodeSpec): NodeSpec = JsonMergePatch.resolveNodeAtBeat(node, activeBeat)

/** The size of [chain]'s last node along [axis] before any transform: its own, or what the stage measured. */
private fun DocumentElementInspectorController.sizeAlong(chain: List<NodeSpec>, axis: WeightedSide): Double? {
    val ops = DocumentElementArrangeOps
    val node = resolved(chain.last())
    node.ownSizeAlong(axis)?.let { return it }
    if (stageBoundsProvider?.invoke(node.id) == null) return null
    val layout = ops.nodeChromeLayoutBounds(this, node.id) ?: return null
    val size = ops.measuredLocalMap(this, chain, node, layout, stageBoundsProvider)?.second ?: layout.size
    return (if (axis == WeightedSide.Width) size.width else size.height).toDouble()
}

private fun NodeSpec.ownSizeAlong(axis: WeightedSide): Double? = layoutFrame?.let { if (axis == WeightedSide.Width) it.w else it.h }

/**
 * Whether this is a text box as large as its text along [axis], whatever space there is. A box with a
 * `weight` takes its share instead. A box is as tall as its text, and without a width it is one line.
 */
private fun NodeSpec.hugsTextAlong(axis: WeightedSide): Boolean =
    !hasWeight && if (axis == WeightedSide.Width) isWidthlessTextBox else text?.isTextBox == true

private val NodeSpec.hasWeight: Boolean get() = (weight ?: 0.0) > 0.0

/** The cosine of the node's turn, and its scale and origin along [axis]. */
private fun NodeSpec.ownTransform(axis: WeightedSide): Triple<Double, Double, Double> {
    val isWidth = axis == WeightedSide.Width
    return Triple(
        cos(rotation * PI / 180.0),
        (if (isWidth) scale?.scaleX else scale?.scaleY) ?: 1.0,
        (if (isWidth) origin?.x else origin?.y) ?: 0.5,
    )
}

private fun ContainerPayload.paddingAlong(axis: WeightedSide): Double {
    val pad = combinePadding(padding, surface?.padding)
    return if (axis == WeightedSide.Width) pad.left + pad.right else pad.top + pad.bottom
}

/** The share for an `alignItems` or `justify` value of a row or a column. Like the renderer, it reads any other value as the start. */
private fun flowShare(value: String?): Double = when (value?.lowercase()) {
    "center" -> 0.5
    "end", "right", "bottom" -> 1.0
    else -> 0.0
}

private fun boxAlignShare(align: String?, axis: WeightedSide): Double {
    val place = parseBoxAlignment(align).align(IntSize.Zero, IntSize(2, 2), LayoutDirection.Ltr)
    return (if (axis == WeightedSide.Width) place.x else place.y) / 2.0
}

private val SPACE_MODES = setOf("spacebetween", "spacearound", "spaceevenly")

/** An edge that moves by less than this part of the drag counts as one that stays. */
private const val LEAST_MOVE = 0.1

/** Sizes this close, in stage units, are the same: the renderer lays out in whole pixels. */
private const val SIZE_SLACK = 1.0
internal const val LEVEL_SLACK = 1e-6
