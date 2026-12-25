package dev.sebastiano.ciacola.effects

import dev.sebastiano.ciacola.document.ConnectorPayload
import kotlin.math.max
import kotlin.math.min

/** The bend margin of a path built without one: twice the 12 px head of an [ElementConnector]. */
internal const val DEFAULT_CONNECTOR_BEND_MARGIN_PX = 24f

/**
 * How far past both ends an orthogonal line bends when it leaves and arrives on the same side.
 *
 * The last part of the line is at least this long, and it carries the arrowhead. A filled head covers
 * 0.8 of its length, so twice the length leaves a visible piece of line behind the head. The gap of
 * the connector needs no part in this: the ends have already moved away from their elements by it.
 */
internal fun connectorBendMarginPx(headLengthPx: Float): Float = headLengthPx * 2f

/** The length of the arrowheads that a deck connector draws with a line of [strokePx]. */
internal fun deckHeadLengthPx(strokePx: Float): Float = (strokePx * 4.2f).coerceIn(10f, 36f)

/**
 * Where an orthogonal line between two ends on the same axis crosses from one to the other. [start] and
 * [end] are the coordinates of the ends on that axis, and the normals point away from the elements.
 *
 * With both normals in the same direction, the crossing is [marginPx] past the end that lies further
 * in that direction, so the line stays outside both elements. Else it is halfway between the ends.
 */
internal fun connectorBend(start: Float, end: Float, startNormal: Float, endNormal: Float, marginPx: Float): Float = when {
    startNormal > 0f && endNormal > 0f -> max(start, end) + marginPx
    startNormal < 0f && endNormal < 0f -> min(start, end) - marginPx
    else -> (start + end) * 0.5f
}

/**
 * How far the bend of [connector] can lie past the elements it joins, `0` when it bends between them.
 * A side on Auto depends on where the elements are, so it counts as one that can match the other side.
 */
internal fun connectorBendOverflowPx(connector: ConnectorPayload, strokePx: Float): Float {
    if (connectorStyleOf(connector.style) != ConnectorStyle.Orthogonal) return 0f
    val from = connectorAnchorOf(connector.fromAnchor) ?: ConnectorAnchor.Auto
    val to = connectorAnchorOf(connector.toAnchor) ?: ConnectorAnchor.Auto
    val canMatch = when {
        from == ConnectorAnchor.Center || to == ConnectorAnchor.Center -> false
        from == ConnectorAnchor.Auto -> to != ConnectorAnchor.Auto
        else -> to == ConnectorAnchor.Auto || to == from
    }
    if (!canMatch) return 0f
    return connectorBendMarginPx(deckHeadLengthPx(strokePx)) + (connector.gap ?: 0.0).toFloat().coerceAtLeast(0f)
}
