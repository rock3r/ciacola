package dev.sebastiano.ciacola.document

/**
 * The pieces a `chart` node builds in with a chart `by` unit (`series`, `set`, `elementInSeries`,
 * `elementInSet`), shared by the planner, the renderer and lint. See `docs/CHART-DELIVERY.md`.
 *
 * Every unit delivers the axes first, as the [AXES] piece, then the data pieces in [dataPieces]
 * order: one per series (`s<i>`), one per category (`c<j>`), or one per value (`s<i>c<j>`), series
 * by series or category by category. A pie has no axes, so its first piece is a wedge
 * ([DataDelivery.leadPiece]).
 */
object ChartDelivery {

    /** The piece holding the axes, grid lines and labels. A pie has none. */
    const val AXES: String = "axes"

    val UNITS: Set<DeliveryBy> = setOf(DeliveryBy.Series, DeliveryBy.Set, DeliveryBy.ElementInSeries, DeliveryBy.ElementInSet)

    fun isChartUnit(by: DeliveryBy): Boolean = by in UNITS

    /**
     * [node] as it stands when its enter or exit build at [buildIndex] starts: every change before it
     * applied, including earlier changes on the same beat. Enter and exit builds patch nothing, so
     * this is also the node after them. `null` when a patch does not decode (a load error).
     */
    /**
     * True when an exit has played between [node]'s `perBeat` enter at [buildIndex] and its step on
     * [beat]: the exit ends the delivery, so the enter delivers nothing more (a later enter brings the
     * chart back whole or in its own pieces).
     */
    fun deliveryEnded(node: NodeSpec, buildIndex: Int, beat: Int): Boolean {
        val enter = node.builds[buildIndex]
        // Builds play by beat, then list order; a later beat's step plays at the enter's place in the list.
        fun after(b: Build, i: Int, beatOf: Int, index: Int) = b.beat > beatOf || (b.beat == beatOf && i > index)
        return node.builds.withIndex().any { (i, b) -> b is Build.Exit && after(b, i, enter.beat, buildIndex) && !after(b, i, beat, buildIndex) }
    }

    fun nodeAtBuild(node: NodeSpec, buildIndex: Int): NodeSpec? =
        runCatching { JsonMergePatch.resolveNodeAfterBuild(node, buildIndex) }.getOrNull()

    /**
     * The unit [by] delivers on a [type] chart: a line or area draws each series as one shape, so it
     * splits by series only; a pie has one series and a wedge per category, so it splits by category,
     * and `series` keeps the pie whole ([DeliveryBy.Whole]).
     */
    fun effectiveUnit(type: ChartType, by: DeliveryBy): DeliveryBy = when {
        !isChartUnit(by) -> by
        type == ChartType.Line || type == ChartType.Area -> DeliveryBy.Series
        type == ChartType.Pie -> if (by == DeliveryBy.Series) DeliveryBy.Whole else DeliveryBy.Set
        else -> by
    }

    fun seriesAddress(series: Int): String = "s$series"

    fun setAddress(category: Int): String = "c$category"

    fun elementAddress(series: Int, category: Int): String = "s${series}c$category"

    /**
     * The data pieces of [chart] for [by], in delivery order (before any `reverse`), without [AXES].
     * Empty when [by] is not a chart unit or keeps this chart whole. Values that are missing or not
     * finite draw nothing, so element units skip them.
     */
    fun dataPieces(chart: ChartPayload, by: DeliveryBy): List<String> {
        val unit = effectiveUnit(chart.type, by)
        val series = if (chart.type == ChartType.Pie) chart.series.take(1) else chart.series
        val categories = chart.categories.indices
        fun present(s: Int, c: Int) = series[s].values.getOrNull(c)?.isFinite() == true
        return when (unit) {
            DeliveryBy.Series -> series.indices.map(::seriesAddress)
            DeliveryBy.Set -> categories.filter { c -> series.indices.any { s -> present(s, c) } }.map(::setAddress)
            DeliveryBy.ElementInSeries -> series.indices.flatMap { s -> categories.filter { c -> present(s, c) }.map { c -> elementAddress(s, c) } }
            DeliveryBy.ElementInSet -> categories.flatMap { c -> series.indices.filter { s -> present(s, c) }.map { s -> elementAddress(s, c) } }
            else -> emptyList()
        }
    }

    /**
     * Which data pieces (indices into [dataPieces], after `reverse`) a `perBeat` enter build at
     * [buildBeat] delivers on [beat]: one per beat, and every remaining piece on the slide's
     * [lastBeat]. Empty before the build's beat or after its last piece.
     */
    fun stepPieces(buildBeat: Int, beat: Int, lastBeat: Int, pieceCount: Int): IntRange {
        val step = beat - buildBeat
        if (step < 0 || step >= pieceCount) return IntRange.EMPTY
        return if (beat >= lastBeat) step until pieceCount else step..step
    }
}
