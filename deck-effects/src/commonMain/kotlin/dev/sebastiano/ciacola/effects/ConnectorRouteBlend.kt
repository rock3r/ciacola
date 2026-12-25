package dev.sebastiano.ciacola.effects

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Builds the line of a connector on its way from one pair of ends to another. The line is a start, two
 * points between and an end: the control points of a curve, or the corners of an orthogonal line. All
 * four blend, so nothing jumps when the line leaves its elements by another side.
 *
 * The points follow the routes of [buildConnectorPath], so the blend starts and ends on the lines that
 * the slide draws at rest. Keep the two in step. One instance serves one connector: it reuses its
 * arrays from frame to frame.
 */
internal class ConnectorRouteBlend {
    private val fromPoints = FloatArray(POINT_VALUES)
    private val toPoints = FloatArray(POINT_VALUES)

    /** Writes the line that is [share] of the way from [from] to [to] into [destination]. */
    fun build(
        from: ConnectorEndpoints,
        to: ConnectorEndpoints,
        share: Float,
        style: ConnectorStyle,
        bendMarginPx: Float,
        destination: Path,
    ) {
        destination.reset()
        val p = fromPoints
        putRoute(from, style, bendMarginPx, p)
        putRoute(to, style, bendMarginPx, toPoints)
        for (i in p.indices) p[i] += (toPoints[i] - p[i]) * share
        if (hypot(p[6] - p[0], p[7] - p[1]) < 1e-3f) return

        destination.moveTo(p[0], p[1])
        when (style) {
            ConnectorStyle.Line, ConnectorStyle.Arrow -> destination.lineTo(p[6], p[7])
            ConnectorStyle.CurvedArrow, ConnectorStyle.TreeEdge -> destination.cubicTo(p[2], p[3], p[4], p[5], p[6], p[7])
            ConnectorStyle.Orthogonal -> {
                destination.lineTo(p[2], p[3])
                destination.lineTo(p[4], p[5])
                destination.lineTo(p[6], p[7])
            }
        }
    }

    private fun putRoute(endpoints: ConnectorEndpoints, style: ConnectorStyle, bendMarginPx: Float, into: FloatArray) {
        val (start, end, sNorm, eNorm) = endpoints
        val dx = end.x - start.x
        val dy = end.y - start.y
        put(into, 0, start.x, start.y)
        put(into, 3, end.x, end.y)
        when (style) {
            // A straight line has no points between its ends.
            ConnectorStyle.Line, ConnectorStyle.Arrow -> Unit
            ConnectorStyle.CurvedArrow -> {
                val pull = (hypot(dx, dy) * 0.42f).coerceIn(28f, 160f)
                if (sNorm != Offset.Zero) put(into, 1, start.x + sNorm.x * pull, start.y + sNorm.y * pull)
                else put(into, 1, start.x + dx * 0.35f - dy * 0.14f, start.y + dy * 0.35f + dx * 0.14f)
                if (eNorm != Offset.Zero) put(into, 2, end.x + eNorm.x * pull, end.y + eNorm.y * pull)
                else put(into, 2, start.x + dx * 0.65f - dy * 0.14f, start.y + dy * 0.65f + dx * 0.14f)
            }
            ConnectorStyle.Orthogonal -> when {
                abs(sNorm.x) > 0.5f && abs(eNorm.x) > 0.5f ->
                    putCrossingAtX(into, connectorBend(start.x, end.x, sNorm.x, eNorm.x, bendMarginPx), start, end)
                abs(sNorm.y) > 0.5f && abs(eNorm.y) > 0.5f ->
                    putCrossingAtY(into, connectorBend(start.y, end.y, sNorm.y, eNorm.y, bendMarginPx), start, end)
                // One corner: both points between are on it.
                abs(sNorm.x) > 0.5f -> { put(into, 1, end.x, start.y); put(into, 2, end.x, start.y) }
                else -> { put(into, 1, start.x, end.y); put(into, 2, start.x, end.y) }
            }
            ConnectorStyle.TreeEdge ->
                if (abs(sNorm.x) > 0.5f || (sNorm == Offset.Zero && abs(dx) >= abs(dy))) {
                    putCrossingAtX(into, (start.x + end.x) * 0.5f, start, end)
                } else {
                    putCrossingAtY(into, (start.y + end.y) * 0.5f, start, end)
                }
        }
    }

    private fun putCrossingAtX(into: FloatArray, x: Float, start: Offset, end: Offset) {
        put(into, 1, x, start.y)
        put(into, 2, x, end.y)
    }

    private fun putCrossingAtY(into: FloatArray, y: Float, start: Offset, end: Offset) {
        put(into, 1, start.x, y)
        put(into, 2, end.x, y)
    }

    private fun put(into: FloatArray, point: Int, x: Float, y: Float) {
        into[point * 2] = x
        into[point * 2 + 1] = y
    }

    private companion object {
        /** An x and a y for each of the four points. */
        const val POINT_VALUES = 8
    }
}
