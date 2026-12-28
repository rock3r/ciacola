package dev.sebastiano.ciacola.effects

import dev.sebastiano.ciacola.document.ConnectorPayload
import kotlin.math.max
import kotlin.math.min

/** The bend margin of a path built without one: twice the 12 px head of an [ElementConnector]. */
internal const val DEFAULT_CONNECTOR_BEND_MARGIN_PX = 24f

/** The longest pull of a curved line, see [connectorCurvePullPx]. */
private const val MAX_CURVE_PULL_PX = 160f

/** How far a curved line between ends that are [distancePx] apart is pulled away from the side it leaves or arrives on. */
internal fun connectorCurvePullPx(distancePx: Float): Float = (distancePx * 0.42f).coerceIn(28f, MAX_CURVE_PULL_PX)

/**
 * How far past both ends an orthogonal line bends when it leaves and arrives on the same side.
 *
 * The last part of the line is at least this long, and it carries the arrowhead. A filled head covers
 * 0.8 of its length, so twice the length leaves a visible piece of line behind the head. The gap of
 * the connector needs no part in this: the ends have already moved away from their elements by it.
 */
internal fun connectorBendMarginPx(headLengthPx: Float): Float = headLengthPx * 2f

/**
 * The length of the arrowheads, which are as wide as they are long, on a line of [strokePx]. Heads stop
 * growing at 36 px, but a line wider than 24 px would cover such a head, so there it stays half as wide
 * again as the line.
 */
internal fun deckHeadLengthPx(strokePx: Float): Float = max((strokePx * 4.2f).coerceIn(10f, 36f), strokePx * 1.5f)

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
 *
 * A curve whose ends are both pulled the same way goes three quarters of the pull past them. Between two
 * centres it bends sideways instead, and stays below this for ends up to about 1,100 px apart.
 */
internal fun connectorBendOverflowPx(connector: ConnectorPayload, strokePx: Float): Float {
    val style = connectorStyleOf(connector.style)
    if (style != ConnectorStyle.Orthogonal && style != ConnectorStyle.CurvedArrow) return 0f
    val from = connectorAnchorOf(connector.fromAnchor) ?: ConnectorAnchor.Auto
    val to = connectorAnchorOf(connector.toAnchor) ?: ConnectorAnchor.Auto
    val gap = (connector.gap ?: 0.0).toFloat().coerceAtLeast(0f)
    if (style == ConnectorStyle.CurvedArrow) {
        // Two sides on Auto face each other, so the curve stays between them.
        return if (from == ConnectorAnchor.Auto && to == ConnectorAnchor.Auto) 0f else MAX_CURVE_PULL_PX * 0.75f + gap
    }
    val canMatch = when {
        from == ConnectorAnchor.Center || to == ConnectorAnchor.Center -> false
        from == ConnectorAnchor.Auto -> to != ConnectorAnchor.Auto
        else -> to == ConnectorAnchor.Auto || to == from
    }
    if (!canMatch) return 0f
    return connectorBendMarginPx(deckHeadLengthPx(strokePx)) + gap
}
