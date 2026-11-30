package dev.sebastiano.ciacola.document

/**
 * Which `by` units a build can actually split into pieces, shared by the planner, the renderer
 * and lint so all three agree on the fallback.
 *
 * - `paragraph`, `word` and `character` split a `text` node. Layer-tier effects (and `keyboard`)
 *   draw each piece; content effects (`trace`, `sparkle`, `shimmer`, loupe `emerge`/`melt`) and
 *   `lineDraw` paint the whole node.
 * - `child` splits a container's children; every effect but `lineDraw` plays per child.
 * - `series`, `set`, `elementInSeries` and `elementInSet` split a `chart` node's axes and data
 *   ([ChartDelivery]) for enter and exit builds with layer-tier effects. A unit the chart type
 *   cannot split as asked falls back ([ChartDelivery.effectiveUnit]); one that keeps it whole
 *   (`series` on a pie) plays on the whole node.
 * - Anything else plays on the whole node, with the build's own duration.
 *
 * Character delivery further needs the node's font declared in the deck's `fonts`: without a font
 * resolver it is drawn by word at render time (not decided here).
 */
object PieceDelivery {

    private val TEXT_UNITS: Set<DeliveryBy> = setOf(DeliveryBy.Paragraph, DeliveryBy.Word, DeliveryBy.Character)

    /**
     * Why [by] cannot deliver pieces of [node] with [effect], or `null` when it can (or when [by] is
     * `whole`). An unknown effect ([effect] `null`) is judged by the node alone.
     */
    fun unsupportedReason(effect: BuildEffectDeclaration?, by: DeliveryBy, node: NodeSpec, isEmphasis: Boolean = false): String? {
        if (by == DeliveryBy.Whole) return null
        val unit = by.name.lowercase()
        val tier = effect?.tier
        return when (by) {
            DeliveryBy.Child -> when {
                node.children.isEmpty() -> "'by: $unit' needs child nodes, and '${node.id}' has none"
                tier == EffectTier.Path -> "'${effect?.id}' traces a path and cannot play per child"
                else -> null
            }
            in ChartDelivery.UNITS -> when {
                node.chart == null -> "'by: ${by.serialName()}' splits a chart, and '${node.id}' is not a chart node"
                isEmphasis -> "chart pieces enter and exit; an emphasis plays on the whole chart"
                tier == EffectTier.Content || tier == EffectTier.Path -> "'${effect?.id}' paints the whole node and cannot play per piece"
                ChartDelivery.effectiveUnit(node.chart.type, by) == DeliveryBy.Whole -> "a pie has one series, so 'by: ${by.serialName()}' keeps it whole"
                else -> null
            }
            in TEXT_UNITS -> when {
                node.text == null -> "'by: $unit' splits text, and '${node.id}' is not a text node"
                tier == EffectTier.Content || tier == EffectTier.Path -> "'${effect?.id}' paints the whole node and cannot play per $unit"
                else -> null
            }
            else -> null
        }
    }

    /** True when [by] splits [node] into pieces for [effect]. */
    fun deliversPieces(effect: BuildEffectDeclaration?, by: DeliveryBy, node: NodeSpec, isEmphasis: Boolean = false): Boolean =
        by != DeliveryBy.Whole && unsupportedReason(effect, by, node, isEmphasis) == null

    /** The unit's name as written in the deck file. */
    private fun DeliveryBy.serialName(): String = name.replaceFirstChar { it.lowercase() }
}
