package dev.c5inco.charts.compose

import dev.c5inco.charts.core.ArcNode
import dev.c5inco.charts.core.BarLayout
import dev.c5inco.charts.core.BarMark
import dev.c5inco.charts.core.CartesianChart
import dev.c5inco.charts.core.CategoryAxis
import dev.c5inco.charts.core.ChartScene
import dev.c5inco.charts.core.ChartSpec
import dev.c5inco.charts.core.Edge
import dev.c5inco.charts.core.Node
import dev.c5inco.charts.core.RectKind
import dev.c5inco.charts.core.RectNode
import dev.c5inco.charts.core.RuleNode
import dev.c5inco.charts.core.SceneLayout
import dev.c5inco.charts.core.TextNode

// Ciacola addition, not part of upstream compose-charts (see ../../../../../../README.md).

/**
 * The scene that a change from [from] (the scene of [fromSpec]) to [to] (the scene of [toSpec])
 * starts at. It looks like [from]. The library pairs the nodes of two scenes by key, and grows a node
 * without a pair from the baseline or from twelve o'clock. That is right for an empty chart, but not
 * next to marks that are already there. So here:
 *
 * - a bar and its label keep their category when categories are added, removed or sorted: the library
 *   keys them by position;
 * - a category label that gets another text fades out while the new one fades in, instead of
 *   showing the new text from the first frame;
 * - a new pie slice starts between the slices around it;
 * - a new part of a stacked bar starts on top of the part below it.
 */
internal fun changeStart(from: ChartScene, fromSpec: ChartSpec, to: ChartScene, toSpec: ChartSpec): ChartScene {
    val start = from.followingCategories(fromSpec, toSpec).partingFromOldNames(to)
    val added = when {
        start.marks.any { it is ArcNode } -> newSlices(start, to)
        toSpec.bars()?.layout == BarLayout.Stacked -> newStackParts(start, to)
        else -> emptyList()
    }
    return if (added.isEmpty()) start else start.copy(marks = start.marks + added)
}

private fun ChartSpec.bars(): BarMark? = (this as? CartesianChart)?.marks?.firstNotNullOfOrNull { it as? BarMark }

private fun ChartSpec.categories(): List<String>? = ((this as? CartesianChart)?.x as? CategoryAxis)?.labels

/**
 * Gives the bars, labels and grid lines of this scene the keys that their categories have in [toSpec].
 * Lines and areas pair their points by position, so a change between those keeps its labels in place too.
 */
private fun ChartScene.followingCategories(fromSpec: ChartSpec, toSpec: ChartSpec): ChartScene {
    if (fromSpec.bars() == null && toSpec.bars() == null) return this
    val old = fromSpec.categories() ?: return this
    val new = toSpec.categories() ?: return this
    if (old == new) return this
    val targets = categoryTargets(old, new)
    fun moved(key: String): String {
        val position = key.substringAfterLast(':').toIntOrNull()?.takeIf { it in targets.indices } ?: return key
        val target = targets[position]
        return key.substringBeforeLast(':') + if (target >= 0) ":$target" else ":gone:$position"
    }
    return copy(
        guides = guides.map { if (it is RuleNode && it.key.startsWith("grid-x:")) it.copy(key = moved(it.key)) else it },
        marks = marks.map { if (it is RectNode && it.kind is RectKind.Bar) it.copy(key = moved(it.key)) else it },
        labels = labels.map { if (it is TextNode && it.key.startsWith("tick-x:")) it.copy(key = moved(it.key)) else it },
    )
}

/** Labels that have another text in [to] get a key of their own, so the old text leaves and the new one arrives. */
private fun ChartScene.partingFromOldNames(to: ChartScene): ChartScene {
    val texts = to.labels.filterIsInstance<TextNode>().associate { it.key to it.text }
    fun isRenamed(label: TextNode): Boolean = texts[label.key].let { it != null && it != label.text }
    if (labels.none { it is TextNode && isRenamed(it) }) return this
    return copy(labels = labels.map { if (it is TextNode && isRenamed(it)) it.copy(key = "${it.key}:old") else it })
}

/**
 * Where each of the [old] categories is in [new], or -1. Equal names pair in order. A category that has
 * a new name at the same position is a renamed one, so it stays.
 */
private fun categoryTargets(old: List<String>, new: List<String>): IntArray {
    val places = HashMap<String, ArrayDeque<Int>>()
    new.forEachIndexed { i, name -> places.getOrPut(name) { ArrayDeque() }.addLast(i) }
    val targets = IntArray(old.size) { places[old[it]]?.removeFirstOrNull() ?: -1 }
    val taken = targets.toHashSet()
    for (i in targets.indices) if (targets[i] < 0 && i in new.indices && i !in taken) targets[i] = i
    return targets
}

/** An empty slice for each slice that [to] adds to [start], at the end of the slice before it. */
private fun newSlices(start: ChartScene, to: ChartScene): List<Node> {
    val arcs = start.marks.filterIsInstance<ArcNode>().associateBy { it.key }
    var end = 0f
    return to.marks.filterIsInstance<ArcNode>().mapNotNull { slice ->
        val old = arcs[slice.key]
        if (old != null) end = old.endAngle
        if (old == null) slice.copy(startAngle = end, endAngle = end) else null
    }
}

/**
 * An empty part for each part that [to] adds to a stack of [start], at the end of the part below it.
 * A stack that is new as a whole has none: it grows from the baseline, as in an empty chart.
 */
private fun newStackParts(start: ChartScene, to: ChartScene): List<Node> {
    val old = start.marks.filterIsInstance<RectNode>().filter { it.kind is RectKind.Bar }.associateBy { it.key }
    val baseline = (start.layout as? SceneLayout.Cartesian)?.baseline ?: return emptyList()
    val stacks = to.marks.filterIsInstance<RectNode>().filter { it.kind is RectKind.Bar }.groupBy { (it.kind as RectKind.Bar).datum }
    return stacks.values.flatMap { parts ->
        val column = parts.firstNotNullOfOrNull { old[it.key] }?.bounds ?: return@flatMap emptyList()
        // Gains stack up from the baseline and losses stack down from it.
        parts.groupBy { (it.kind as RectKind.Bar).base }.flatMap { (base, side) ->
            var end = baseline
            side.mapNotNull { part ->
                val before = old[part.key]
                if (before != null) end = if (base == Edge.Top) before.bounds.bottom else before.bounds.top
                if (before == null) part.copy(bounds = column.copy(top = end, bottom = end)) else null
            }
        }
    }
}
