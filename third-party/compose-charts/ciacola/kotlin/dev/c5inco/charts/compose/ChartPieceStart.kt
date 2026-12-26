package dev.c5inco.charts.compose

import dev.c5inco.charts.core.ArcKind
import dev.c5inco.charts.core.ArcNode
import dev.c5inco.charts.core.Bounds
import dev.c5inco.charts.core.ChartScene
import dev.c5inco.charts.core.Edge
import dev.c5inco.charts.core.Node
import dev.c5inco.charts.core.RectKind
import dev.c5inco.charts.core.RectNode
import dev.c5inco.charts.core.SceneMotion

// Ciacola addition, not part of upstream compose-charts (see ../../../../../../README.md).

/**
 * Where the pieces of [chart] grow from. [groupOf] names the marks that grow together.
 *
 * The library opens every pie slice from twelve o'clock and every bar from the baseline. That is right
 * when a whole pie or a whole stack grows at once. When its slices or parts grow at different times,
 * each would sweep over the ones that are already there. So then a slice opens at its own start angle,
 * and a part of a stack grows from its own end nearest the baseline, next to the part below it.
 *
 * This depends only on where the marks end up. So the order of the pieces does not matter, and a piece
 * that leaves goes back the same way.
 */
internal class ChartPieceStarts(chart: ChartScene, groupOf: (Node) -> String) {
    /** The pies and stacks whose marks do not all grow together. */
    private val split: Set<Any> = chart.marks
        .groupBy(::wholeOf)
        .filter { (whole, marks) -> whole != null && marks.distinctBy(groupOf).size > 1 }
        .keys.filterNotNullTo(HashSet())

    /** The scene that [piece], some of the chart's nodes, grows from. */
    fun startOf(piece: ChartScene): ChartScene {
        val start = SceneMotion.enter(piece)
        if (split.isEmpty()) return start
        return start.copy(marks = piece.marks.zip(start.marks) { mark, entering -> if (wholeOf(mark) in split) emptyInPlace(mark) else entering })
    }
}

/** One side of a stacked bar: gains and losses stack up apart. [from] and [to] are its sides across the value axis. */
private data class StackSide(val datum: Int, val base: Edge, val from: Float, val to: Float)

/** The pie or stack that [mark] is a part of, or null. A bar with a place of its own is a stack of one part. */
private fun wholeOf(mark: Node): Any? = when (mark) {
    is ArcNode -> mark.kind as? ArcKind.Slice
    is RectNode -> (mark.kind as? RectKind.Bar)?.let { bar ->
        when (bar.base) {
            Edge.Top, Edge.Bottom -> StackSide(bar.datum, bar.base, mark.bounds.left, mark.bounds.right)
            Edge.Left, Edge.Right -> StackSide(bar.datum, bar.base, mark.bounds.top, mark.bounds.bottom)
        }
    }
    else -> null
}

private fun emptyInPlace(mark: Node): Node = when (mark) {
    is ArcNode -> mark.copy(endAngle = mark.startAngle)
    is RectNode -> (mark.kind as? RectKind.Bar)?.let { mark.copy(bounds = mark.bounds.onto(it.base)) } ?: mark
    else -> mark
}

/** These bounds collapsed onto their [edge]. */
private fun Bounds.onto(edge: Edge): Bounds = when (edge) {
    Edge.Top -> copy(bottom = top)
    Edge.Bottom -> copy(top = bottom)
    Edge.Left -> copy(right = left)
    Edge.Right -> copy(left = right)
}
