package dev.c5inco.charts.compose

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import dev.c5inco.charts.core.ArcNode
import dev.c5inco.charts.core.AreaNode
import dev.c5inco.charts.core.ChartScene
import dev.c5inco.charts.core.DotNode
import dev.c5inco.charts.core.LineNode
import dev.c5inco.charts.core.Node
import dev.c5inco.charts.core.RectKind
import dev.c5inco.charts.core.RectNode

// Ciacola addition, not part of upstream compose-charts (see ../../../../../../README.md).

/**
 * The colours of the marks during a change from the marks [from] to the marks [to].
 *
 * A mark has the number of a palette colour, which is the place of its series or slice in the chart.
 * The library gives a mark that stays its new number from the first frame. So when the first series
 * goes away, every other one would jump to the colour of the one before it. Here a mark that stays
 * blends from its old colour in [fromPalette] to its new one in [toPalette], one that goes away keeps
 * its old colour, and a new one has its new colour. When every mark that stays keeps its number, only
 * the palette can differ, and the colours switch halfway.
 */
internal class ChartChangeColors(from: List<Node>, to: List<Node>, fromPalette: List<Color>, private val toPalette: List<Color>) {
    private val before: Map<String, Color> = colorsOf(from, fromPalette)
    private val after: Map<String, Color> = colorsOf(to, toPalette)

    /** False when the library already paints every mark in the right colour. */
    private val changes: Boolean = from.any { node ->
        val slot = node.paletteSlot ?: return@any false
        before[node.key] != (after[node.key] ?: toPalette.at(slot))
    }

    /** Whether a mark that stays gets another number. */
    private val moves: Boolean = to.associate { it.key to it.paletteSlot }.let { slots ->
        from.any { it.key in slots && it.paletteSlot != slots[it.key] }
    }

    /** [scene], a moment of the change at [share] of the way, and [style], with the colours for that moment. */
    fun at(scene: ChartScene, style: ChartStyle, share: Float): Pair<ChartScene, ChartStyle> {
        if (!changes || share >= 1f || scene.marks.isEmpty()) return scene to style
        // Each mark gets a palette colour of its own.
        val blend = if (moves) share else if (share < 0.5f) 0f else 1f
        val palette = scene.marks.map { colorOf(it, blend) }
        return scene.copy(marks = scene.marks.mapIndexed { i, mark -> mark.withPaletteSlot(i) }) to style.copy(palette = palette)
    }

    private fun colorOf(mark: Node, blend: Float): Color {
        val old = before[mark.key]
        val new = after[mark.key]
        return when {
            old == null || old == new -> new ?: toPalette.at(mark.paletteSlot ?: 0)
            new == null -> old
            else -> lerp(old, new, blend)
        }
    }
}

private fun List<Color>.at(slot: Int): Color = this[Math.floorMod(slot, size)]

private fun colorsOf(marks: List<Node>, palette: List<Color>): Map<String, Color> =
    marks.mapNotNull { mark -> mark.paletteSlot?.let { mark.key to palette.at(it) } }.toMap()

/** The number of the palette colour of a mark, or null for a node that has none. */
private val Node.paletteSlot: Int?
    get() = when (this) {
        is RectNode -> (kind as? RectKind.Bar)?.color
        is LineNode -> color
        is AreaNode -> color
        is DotNode -> color
        is ArcNode -> color
        else -> null
    }

private fun Node.withPaletteSlot(slot: Int): Node = when (this) {
    is RectNode -> (kind as? RectKind.Bar)?.let { copy(kind = it.copy(color = slot)) } ?: this
    is LineNode -> copy(color = slot)
    is AreaNode -> copy(color = slot)
    is DotNode -> copy(color = slot)
    is ArcNode -> copy(color = slot)
    else -> this
}
