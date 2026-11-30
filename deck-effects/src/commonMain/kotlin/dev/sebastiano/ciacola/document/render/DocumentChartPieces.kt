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
 * A chart node part-way through a piece build ([ChartDelivery]): split by [unit], each piece at
 * [progressOf] (0 hidden, 1 in place), arriving as [arrival].
 */
internal class ChartPieces(val unit: DeliveryBy, val arrival: PieceArrival, private val progress: (String) -> Float) {
    fun progressOf(piece: String): Float = progress(piece)

    /** These pieces drawn no further in than [other] allows: the lower of the two progresses. */
    fun within(other: ChartPieces?): ChartPieces =
        if (other == null) this else ChartPieces(unit, arrival) { minOf(progress(it), other.progressOf(it)) }

    companion object {
        /**
         * Pieces at the progresses in [map]. A piece the map leaves out is hidden, unless [planned] is
         * given and does not name it: a piece the build never planned (one a later `change` added) is
         * in place.
         */
        fun of(unit: DeliveryBy, arrival: PieceArrival, map: Map<String, Float>, planned: Set<String>? = null) =
            ChartPieces(unit, arrival) { piece -> map[piece] ?: if (planned != null && piece !in planned) 1f else 0f }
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
