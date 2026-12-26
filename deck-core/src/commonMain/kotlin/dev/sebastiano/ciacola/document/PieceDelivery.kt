package dev.sebastiano.ciacola.document

/**
 * Which `by` units a build can actually split into pieces, shared by the planner, the renderer
 * and lint so all three agree on the fallback.
 *
 * - `paragraph`, `word` and `character` split a `text` node. Layer-tier effects (and `keyboard`)
 *   draw each piece; content effects (`trace`, `sparkle`, `shimmer`, loupe `emerge`/`melt`) and
 *   `lineDraw` paint the whole node.
 * - `child` splits a container's children; every effect but `lineDraw` plays per child. A `loupe` is not
 *   split: its builds move only the lens.
 * - `series`, `set`, `elementInSeries` and `elementInSet` split a `chart` node's axes and data
 *   ([ChartDelivery]) for enter and exit builds with layer-tier effects. A unit the chart type
 *   cannot split as asked falls back ([ChartDelivery.effectiveUnit]); one that keeps it whole
 *   (`series` on a pie) plays on the whole node.
 * - `row`, `column` and `cell` split a `table` node ([TableDelivery]) for enter and exit builds with
 *   layer-tier effects.
 * - Anything else plays on the whole node, with the build's own duration.
 *
 * Character delivery further needs the node's font declared in the deck's `fonts`: without a font
 * resolver it is drawn by word at render time (not decided here).
 */
object PieceDelivery {

    internal val TEXT_UNITS: Set<DeliveryBy> = setOf(DeliveryBy.Paragraph, DeliveryBy.Word, DeliveryBy.Character)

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
                node.kind == NodeKind.Loupe -> "a loupe's builds move its lens, so the children of '${node.id}' cannot play one by one"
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
            in TableDelivery.UNITS -> when {
                node.table == null -> "'by: ${by.serialName()}' splits a table, and '${node.id}' is not a table node"
                isEmphasis -> "table pieces enter and exit; an emphasis plays on the whole table"
                tier == EffectTier.Content || tier == EffectTier.Path -> "'${effect?.id}' paints the whole node and cannot play per piece"
                else -> null
            }
            in TEXT_UNITS -> when {
                node.text == null -> "'by: $unit' splits text, and '${node.id}' is not a text node"
                tier == EffectTier.Content || tier == EffectTier.Path -> "'${effect?.id}' paints the whole node and cannot play per $unit"
                // The repeater presets move the node's `repeat` copies, which only the whole node draws.
                effect?.id in MotionPresetDeclarations.REPEATER_PRESETS ->
                    "'${effect?.id}' moves the node's repeated copies and cannot play per $unit"
                else -> null
            }
            else -> null
        }
    }

    /** True when [by] splits [node] into pieces for [effect]. */
    fun deliversPieces(effect: BuildEffectDeclaration?, by: DeliveryBy, node: NodeSpec, isEmphasis: Boolean = false): Boolean =
        by != DeliveryBy.Whole && unsupportedReason(effect, by, node, isEmphasis) == null

    /**
     * [node] as it is when its [build], at [buildIndex], starts: the node that the pieces of [by] come from.
     * Changes before the build on its beat count, later ones do not. On beat 0, whose changes are the resting
     * state of the slide, they all count. When a change does not decode, this is the node on the build's beat,
     * or on the beat before an exit, and it throws when that does not decode either.
     */
    fun nodeWhenBuildStarts(node: NodeSpec, build: Build, buildIndex: Int, by: DeliveryBy): NodeSpec {
        val started = if (build.beat > 0 || DataDelivery.isDataUnit(by)) ChartDelivery.nodeAtBuild(node, buildIndex) else null
        return started ?: JsonMergePatch.resolveNodeAtBeat(node, if (build is Build.Exit && build.beat > 0) build.beat - 1 else build.beat)
    }

    /**
     * Effects that only change glyphs: letter spacing, a variable axis, substitute glyphs or
     * fonts, or the glyph outline and fill. A whole text node has no glyph pieces, so these
     * effects would draw nothing there (or only fade).
     */
    val GLYPH_EFFECTS: Set<String> = setOf(
        MotionPresetDeclarations.TRACKING_BREATHE,
        MotionPresetDeclarations.AXIS_WAVE,
        MotionPresetDeclarations.AXIS_RISE,
        MotionPresetDeclarations.SCRAMBLE,
        MotionPresetDeclarations.FONT_CYCLE,
        TextGlyphPresetDeclarations.OUTLINE_DRAW,
        TextGlyphPresetDeclarations.AURORA_FILL,
    )

    /**
     * The unit a text build is drawn in when [by] cannot show [effectId], or `null` when [by]
     * already works. A glyph effect on the whole text is drawn by character, with every
     * character on the build's own timing (no stagger). `trackingBreathe` by paragraph is drawn
     * by character too: tracking spreads the pieces of a line, and a paragraph is one piece per
     * line. Each character keeps its paragraph's timing.
     */
    fun glyphDrawUnit(effectId: String?, by: DeliveryBy): DeliveryBy? = when {
        effectId == null -> null
        // The emphasis pack plays letter by letter (or word by word) on whole text too.
        effectId in EmphasisPresetDeclarations.WHOLE_TEXT_UNITS ->
            if (by == DeliveryBy.Whole || by == DeliveryBy.Child) EmphasisPresetDeclarations.WHOLE_TEXT_UNITS[effectId] else null
        effectId !in GLYPH_EFFECTS -> null
        // `by: child` on a text node has no children to split, so it plays on the whole text.
        by == DeliveryBy.Whole || by == DeliveryBy.Child -> DeliveryBy.Character
        by == DeliveryBy.Paragraph && effectId == MotionPresetDeclarations.TRACKING_BREATHE -> DeliveryBy.Character
        else -> null
    }

    /** The unit's name as written in the deck file. */
    private fun DeliveryBy.serialName(): String = name.replaceFirstChar { it.lowercase() }
}
