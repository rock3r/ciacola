package dev.sebastiano.ciacola.document

/**
 * Which `by` units a build can actually split into pieces, shared by the planner, the renderer
 * and lint so all three agree on the fallback.
 *
 * - `paragraph`, `word` and `character` split a `text` node. Layer-tier effects (and `keyboard`)
 *   draw each piece; content effects (`trace`, `sparkle`, `shimmer`, loupe `emerge`/`melt`) and
 *   `lineDraw` paint the whole node.
 * - `child` splits a container's children; every effect but `lineDraw` plays per child.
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
    fun unsupportedReason(effect: BuildEffectDeclaration?, by: DeliveryBy, node: NodeSpec): String? {
        if (by == DeliveryBy.Whole) return null
        val unit = by.name.lowercase()
        val tier = effect?.tier
        return when (by) {
            DeliveryBy.Child -> when {
                node.children.isEmpty() -> "'by: $unit' needs child nodes, and '${node.id}' has none"
                tier == EffectTier.Path -> "'${effect?.id}' traces a path and cannot play per child"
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
    fun deliversPieces(effect: BuildEffectDeclaration?, by: DeliveryBy, node: NodeSpec): Boolean =
        by != DeliveryBy.Whole && unsupportedReason(effect, by, node) == null
}
