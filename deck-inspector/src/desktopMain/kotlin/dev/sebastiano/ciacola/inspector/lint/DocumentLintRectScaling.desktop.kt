package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.NodeSpec
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** A container whose own `scale` or `rotation` also moves its children, and its box before both. */
@Immutable
internal data class TransformedContainer(val node: NodeSpec, val bounds: Rect)

/** These containers, outermost first, with [node] inside them when it scales or turns its children. */
internal fun List<TransformedContainer>.plusTransformOf(node: NodeSpec, bounds: Rect): List<TransformedContainer> =
    if (node.isScaled || node.rotation % 360.0 != 0.0) this + TransformedContainer(node, bounds) else this

/**
 * The box around this node as the stage draws it: scaled, then turned, about its `origin`, and then the
 * same for each container that it is in, from the inside out.
 */
internal fun LaidOutNode.drawnBounds(): Rect = drawnBox { it.rotation % 360.0 != 0.0 }

/**
 * The box to compare with other text and with the size of the slide. Around text turned by an odd
 * angle, the drawn box is mostly empty, so only quarter turns count there.
 */
internal fun LaidOutNode.overlapBounds(): Rect = drawnBox { it.rotation % 360.0 != 0.0 && it.rotation % 90.0 == 0.0 }

/** The box around [content], which is inside these containers, as they draw it. */
internal fun List<TransformedContainer>.drawnBounds(content: Rect): Rect {
    if (isEmpty()) return content
    var corners = listOf(content.topLeft, content.topRight, content.bottomLeft, content.bottomRight)
    for (container in asReversed()) corners = corners.map { it.drawnWith(container.node, container.bounds, turned = true) }
    return Rect(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
}

/**
 * How much taller or shorter than its font size this node's text is drawn, with its own scale and those
 * of its containers. With unequal scales the height of the letters counts, as it does for a font size:
 * text squeezed to half its width is still as tall. A turned container can swap the two directions, so
 * this follows an upright line through each transform, from the inside out.
 */
internal fun LaidOutNode.drawnTextScale(): Double {
    var x = 0.0
    var y = 1.0
    for (drawn in listOf(node) + containers.asReversed().map { it.node }) {
        val scaledX = x * (drawn.scale?.scaleX ?: 1.0)
        val scaledY = y * (drawn.scale?.scaleY ?: 1.0)
        val radians = Math.toRadians(drawn.rotation)
        x = scaledX * cos(radians) - scaledY * sin(radians)
        y = scaledX * sin(radians) + scaledY * cos(radians)
    }
    return hypot(x, y)
}

private val NodeSpec.isScaled: Boolean
    get() = scale?.let { it.scaleX != 1.0 || it.scaleY != 1.0 } ?: false

private fun LaidOutNode.drawnBox(turns: (NodeSpec) -> Boolean): Rect {
    var corners = listOf(bounds.topLeft, bounds.topRight, bounds.bottomLeft, bounds.bottomRight)
    fun draw(drawn: NodeSpec, box: Rect) {
        if (drawn.isScaled || turns(drawn)) corners = corners.map { it.drawnWith(drawn, box, turns(drawn)) }
    }
    draw(node, bounds)
    for (container in containers.asReversed()) draw(container.node, container.bounds)
    // A negative scale mirrors an axis, so take the outer edges of the corners.
    return Rect(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
}

/** Where a point of [node], or of its content, is drawn. [box] is the node's box before its transform. */
private fun Offset.drawnWith(node: NodeSpec, box: Rect, turned: Boolean): Offset {
    val pivotX = box.left + box.width * (node.origin?.x?.toFloat() ?: 0.5f)
    val pivotY = box.top + box.height * (node.origin?.y?.toFloat() ?: 0.5f)
    val dx = (x - pivotX) * (node.scale?.scaleX?.toFloat() ?: 1f)
    val dy = (y - pivotY) * (node.scale?.scaleY?.toFloat() ?: 1f)
    if (!turned) return Offset(pivotX + dx, pivotY + dy)
    val radians = Math.toRadians(node.rotation)
    val cosine = cos(radians).toFloat()
    val sine = sin(radians).toFloat()
    return Offset(pivotX + dx * cosine - dy * sine, pivotY + dx * sine + dy * cosine)
}
