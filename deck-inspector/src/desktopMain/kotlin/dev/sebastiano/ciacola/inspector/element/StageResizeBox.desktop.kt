package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeDrawTransform
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import kotlin.math.abs
import kotlin.math.hypot

/**
 * A node's [layout] box when a resize starts, and where [node] draws for any other box. [layers] is
 * the transform of its containers at that moment, or `null` when they add none. Nothing here reads
 * the live deck, so a resize does not feed its own result back into the next step.
 */
internal class StageResizeBox(val layout: Rect, val node: NodeSpec, val layers: Affine2D?) {

    /** The map from the node's local box to the stage when it is laid out at [box]. */
    fun toStage(box: Rect): Affine2D {
        val own = NodeDrawTransform.matrix(node, box)
        return if (layers == null) own else layers * own
    }

    fun drawnBounds(box: Rect): Rect = NodeDrawTransform.mappedBounds(toStage(box), box.width, box.height)

    fun turnedQuad(box: Rect): StageQuad? = turnedStageQuadOf(toStage(box), box.width, box.height)
}

/**
 * The box to resize for a node that its container places (by `align`, or in a row or a column) under
 * containers with a transform. The stage measures such a node after those layers, so its measured
 * bounds are neither a position nor a size to write to its `frame`. `null` for any other node.
 */
internal fun DocumentElementInspectorController.measuredResizeBox(nodeId: String): StageResizeBox? {
    val ops = DocumentElementArrangeOps
    val chain = chromeSlide()?.let { ops.findAncestorChain(it.nodes, nodeId) } ?: return null
    val local = alignedBoxInContainer(chain) ?: return null
    val parent = JsonMergePatch.resolveNodeAtBeat(chain[chain.lastIndex - 1], activeBeat)
    val (parentToStage, _) = ops.nodeDrawnStageMap(this, parent.id, stageBoundsProvider, layoutOverride = null) ?: return null
    val (padLeft, padTop) = ops.containerContentInset(parent)
    val origin = ops.parentContentStageOrigin(this, nodeId, document = chromeDocument())
    return StageResizeBox(
        layout = local.translate(origin),
        node = JsonMergePatch.resolveNodeAtBeat(chain.last(), activeBeat),
        layers = parentToStage * Affine2D.translation(padLeft - origin.x, padTop - origin.y),
    )
}

/**
 * Where a point goes when the union box [start] of several elements becomes [next]. Flat lines at the same height
 * have a union without a height. It cannot grow, so nothing changes along that side.
 */
internal class UnionResize(private val start: Rect, private val next: Rect) {
    private val isFlatX = start.width < FLAT_SIDE
    private val isFlatY = start.height < FLAT_SIDE

    val sx: Double = if (isFlatX) 1.0 else next.width.toDouble() / start.width
    val sy: Double = if (isFlatY) 1.0 else next.height.toDouble() / start.height

    fun x(x: Float): Double = if (isFlatX) x.toDouble() else next.left + (x - start.left) * sx

    fun y(y: Float): Double = if (isFlatY) y.toDouble() else next.top + (y - start.top) * sy

    private companion object {
        /** A line turned by 90° is not exactly flat after its transform. */
        const val FLAT_SIDE = 0.01f
    }
}

/**
 * One resize of a multi-selection. It keeps what every node of [startRects] (layout boxes) looked
 * like at the start: create it before the first change of the gesture.
 */
internal class StageGroupResize(private val controller: DocumentElementInspectorController, startRects: Map<String, Rect>) {

    private class Item(val ancestors: List<NodeSpec>, val start: StageResizeBox, val space: ContainerSpace, val isFlowChild: Boolean) {
        val startDrawn: Rect = start.drawnBounds(start.layout)

        /** Whether to place it as a text box, at the height of its text. A row or a column places its children itself. */
        val placesTextBox: Boolean = !isFlowChild && start.node.text?.isTextBox == true
        private val textHeights = HashMap<Double, Double>()

        /** How tall this text box draws at [width], or as tall as at the start without a [measurer]. Each width is measured once. */
        fun textBoxHeight(width: Double, measurer: DocumentTextHeightMeasurer?): Double {
            val startHeight = start.layout.height.toDouble()
            val text = start.node.text
            if (measurer == null || text == null || abs(width - start.layout.width) < 0.01) return startHeight
            return textHeights.getOrPut(width) { measurer.heightAt(text, width) }
        }
    }

    /** As the resize starts: a drag changes neither the text nor its fonts. */
    private val textHeightMeasurer = controller.textHeightMeasurer

    private val items: Map<String, Item> = buildMap {
        val ops = DocumentElementArrangeOps
        val slide = controller.chromeSlide() ?: return@buildMap
        val beat = controller.activeBeat
        // Containers first: what is inside one follows its new box.
        val chains = startRects.keys.mapNotNull { id -> ops.findAncestorChain(slide.nodes, id) }.sortedBy { it.size }
        for (chain in chains) {
            val resolved = chain.map { JsonMergePatch.resolveNodeAtBeat(it, beat) }
            val node = resolved.last()
            val start = controller.measuredResizeBox(node.id) ?: StageResizeBox(
                layout = startRects.getValue(node.id),
                node = node,
                layers = if (ops.isPlacedFromFrame(node, chain)) ops.ancestorLayers(controller, chain, controller.stageBoundsProvider) else null,
            )
            put(node.id, Item(resolved.dropLast(1), start, ContainerSpace.of(slide, beat, node.id), ops.isFlowChild(slide, node.id)))
        }
    }

    /** The layout boxes of the containers of [items] that have a transform, at the start. */
    private val containerLayouts: Map<String, Rect> = items.values.flatMap { it.ancestors }
        .filter { NodeDrawTransform.hasTransform(it) }
        .mapNotNull { anc -> DocumentElementArrangeOps.nodeChromeLayoutBounds(controller, anc.id)?.let { anc.id to it } }
        .toMap()

    val startLayouts: Map<String, Rect> = items.mapValues { it.value.start.layout }

    /** The frame [nodeId] had on the active build at the start, in its container. */
    fun storedFrame(nodeId: String): FrameSpec? = items.getValue(nodeId).start.node.frame

    /** Rounds a position or size of [nodeId] to write (see [ContainerSpace.snap]). */
    fun snapFor(nodeId: String): (Double) -> Double = items.getValue(nodeId).space::snap

    /** The layout box of every node when the drawn union [startUnion] becomes [nextUnion]. */
    fun frames(startUnion: Rect, nextUnion: Rect): Map<String, FrameSpec> {
        val frames = LinkedHashMap<String, FrameSpec>()
        // The new boxes of the nodes whose position is written: the boxes that move what is inside them.
        val moved = HashMap<String, Rect>()
        for ((id, item) in items) {
            val box = StageResizeBox(item.start.layout, item.start.node, layersAfter(item, moved))
            val frame = DocumentElementArrangeOps.groupResizeFrames(
                startUnion = startUnion,
                nextUnion = nextUnion,
                startRects = mapOf(id to box.layout),
                snap = item.space::snap,
                drawnOf = { item.startDrawn },
                layoutFor = { nextDrawn -> layoutFor(item, box, startUnion, nextUnion, nextDrawn) },
            )[id] ?: continue
            frames[id] = frame
            if (!item.isFlowChild) moved[id] = frame.toRect()
        }
        return frames
    }

    private fun layoutFor(item: Item, box: StageResizeBox, startUnion: Rect, nextUnion: Rect, nextDrawn: Rect): Rect {
        if (box.layers == null && !NodeDrawTransform.hasTransform(box.node)) return nextDrawn
        val layout = box.layout
        val m = item.start.toStage(layout)
        if (abs(m.b) < 1e-6 && abs(m.c) < 1e-6) {
            val next = NodeDrawTransform.layoutForDrawn(box::drawnBounds, layout, nextDrawn)
            if (!item.placesTextBox) return next
            val sized = textBoxAt(item, next.width)
            return sized.translate(ContainerSpace(box.layers).toFrame(nextDrawn.topLeft - box.drawnBounds(sized).topLeft))
        }
        // Drawn turned: the node's own sides are not the sides of the union. Each side grows by what
        // the union does along it, and the centre keeps its place in the union.
        val union = UnionResize(startUnion, nextUnion)
        fun resized(side: Float, x: Double, y: Double): Float {
            val drawnPerUnit = hypot(x, y)
            if (drawnPerUnit < 1e-9) return side
            return (side * hypot(x * union.sx, y * union.sy) / drawnPerUnit).coerceAtLeast(minOf(16.0 / drawnPerUnit, side.toDouble())).toFloat()
        }
        val width = resized(layout.width, m.a, m.b)
        val sized = if (item.placesTextBox) {
            textBoxAt(item, width)
        } else {
            Rect(layout.left, layout.top, layout.left + width, layout.top + resized(layout.height, m.c, m.d))
        }
        val centre = Offset(union.x(item.startDrawn.center.x).toFloat(), union.y(item.startDrawn.center.y).toFloat())
        return sized.translate(ContainerSpace(box.layers).toFrame(centre - box.drawnBounds(sized).center))
    }

    /**
     * The start box of the text box [item], [width] wide and as tall as its text then is. The resize writes
     * no height for it, and it turns and scales about a point that depends on the height it really has.
     */
    private fun textBoxAt(item: Item, width: Float): Rect {
        val layout = item.start.layout
        // The width that is written, so the text wraps here as it does on the stage.
        val written = item.space.snap(width.toDouble().coerceAtLeast(1.0))
        val height = item.textBoxHeight(written, textHeightMeasurer)
        return Rect(layout.left, layout.top, layout.left + written.toFloat(), layout.top + height.toFloat())
    }

    /** The transform of [item]'s containers once the selected ones among them have their [moved] boxes. */
    private fun layersAfter(item: Item, moved: Map<String, Rect>): Affine2D? {
        val ancestors = item.ancestors
        if (ancestors.none { it.id in moved } || ancestors.none { it.id in containerLayouts }) return item.start.layers
        var m = Affine2D.Identity
        for (idx in ancestors.indices.reversed()) {
            val anc = ancestors[idx]
            val start = containerLayouts[anc.id] ?: continue
            val carrier = (idx downTo 0).map { ancestors[it].id }.firstOrNull { it in moved }
            val layout = when (carrier) {
                null -> start
                anc.id -> moved.getValue(carrier)
                else -> start.translate(moved.getValue(carrier).topLeft - startLayouts.getValue(carrier).topLeft)
            }
            m = NodeDrawTransform.matrix(anc, layout) * Affine2D.translation(-layout.left.toDouble(), -layout.top.toDouble()) * m
        }
        return m
    }
}
