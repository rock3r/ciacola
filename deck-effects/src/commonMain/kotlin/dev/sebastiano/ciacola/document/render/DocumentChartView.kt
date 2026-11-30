package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import dev.c5inco.charts.compose.AxisStyle
import dev.c5inco.charts.compose.ChartFrame
import dev.c5inco.charts.compose.ChartPiecesFrame
import dev.c5inco.charts.compose.ChartStyle
import dev.c5inco.charts.compose.clean
import dev.c5inco.charts.core.AreaMark
import dev.c5inco.charts.core.BarLayout
import dev.c5inco.charts.core.BarMark
import dev.c5inco.charts.core.CartesianChart
import dev.c5inco.charts.core.CategoryAxis
import dev.c5inco.charts.core.ChartSpec
import dev.c5inco.charts.core.LineMark
import dev.c5inco.charts.core.Node
import dev.c5inco.charts.core.PieChart
import dev.c5inco.charts.core.Series
import dev.c5inco.charts.core.Slice
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.TrackKind

/**
 * What a chart node shows at the current clock: [to], on its way from [from] at [progress]. A null
 * [from] is the entrance: the marks grow in from the baseline.
 */
internal data class ChartMoment(val from: ChartPayload?, val to: ChartPayload, val progress: Float)

/**
 * The chart moment for [rawNode] (resolved now as [resolved]) on the deck timeline: an `enter` build
 * running on this beat grows the chart in with its own progress, and a `change` build that sets
 * `chart` tweens from the chart before it to the chart after it. Otherwise the chart rests. Pure
 * function of the clock, so scrubbing and export repeat the same frames.
 */
internal fun chartMoment(rawNode: NodeSpec, resolved: ChartPayload, ctx: DocumentNodeRenderContext): ChartMoment {
    val segment = ctx.clock.segment
    val beat = when {
        segment is DocSegment.Beat && segment.slideId == ctx.slide.id -> segment.fromBeat + 1
        segment is DocSegment.Entrance && segment.slideId == ctx.slide.id -> 0
        else -> return ChartMoment(null, resolved, 1f)
    }
    fun track(kind: TrackKind, index: Int) = ctx.segmentPlan.tracks.firstOrNull { it.kind == kind && it.nodeId == rawNode.id && it.buildIndex == index }
    fun progressOf(kind: TrackKind, index: Int): Float? =
        track(kind, index)?.let { if (ctx.reducedMotion) 1f else it.progressAt(ctx.clock.t).coerceIn(0f, 1f) }
    // A patch that does not decode is a load error; the chart then keeps its data.
    fun chartAt(beat: Int) = runCatching { ctx.resolveNodeAtBeat(rawNode, beat).chart }.getOrNull()
    fun chartAfter(index: Int) = runCatching { ctx.resolveNodeAfterBuild(rawNode, index).chart }.getOrNull()

    // Builds on one beat run in order (the planner starts each after the node's previous one), so the
    // chart is at the first one still in progress, with every earlier one complete.
    var before: ChartPayload = chartAt(beat - 1) ?: resolved
    for ((index, build) in rawNode.builds.withIndex()) {
        if (build.beat != beat) continue
        when {
            build is Build.Enter -> {
                val p = progressOf(TrackKind.Enter, index) ?: continue
                val to = chartAfter(index) ?: before
                if (p < 1f) return ChartMoment(null, to, p)
                before = to
            }
            build is Build.Change && build.set.containsKey("chart") -> {
                val after = chartAfter(index) ?: continue
                val p = progressOf(TrackKind.Change, index) ?: continue
                if (p <= 0f) return ChartMoment(null, before, 1f)
                if (p < 1f) return ChartMoment(before, after, p)
                before = after
            }
        }
    }
    return ChartMoment(null, resolved, 1f)
}

/** The compose-charts spec for this payload, or `null` when there is nothing to plot. */
internal fun ChartPayload.toChartSpec(): ChartSpec? {
    if (series.isEmpty()) return null
    val n = categories.size
    fun values(v: List<Double>) = List(n) { i -> v.getOrNull(i)?.takeIf { it.isFinite() } ?: Double.NaN }
    return when (type) {
        ChartType.Pie -> PieChart(
            slices = categories.mapIndexed { i, label -> Slice(label, series.first().values.getOrNull(i)?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0) },
        )
        else -> {
            if (n == 0) return null
            val s = series.map { Series(it.name, values(it.values)) }
            val mark = when (type) {
                ChartType.Bar -> BarMark(s, BarLayout.Grouped)
                ChartType.StackedBar -> BarMark(s, BarLayout.Stacked)
                ChartType.Line -> LineMark(s)
                ChartType.Area -> AreaMark(s, stacked = false)
                ChartType.Pie -> error("handled above")
            }
            CartesianChart(x = CategoryAxis(categories), marks = listOf(mark))
        }
    }
}

/** A chart style in the deck's colours: [ink] for text and guides over [surface], series in [palette]. */
internal fun deckChartStyle(ink: Color, surface: Color, palette: List<Color>, labelSize: Double, density: Density): ChartStyle {
    val base = ChartStyle.clean(content = ink, surface = surface, palette = palette)
    // Label sizes are in slide units (stage pixels); the chart measures text in sp at the stage's density.
    val labelSp = (labelSize / (density.density * density.fontScale)).sp
    return base.copy(
        axis = AxisStyle(
            labels = base.axis.labels.merge(TextStyle(fontSize = labelSp)),
            referenceLabel = base.axis.referenceLabel.merge(TextStyle(fontSize = labelSp)),
        ),
    )
}

/** Draws a `chart` node at its [ChartMoment] on the deck timeline. */
@Composable
internal fun DocumentChartPayloadView(
    rawNode: NodeSpec,
    payload: ChartPayload,
    ctx: DocumentNodeRenderContext,
    modifier: Modifier,
) {
    val moment = chartMoment(rawNode, payload, ctx)
    val to = remember(moment.to) { moment.to.toChartSpec() }
    val from = remember(moment.from) { moment.from?.toChartSpec() }
    val colors = ctx.theme.colors
    val ink = colors.foreground
    val surface = ctx.effectiveSolidBg ?: colors.background
    val palette = remember(payload.colors, ctx.colorResolver) {
        payload.colors.map { ctx.colorResolver.resolve(it, colors.accent) }.ifEmpty {
            listOf(colors.accent, colors.secondary, colors.positive, colors.warning, colors.danger, colors.muted)
        }
    }
    val density = LocalDensity.current
    val style = remember(ink, surface, palette, payload.labelSize, density) { deckChartStyle(ink, surface, palette, payload.labelSize ?: 24.0, density) }
    if (to == null) return
    val pieces = chartPieces(rawNode, ctx)
    if (pieces != null) {
        val unit = pieces.unit
        val pieceOf = remember(unit) { { node: Node -> chartPieceOf(node, unit) } }
        ChartPiecesFrame(
            spec = to,
            pieceOf = pieceOf,
            progressOf = pieces::progressOf,
            arrival = pieces.arrival,
            style = style,
            modifier = modifier.testTag("doc-chart-${rawNode.id}"),
        )
        return
    }
    val progress = moment.progress
    ChartFrame(spec = to, progress = { progress }, from = from, style = style, modifier = modifier.testTag("doc-chart-${rawNode.id}"))
}
