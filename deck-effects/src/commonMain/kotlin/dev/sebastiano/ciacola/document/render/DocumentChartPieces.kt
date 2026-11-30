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
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PieceDelivery
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.effects.v2.BuildEffects

/**
 * A chart node part-way through a piece build ([ChartDelivery]): each piece's progress (0 hidden,
 * 1 in place; a piece the map leaves out is hidden), split by [unit], arriving as [arrival].
 */
internal data class ChartPieces(val unit: DeliveryBy, val progress: Map<String, Float>, val arrival: PieceArrival) {
    fun progressOf(piece: String): Float = progress[piece] ?: 0f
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
 * The pieces [rawNode] shows on the deck timeline, or `null` when no piece build is under way and
 * the chart draws whole. An `enter` with a chart unit runs its pieces' slots while its track plays;
 * a `perBeat` enter also rests between its beats with only the pieces delivered so far; an `exit`
 * takes its pieces away. Pure function of the clock and the plan, like the rest of the renderer.
 */
internal fun chartPieces(rawNode: NodeSpec, ctx: DocumentNodeRenderContext): ChartPieces? {
    val segment = ctx.clock.segment
    val activeBeat = when {
        segment is DocSegment.Beat && segment.slideId == ctx.slide.id -> segment.fromBeat + 1
        segment is DocSegment.Entrance && segment.slideId == ctx.slide.id -> 0
        else -> null
    }
    val beat = activeBeat ?: ctx.beatIndex
    for ((index, build) in rawNode.builds.withIndex()) {
        val (by, effect, reverse) = when (build) {
            is Build.Enter -> Triple(build.by, build.effect, build.stagger?.reverse == true)
            is Build.Exit -> Triple(build.by, build.effect, build.stagger?.reverse == true)
            else -> continue
        }
        if (!ChartDelivery.isChartUnit(by)) continue
        val isExit = build is Build.Exit
        val node = runCatching { ctx.resolveNodeAtBeat(rawNode, if (isExit && build.beat > 0) build.beat - 1 else build.beat) }.getOrNull() ?: continue
        val chart = node.chart ?: continue
        if (!PieceDelivery.deliversPieces(BuildEffectRegistry.Standard.find(effect), by, node)) continue
        val kind = if (isExit) TrackKind.Exit else TrackKind.Enter
        val track = if (activeBeat == null) null else ctx.segmentPlan.tracks.firstOrNull { it.kind == kind && it.nodeId == rawNode.id && it.buildIndex == index }
        val unit = ChartDelivery.effectiveUnit(chart.type, by)
        val arrival = when {
            ctx.reducedMotion || effect == BuildEffects.DISSOLVE -> PieceArrival.Fade
            effect == BuildEffects.APPEAR -> PieceArrival.Appear
            else -> PieceArrival.Grow
        }
        val data = ChartDelivery.dataPieces(chart, by).let { if (reverse) it.reversed() else it }
        val perBeat = build is Build.Enter && build.perBeat
        when {
            isExit -> {
                if (build.beat != beat || track?.pieces == null) continue
                return ChartPieces(unit, track.pieceProgress(ctx).mapValues { 1f - it.value }, arrival)
            }
            perBeat -> {
                if (beat < build.beat) continue
                val delivered = if (beat >= ctx.slide.beats.lastIndex) data.size else (beat - build.beat + 1).coerceAtMost(data.size)
                val playing = track?.pieces != null
                if (delivered >= data.size && !playing) continue
                val progress = HashMap<String, Float>()
                progress[ChartDelivery.AXES] = 1f
                for (i in 0 until delivered) progress[data[i]] = 1f
                if (playing) progress += track!!.pieceProgress(ctx)
                return ChartPieces(unit, progress, arrival)
            }
            else -> {
                if (build.beat != beat || track?.pieces == null) continue
                return ChartPieces(unit, track.pieceProgress(ctx), arrival)
            }
        }
    }
    return null
}

/** Each slot's progress at the clock, shaped by its curve. */
private fun TrackPlan.pieceProgress(ctx: DocumentNodeRenderContext): Map<String, Float> =
    pieces!!.slots.associate { slot ->
        val raw = progressFor(ctx.clock.t, slot.startMs, slot.durationMs, ctx.reducedMotion)
        slot.address to slot.curve.toCurveV2().sample(raw, slot.durationMs.toFloat())
    }
