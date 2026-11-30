package dev.sebastiano.ciacola.document.render

import dev.c5inco.charts.compose.PieceArrival
import dev.c5inco.charts.core.ArcNode
import dev.c5inco.charts.core.DotNode
import dev.c5inco.charts.core.Node
import dev.c5inco.charts.core.AreaNode
import dev.c5inco.charts.core.LineNode
import dev.c5inco.charts.core.RectKind
import dev.c5inco.charts.core.RectNode
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.ChartDelivery
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PieceDelivery
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.effects.v2.BuildEffects

/**
 * A chart node part-way through one or more piece builds ([ChartDelivery]), arriving as [arrival].
 * Each part splits the chart in its own unit and gives each of its pieces a progress (0 hidden, 1 in
 * place); a mark is drawn at the lowest progress any part gives the piece it belongs to, so a partial
 * delivery `by: series` and an exit `by: set` mask each other mark by mark.
 */
internal class ChartPieces private constructor(val arrival: PieceArrival, private val parts: List<Part>) {
    private class Part(val unit: DeliveryBy, val progress: (String) -> Float)

    /** The delivery units of the parts, which decide how marks group ([keyOf]). */
    val units: List<DeliveryBy> get() = parts.map { it.unit }

    /** A mark's progress: the lowest its parts give it. */
    fun progressOf(node: Node): Float = parts.minOf { it.progress(chartPieceOf(node, it.unit)) }

    /** The progress of the marks grouped under [key] ([keyOf]). */
    fun progressOfKey(key: String): Float {
        val pieces = key.split(KEY_SEPARATOR)
        return parts.indices.minOf { parts[it].progress(pieces[it]) }
    }

    /** These pieces drawn no further in than [other] allows, mark by mark. */
    fun within(other: ChartPieces?): ChartPieces = if (other == null) this else ChartPieces(arrival, parts + other.parts)

    companion object {
        private const val KEY_SEPARATOR = '|'

        /** Groups marks that every part of a [units] mask splits alike, so each group draws at one progress. */
        fun keyOf(node: Node, units: List<DeliveryBy>): String = units.joinToString(KEY_SEPARATOR.toString()) { chartPieceOf(node, it) }

        /**
         * Pieces at the progresses in [map]. A piece the map leaves out is hidden, unless [planned] is
         * given and does not name it: a piece the build never planned (one a later `change` added) is
         * in place.
         */
        fun of(unit: DeliveryBy, arrival: PieceArrival, map: Map<String, Float>, planned: Set<String>? = null) =
            ChartPieces(arrival, listOf(Part(unit) { piece -> map[piece] ?: if (planned != null && piece !in planned) 1f else 0f }))
    }
}

/** The piece [node] belongs to when the chart is split by [unit]: the axes, a series, a category or a value. */
internal fun chartPieceOf(node: Node, unit: DeliveryBy): String {
    fun data(series: Int, category: Int?): String = when {
        unit == DeliveryBy.Series || category == null -> ChartDelivery.seriesAddress(series)
        unit == DeliveryBy.Set -> ChartDelivery.setAddress(category)
        else -> ChartDelivery.elementAddress(series, category)
    }
    return when (node) {
        is RectNode -> (node.kind as? RectKind.Bar)?.let { data(it.series, it.datum) } ?: ChartDelivery.AXES
        is ArcNode -> ChartDelivery.setAddress(node.datum)
        is DotNode -> data(node.series, node.datum)
        is LineNode -> ChartDelivery.seriesAddress(node.series)
        is AreaNode -> ChartDelivery.seriesAddress(node.series)
        else -> ChartDelivery.AXES
    }
}

/**
 * An `enter` or `exit` build of a chart node that delivers pieces ([ChartDelivery]): the unit and
 * arrival it draws with and its data pieces in delivery order (after `reverse`).
 */
internal class ChartPieceBuild(
    val unit: DeliveryBy,
    val arrival: PieceArrival,
    val data: List<String>,
    val buildBeat: Int,
    val perBeat: Boolean,
) {
    /** Data pieces a `perBeat` build has delivered by the end of [beat] (all of them on [lastBeat]). */
    private fun delivered(beat: Int, lastBeat: Int): Int =
        if (beat >= lastBeat) data.size else (beat - buildBeat + 1).coerceIn(0, data.size)

    private val planned: Set<String> = data.toSet() + ChartDelivery.AXES

    /** Pieces while [track] plays on [beat]: its slots, and for `perBeat` every piece of an earlier beat in place. */
    fun entering(track: TrackPlan, beat: Int, ctx: DocumentNodeRenderContext): ChartPieces {
        val progress = HashMap<String, Float>()
        if (perBeat && beat > buildBeat) {
            progress[ChartDelivery.AXES] = 1f
            for (i in 0 until (beat - buildBeat).coerceAtMost(data.size)) progress[data[i]] = 1f
        }
        progress += track.pieceProgress(ctx)
        return ChartPieces.of(unit, arrival, progress, planned)
    }

    /** Pieces as [track] takes them away. */
    fun exiting(track: TrackPlan, ctx: DocumentNodeRenderContext): ChartPieces =
        ChartPieces.of(unit, arrival, track.pieceProgress(ctx).mapValues { 1f - it.value })

    /** For a `perBeat` build that has not delivered every piece by [beat], the pieces at rest there. */
    fun partial(beat: Int, lastBeat: Int): ChartPieces? {
        if (!perBeat || beat < buildBeat) return null
        val count = delivered(beat, lastBeat)
        if (count >= data.size) return null
        val progress = HashMap<String, Float>()
        progress[ChartDelivery.AXES] = 1f
        for (i in 0 until count) progress[data[i]] = 1f
        return ChartPieces.of(unit, arrival, progress, planned)
    }
}

/** [build] (at [index] on [rawNode]) as a piece build, or `null` when it plays on the whole chart. */
internal fun chartPieceBuild(rawNode: NodeSpec, index: Int, build: Build, ctx: DocumentNodeRenderContext): ChartPieceBuild? {
    val (by, effect, reverse) = when (build) {
        is Build.Enter -> Triple(build.by, build.effect, build.stagger?.reverse == true)
        is Build.Exit -> Triple(build.by, build.effect, build.stagger?.reverse == true)
        else -> return null
    }
    if (!ChartDelivery.isChartUnit(by)) return null
    // The chart when the build starts, after every change before it (as the planner resolves it); a
    // patch that does not decode is a load error, and the build then plays on the whole chart.
    val node = runCatching { ctx.resolveNodeAfterBuild(rawNode, index) }.getOrNull() ?: return null
    val chart = node.chart ?: return null
    if (!PieceDelivery.deliversPieces(BuildEffectRegistry.Standard.find(effect), by, node)) return null
    val arrival = when {
        ctx.reducedMotion || effect == BuildEffects.DISSOLVE -> PieceArrival.Fade
        effect == BuildEffects.APPEAR -> PieceArrival.Appear
        else -> PieceArrival.Grow
    }
    return ChartPieceBuild(
        unit = ChartDelivery.effectiveUnit(chart.type, by),
        arrival = arrival,
        data = ChartDelivery.dataPieces(chart, by).let { if (reverse) it.reversed() else it },
        buildBeat = build.beat,
        perBeat = build is Build.Enter && build.perBeat,
    )
}

/** Each slot's progress at the clock, shaped by its curve. */
private fun TrackPlan.pieceProgress(ctx: DocumentNodeRenderContext): Map<String, Float> =
    pieces!!.slots.associate { slot ->
        val raw = progressFor(ctx.clock.t, slot.startMs, slot.durationMs, ctx.reducedMotion)
        slot.address to slot.curve.toCurveV2().sample(raw, slot.durationMs.toFloat())
    }
