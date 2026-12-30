package dev.sebastiano.ciacola.inspector

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.layout.LayoutCoordinates
import kotlin.math.ceil
import kotlin.math.sqrt

/** The length of the straight pieces that stand in for a line, in stage units. */
private const val POINT_STEP = 4f

/** A part of a drawn line: a stroke of [width] along [path], or the filled inside of [path] when [width] is `null`. */
class StageDrawnShape(val path: Path, val width: Float?)

/**
 * The line that a connector draws. The layout box of a connector is its whole container, so the box
 * says nothing about where the line is.
 *
 * [shapes] are the parts that it draws now: the shaft and the arrowheads. They are in the local space
 * of [coordinates], and [stageRoot] is the stage. The line goes through every layer between the two,
 * so it is where the slide shows it.
 */
class StageDrawnLine(
    private val shapes: List<StageDrawnShape>,
    private val coordinates: LayoutCoordinates,
    private val stageRoot: LayoutCoordinates,
) {
    /** Whether the line passes through [area], in stage units. */
    fun touches(area: Rect): Boolean {
        val toStage = toStage() ?: return false
        // In the line's own space the stroke has the same width everywhere. On the stage a scale can
        // make it wider in one direction than in the other.
        val toLocal = Matrix(toStage.values.copyOf()).apply { invert() }
        val corners = listOf(area.topLeft, area.topRight, area.bottomRight, area.bottomLeft).map(toLocal::map)
        val stretch = stretchOf(toStage)
        return shapes.any { shape ->
            val points = pointsOf(shape.path, stretch)
            val distance = (shape.width ?: 0f) / 2f
            // When no edge of a filled shape is in the area, the area is all inside the shape or all outside.
            points.zipWithNext().any { (a, b) -> isNear(a, b, corners, distance) } || (shape.width == null && isInside(corners.first(), points))
        }
    }

    /** Whether every point of the line passes [test], in stage units. `false` when nothing is drawn. */
    fun isAllIn(test: (Offset) -> Boolean): Boolean {
        val toStage = toStage() ?: return false
        val points = shapes.flatMap { pointsOf(it.path, stretchOf(toStage)) }
        return points.isNotEmpty() && points.all { test(toStage.map(it)) }
    }

    /** Maps the line's own space to the stage, or `null` when the stage shows no line. */
    private fun toStage(): Matrix? {
        if (!coordinates.isAttached || !stageRoot.isAttached) return null
        val toStage = Matrix()
        if (runCatching { stageRoot.transformFrom(coordinates, toStage) }.isFailure) return null
        // A 2D point has no depth, so depth must not take part in the inverse either.
        for (i in 0..3) {
            toStage[2, i] = if (i == 2) 1f else 0f
            toStage[i, 2] = if (i == 2) 1f else 0f
        }
        return toStage.takeIf(::isInvertible) // A scale of 0 draws nothing.
    }

    /** At least the largest scale of [m] in any direction, so the pieces are never too long. */
    private fun stretchOf(m: Matrix): Float =
        sqrt(m[0, 0] * m[0, 0] + m[0, 1] * m[0, 1] + m[1, 0] * m[1, 0] + m[1, 1] * m[1, 1])

    private fun pointsOf(path: Path, stretch: Float): List<Offset> {
        val measure = PathMeasure().apply { setPath(path, forceClosed = false) }
        if (measure.length <= 0f) return emptyList()
        val steps = ceil(measure.length * stretch / POINT_STEP).toInt().coerceAtLeast(1)
        return (0..steps).map { i -> measure.getPosition(measure.length * i / steps) }
    }

    /** Whether [point] is inside the closed [outline]: a ray from it crosses the outline an odd number of times. */
    private fun isInside(point: Offset, outline: List<Offset>): Boolean {
        var inside = false
        for (i in outline.indices) {
            val a = outline[i]
            val b = outline[(i + 1) % outline.size]
            if ((a.y > point.y) != (b.y > point.y) && point.x < a.x + (b.x - a.x) * (point.y - a.y) / (b.y - a.y)) inside = !inside
        }
        return inside
    }

    private fun isInvertible(m: Matrix): Boolean {
        val determinant = m[0, 0] * (m[1, 1] * m[3, 3] - m[1, 3] * m[3, 1]) -
            m[0, 1] * (m[1, 0] * m[3, 3] - m[1, 3] * m[3, 0]) +
            m[0, 3] * (m[1, 0] * m[3, 1] - m[1, 1] * m[3, 0])
        return determinant != 0f && determinant.isFinite()
    }

    /** Whether the piece from [a] to [b] touches the convex shape with these [corners], or is at most [distance] away from it. */
    private fun isNear(a: Offset, b: Offset, corners: List<Offset>, distance: Float): Boolean =
        isNear(a, corners, distance) || isNear(b, corners, distance) ||
            corners.indices.any { i ->
                distanceToPiece(corners[i], a, b) <= distance || cross(a, b, corners[i], corners[(i + 1) % corners.size])
            }

    /** Whether the pieces [a]-[b] and [c]-[d] cross each other. */
    private fun cross(a: Offset, b: Offset, c: Offset, d: Offset): Boolean =
        side(a, b, c) * side(a, b, d) < 0f && side(c, d, a) * side(c, d, b) < 0f

    /** Positive when [point] is on one side of the line through [start] and [end], negative on the other. */
    private fun side(start: Offset, end: Offset, point: Offset): Float =
        (end.x - start.x) * (point.y - start.y) - (end.y - start.y) * (point.x - start.x)

    private fun distanceToPiece(point: Offset, start: Offset, end: Offset): Float {
        val piece = end - start
        val toPoint = point - start
        val length2 = piece.getDistanceSquared() // 0 for an area without a width or a height.
        val along = if (length2 == 0f) 0f else ((toPoint.x * piece.x + toPoint.y * piece.y) / length2).coerceIn(0f, 1f)
        return (toPoint - piece * along).getDistance()
    }

    /** Whether [point] is inside the convex shape with these [corners], or at most [distance] away from it. */
    private fun isNear(point: Offset, corners: List<Offset>, distance: Float): Boolean {
        var left = false
        var right = false
        for (i in corners.indices) {
            val start = corners[i]
            val end = corners[(i + 1) % corners.size]
            if (distanceToPiece(point, start, end) <= distance) return true
            val side = side(start, end, point)
            if (side < 0f) left = true
            if (side > 0f) right = true
        }
        return left != right // Inside: on the same side of every edge.
    }
}
