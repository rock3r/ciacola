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
import dev.sebastiano.ciacola.document.TrackPlan

/**
 * What a chart node shows at the current clock: [to], on its way from [from] at [progress]. A null
 * [from] is the entrance: the marks grow in from the baseline.
 */
internal data class ChartMoment(val from: ChartPayload?, val to: ChartPayload, val progress: Float)

/**
 * What a chart node draws now: the whole chart at a [ChartMoment] with only the pieces [mask] shows
 * (all of them without one), or [chart] in [pieces].
 */
internal sealed interface ChartState {
    data class Whole(val moment: ChartMoment, val mask: ChartPieces? = null) : ChartState

    data class Piecewise(val chart: ChartPayload, val pieces: ChartPieces) : ChartState

    /** Between an exit that has finished and the next enter: nothing is drawn. */
    data object Hidden : ChartState
}

/**
 * What [rawNode] (resolved now as [resolved]) draws on the deck timeline. A node's builds on one
 * beat run in order (the planner starts each after the node's previous one), so the chart shows the
 * first build still in progress, every earlier one complete, whether it plays on the whole chart or
 * in pieces:
 *
 * - an `enter` grows the chart in (whole), or delivers its pieces;
 * - a `change` that sets `chart` tweens from the data before it to the data after it;
 * - an `exit` in pieces takes them away; a whole `exit` is the node's own effect over the chart at rest.
 *
 * Once an exit has finished, the chart stays hidden until a later enter on the beat starts; a change
 * in between moves the data unseen.
 *
 * A `perBeat` enter that has not delivered every piece masks the rest, at rest and through later
 * builds, in its own unit; its later beats deliver the chart as it is then, changes included, in the order planned
 * when it started. Pure function of the clock and the plan, so scrubbing, stepping back and export
 * repeat the same frames.
 */
internal fun chartState(rawNode: NodeSpec, resolved: ChartPayload, ctx: DocumentNodeRenderContext): ChartState {
    val segment = ctx.clock.segment
    val activeBeat = when {
        segment is DocSegment.Beat && segment.slideId == ctx.slide.id -> segment.fromBeat + 1
        segment is DocSegment.Entrance && segment.slideId == ctx.slide.id -> 0
        else -> null
    }
    val beat = activeBeat ?: ctx.beatIndex
    // Every build already over: all before this beat, and at rest the beat's own builds too. The
    // segment's builds continue from that state below, so a segment ends where the beat rests.
    val visibility = ChartVisibility(rawNode, ctx)
    visibility.settle(throughBeat = if (activeBeat == null) beat else beat - 1)
    if (activeBeat == null) return visibility.rest(resolved)

    val t = ctx.clock.t
    // A patch that does not decode is a load error; the chart then keeps its data.
    fun chartAt(beat: Int) = runCatching { ctx.resolveNodeAtBeat(rawNode, beat).chart }.getOrNull()
    fun chartAfter(index: Int) = runCatching { ctx.resolveNodeAfterBuild(rawNode, index).chart }.getOrNull()
    fun progressOf(track: TrackPlan) = if (ctx.reducedMotion) 1f else track.progressAt(t).coerceIn(0f, 1f)

    var before: ChartPayload = chartAt(beat - 1) ?: resolved
    for ((index, build) in rawNode.builds.withIndex()) {
        val kind = when {
            build is Build.Enter -> TrackKind.Enter
            build is Build.Exit -> TrackKind.Exit
            build is Build.Change && build.set.containsKey("chart") -> TrackKind.Change
            else -> continue
        }
        // Only builds playing in this segment have a track (a `perBeat` enter has one on each of its beats).
        val track = ctx.segmentPlan.tracks.firstOrNull { it.kind == kind && it.nodeId == rawNode.id && it.buildIndex == index } ?: continue
        val pieces = chartPieceBuild(rawNode, index, build, ctx)?.takeIf { track.pieces != null }
        val started = t > track.startMs
        val done = t >= track.endMs
        when (build) {
            is Build.Enter -> {
                // A later beat of a `perBeat` enter delivers the chart as it is now, not as it started.
                val to = if (build.beat == beat) chartAfter(index) ?: before else before
                if (pieces != null && !done) {
                    return ChartState.Piecewise(to, pieces.entering(track, beat, ctx).within(visibility.mask(except = index)))
                }
                if (pieces == null) {
                    val p = progressOf(track)
                    if (p < 1f) return ChartState.Whole(ChartMoment(null, to, p), visibility.mask())
                }
                visibility.complete(index, build, beat)
                before = to
            }
            is Build.Change -> {
                val after = chartAfter(index) ?: continue
                val p = progressOf(track)
                if (p < 1f) {
                    return when {
                        visibility.hidden -> ChartState.Hidden
                        p <= 0f -> visibility.rest(before)
                        else -> ChartState.Whole(ChartMoment(before, after, p), visibility.mask())
                    }
                }
                before = after
            }
            is Build.Exit -> {
                if (visibility.hidden) continue
                if (!started) return visibility.rest(before)
                if (!done) {
                    return if (pieces == null) visibility.rest(before) else ChartState.Piecewise(before, pieces.exiting(track, ctx).within(visibility.mask()))
                }
                visibility.complete(index, build, beat)
            }
            else -> Unit
        }
    }
    return visibility.rest(resolved)
}

/**
 * Which parts of a chart node show once its enter and exit builds are over, followed in play order
 * (by beat, then list order): an exit hides the chart until a later enter brings it back, and a
 * `perBeat` enter masks what it has not delivered yet until an exit ends it. [chartState] uses it
 * both to settle the builds before a segment and to finish the segment's own, so a beat at rest
 * (settled, jumped to or exported) shows what the segment into it ends on.
 */
private class ChartVisibility(private val rawNode: NodeSpec, private val ctx: DocumentNodeRenderContext) {
    private val lastBeat = ctx.slide.beats.lastIndex

    /** Masks of `perBeat` enters still delivering, by build index; each in its own unit. */
    private val masks = LinkedHashMap<Int, ChartPieces>()

    var hidden: Boolean = false
        private set

    /** Completes every enter and exit up to [throughBeat], in play order, as delivered by then. */
    fun settle(throughBeat: Int) {
        val ordered = rawNode.builds.withIndex().filter { it.value.beat <= throughBeat }.sortedWith(compareBy({ it.value.beat }, { it.index }))
        for ((index, build) in ordered) complete(index, build, throughBeat)
    }

    /** [build] (at [index]) is over, as of [beat]. */
    fun complete(index: Int, build: Build, beat: Int) {
        when (build) {
            is Build.Enter -> {
                hidden = false
                val partial = if (build.perBeat) chartPieceBuild(rawNode, index, build, ctx)?.partial(beat, lastBeat) else null
                if (partial != null) masks[index] = partial else masks.remove(index)
            }
            is Build.Exit -> {
                // Gone until a later enter brings it back; what it had not delivered starts over then.
                hidden = true
                masks.clear()
            }
            else -> Unit
        }
    }

    /** Every delivery mask but [except]'s, applied together mark by mark, or `null` when none masks. */
    fun mask(except: Int? = null): ChartPieces? =
        masks.filterKeys { it != except }.values.fold(null as ChartPieces?) { acc, m -> m.within(acc) }

    /** [chart] at rest as these builds leave it. */
    fun rest(chart: ChartPayload): ChartState = if (hidden) ChartState.Hidden else ChartState.Whole(ChartMoment(null, chart, 1f), mask())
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
    val state = chartState(rawNode, payload, ctx)
    val shown = when (state) {
        is ChartState.Whole -> state.moment.to
        is ChartState.Piecewise -> state.chart
        ChartState.Hidden -> payload
    }
    val to = remember(shown) { shown.toChartSpec() }
    val fromPayload = (state as? ChartState.Whole)?.moment?.from
    val from = remember(fromPayload) { fromPayload?.toChartSpec() }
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
    if (state is ChartState.Hidden) return
    if (state is ChartState.Piecewise) {
        val pieces = state.pieces
        val units = pieces.units
        val pieceOf = remember(units) { { node: Node -> ChartPieces.keyOf(node, units) } }
        ChartPiecesFrame(
            spec = to,
            pieceOf = pieceOf,
            progressOf = pieces::progressOfKey,
            arrival = pieces.arrival,
            style = style,
            modifier = modifier.testTag("doc-chart-${rawNode.id}"),
        )
        return
    }
    val whole = state as ChartState.Whole
    val progress = whole.moment.progress
    val mask = whole.mask
    val visible = mask?.let { m -> { node: Node -> m.progressOf(node) > 0f } }
    ChartFrame(
        spec = to,
        progress = { progress },
        from = from,
        style = style,
        visible = visible,
        modifier = modifier.testTag("doc-chart-${rawNode.id}"),
    )
}
