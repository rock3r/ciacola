package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
import dev.sebastiano.ciacola.document.DEFAULT_CHART_LABEL_SIZE
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TrackPlan

private fun activeChartBeat(segment: DocSegment, slideId: String): Int? = when {
    segment is DocSegment.Beat && segment.slideId == slideId -> segment.fromBeat + 1
    segment is DocSegment.Entrance && segment.slideId == slideId -> 0
    else -> null
}

/** The last beat whose builds are over between segments: none while the slide arrives, unless it arrives settled. */
private fun restChartBeat(ctx: DocumentNodeRenderContext): Int {
    val segment = ctx.structuralClock.segment
    val arrives = (segment as? DocSegment.AtStart)?.slideId == ctx.slide.id || (segment as? DocSegment.Cross)?.toSlideId == ctx.slide.id
    return if (arrives && ctx.slide.settledFromBeat == null) -1 else ctx.beatIndex
}

private const val PHASE_REST = 0
private const val PHASE_WHOLE_ANIM = 1
private const val PHASE_PIECEWISE = 2
private const val PHASE_HIDDEN = 3

@Immutable
private data class ChartPhaseKey(
    val kind: Int,
    val buildIndex: Int = -1,
    val subPhase: Int = 0,
    val pastMidpoint: Boolean = false,
)

private sealed interface ChartPhase {
    data class Whole(
        val from: ChartPayload?,
        val to: ChartPayload,
        val mask: ChartPieces? = null,
        val activeTrack: TrackPlan? = null,
        val staticProgress: Float = 1f,
        val styleChart: ChartPayload = to,
    ) : ChartPhase

    data class Piecewise(val chart: ChartPayload, val pieces: ChartPieces) : ChartPhase

    data object Hidden : ChartPhase
}

/**
 * Evaluates what [rawNode] (settled at [resolved]) draws on the deck timeline for [activeBeat], or
 * without one at rest on [restBeat].
 *
 * When [stopAt] is `null`, inspects [t] to return both the discrete [ChartPhaseKey] and the
 * corresponding [ChartPhase]. When [stopAt] is non-null, materializes that exact [ChartPhase]
 * without reading per-frame time, keeping chart playback free of per-frame recompositions.
 */
private fun evaluateChartPhase(
    rawNode: NodeSpec,
    resolved: ChartPayload,
    ctx: DocumentNodeRenderContext,
    activeBeat: Int?,
    restBeat: Int,
    t: Float,
    stopAt: ChartPhaseKey?,
): Pair<ChartPhaseKey, ChartPhase> {
    val beat = activeBeat ?: restBeat
    // Every build already over: all before this beat, and at rest the beat's own builds too. The
    // segment's builds continue from that state below, so a segment ends where the beat rests.
    val visibility = ChartVisibility(rawNode, ctx)
    visibility.settle(throughBeat = if (activeBeat == null) beat else beat - 1)
    fun restPhase(chart: ChartPayload): ChartPhase =
        if (visibility.hidden) ChartPhase.Hidden else ChartPhase.Whole(null, chart, visibility.mask(), styleChart = chart)
    if (activeBeat == null) {
        val key = ChartPhaseKey(if (visibility.hidden) PHASE_HIDDEN else PHASE_REST)
        return key to restPhase(resolved)
    }

    // A patch that does not decode is a load error; the chart then keeps its data.
    fun chartAt(targetBeat: Int) = runCatching { ctx.resolveNodeAtBeat(rawNode, targetBeat).chart }.getOrNull()
    fun chartAfter(index: Int) = runCatching { ctx.resolveNodeAfterBuild(rawNode, index).chart }.getOrNull()
    fun progressOf(track: TrackPlan) = if (ctx.reducedMotion) 1f else track.progressAt(t).coerceIn(0f, 1f)

    // A change on the first step does not play: the slide already arrives with it.
    var before: ChartPayload = chartAt((beat - 1).coerceAtLeast(0)) ?: resolved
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
                if (pieces != null) {
                    val key = ChartPhaseKey(PHASE_PIECEWISE, index, 0)
                    if (stopAt == key || (stopAt == null && !done)) {
                        return key to ChartPhase.Piecewise(
                            chart = to,
                            pieces = pieces.entering(track, beat, ctx.reducedMotion).within(visibility.mask(except = index)),
                        )
                    }
                } else {
                    val key = ChartPhaseKey(PHASE_WHOLE_ANIM, index, 0)
                    if (stopAt == key || (stopAt == null && progressOf(track) < 1f)) {
                        return key to ChartPhase.Whole(null, to, visibility.mask(), activeTrack = track, styleChart = to)
                    }
                }
                visibility.complete(index, build, beat)
                before = to
            }
            is Build.Change -> {
                val after = chartAfter(index) ?: continue
                // The labels switch to their new size halfway. [ChartFrame] changes the colours.
                val styleChanged = before.labelSize != after.labelSize
                if (visibility.hidden) {
                    val key = ChartPhaseKey(PHASE_HIDDEN, index, 0)
                    if (stopAt == key || (stopAt == null && progressOf(track) < 1f)) {
                        return key to ChartPhase.Hidden
                    }
                } else {
                    val restKey = ChartPhaseKey(PHASE_REST, index, 0)
                    if (stopAt == restKey) return restKey to restPhase(before)
                    if (stopAt != null && stopAt.kind == PHASE_WHOLE_ANIM && stopAt.buildIndex == index && stopAt.subPhase == 1) {
                        val styleChart = if (stopAt.pastMidpoint) after else before
                        return stopAt to ChartPhase.Whole(before, after, visibility.mask(), activeTrack = track, styleChart = styleChart)
                    }
                    if (stopAt == null) {
                        val p = progressOf(track)
                        if (p <= 0f) return restKey to restPhase(before)
                        if (p < 1f) {
                            val pastMidpoint = styleChanged && p >= 0.5f
                            val animKey = ChartPhaseKey(PHASE_WHOLE_ANIM, index, 1, pastMidpoint = pastMidpoint)
                            val styleChart = if (pastMidpoint) after else before
                            return animKey to ChartPhase.Whole(before, after, visibility.mask(), activeTrack = track, styleChart = styleChart)
                        }
                    }
                }
                before = after
            }
            is Build.Exit -> {
                if (visibility.hidden) continue
                val beforeKey = ChartPhaseKey(PHASE_REST, index, 0)
                if (stopAt == beforeKey || (stopAt == null && !started)) {
                    return beforeKey to restPhase(before)
                }
                val activeKey = ChartPhaseKey(if (pieces == null) PHASE_REST else PHASE_PIECEWISE, index, 1)
                if (stopAt == activeKey || (stopAt == null && !done)) {
                    val phase = if (pieces == null) {
                        restPhase(before)
                    } else {
                        ChartPhase.Piecewise(before, pieces.exiting(track, ctx.reducedMotion).within(visibility.mask()))
                    }
                    return activeKey to phase
                }
                visibility.complete(index, build, beat)
            }
            else -> Unit
        }
    }
    val endKey = ChartPhaseKey(if (visibility.hidden) PHASE_HIDDEN else PHASE_REST)
    return endKey to restPhase(before)
}

/**
 * Which parts of a chart node show once its enter and exit builds are over, followed in play order
 * (by beat, then list order): an exit hides the chart until a later enter brings it back, and a
 * `perBeat` enter masks what it has not delivered yet until an exit ends it. [evaluateChartPhase]
 * uses it both to settle the builds before a segment and to finish the segment's own, so a beat
 * at rest (settled, jumped to or exported) shows what the segment into it ends on.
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
}

/** The compose-charts spec for this payload, or `null` when there is nothing to plot. */
internal fun ChartPayload.toChartSpec(): ChartSpec? {
    if (series.isEmpty() || categories.isEmpty()) return null
    val n = categories.size
    fun values(v: List<Double>) = List(n) { i -> v.getOrNull(i)?.takeIf { it.isFinite() } ?: Double.NaN }
    return when (type) {
        ChartType.Pie -> PieChart(
            slices = categories.mapIndexed { i, label -> Slice(label, series.first().values.getOrNull(i)?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0) },
        )
        else -> {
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

/**
 * A chart style in the deck's colours: [ink] for text and guides over [surface], series in [palette].
 * All the text a deck's chart draws (axis and reference labels; a pie draws none) uses the two axis styles, in
 * the `body` font of the theme that [resolver] knows ([inBodyRoleFont]). Without such a font the
 * labels name none, and draw in the platform's default font.
 */
internal fun deckChartStyle(
    ink: Color,
    surface: Color,
    palette: List<Color>,
    labelSize: Double,
    density: Density,
    resolver: DocumentColorResolver? = null,
): ChartStyle {
    val base = ChartStyle.clean(content = ink, surface = surface, palette = palette)
    // Label sizes are in slide units (stage pixels); the chart measures text in sp at the stage's density.
    val labelSp = (labelSize / (density.density * density.fontScale)).sp
    fun label(style: TextStyle): TextStyle {
        val sized = style.merge(TextStyle(fontSize = labelSp))
        return resolver?.inBodyRoleFont(sized) ?: sized
    }
    return base.copy(
        axis = AxisStyle(
            labels = label(base.axis.labels),
            referenceLabel = label(base.axis.referenceLabel),
        ),
    )
}

/** Draws a `chart` node on the deck timeline without recomposing per frame. */
@Composable
internal fun DocumentChartPayloadView(
    rawNode: NodeSpec,
    payload: ChartPayload,
    ctx: DocumentNodeRenderContext,
    modifier: Modifier,
) {
    val activeBeat = activeChartBeat(ctx.structuralClock.segment, ctx.slide.id)
    val restBeat = restChartBeat(ctx)
    val hasChartTracksOnBeat = remember(rawNode, ctx.segmentPlan, activeBeat) {
        activeBeat != null && rawNode.builds.withIndex().any { (index, build) ->
            val kind = when {
                build is Build.Enter -> TrackKind.Enter
                build is Build.Exit -> TrackKind.Exit
                build is Build.Change && build.set.containsKey("chart") -> TrackKind.Change
                else -> null
            } ?: return@any false
            ctx.segmentPlan.tracks.any { it.kind == kind && it.nodeId == rawNode.id && it.buildIndex == index }
        }
    }
    val beatsLastIndex = ctx.slide.beats.lastIndex
    val phaseKey by remember(
        rawNode,
        payload,
        ctx.slide.id,
        beatsLastIndex,
        activeBeat,
        restBeat,
        ctx.segmentPlan,
        ctx.reducedMotion,
        ctx.resolveNodeAtBeat,
        ctx.resolveNodeAfterBuild,
        hasChartTracksOnBeat,
        ctx.clockProvider,
    ) {
        derivedStateOf {
            val t = if (hasChartTracksOnBeat) ctx.clockProvider().t else 0f
            evaluateChartPhase(rawNode, payload, ctx, activeBeat, restBeat, t, stopAt = null).first
        }
    }
    val phase = remember(
        phaseKey,
        rawNode,
        payload,
        ctx.slide.id,
        beatsLastIndex,
        activeBeat,
        restBeat,
        ctx.segmentPlan,
        ctx.reducedMotion,
        ctx.resolveNodeAtBeat,
        ctx.resolveNodeAfterBuild,
    ) {
        evaluateChartPhase(rawNode, payload, ctx, activeBeat, restBeat, t = 0f, stopAt = phaseKey).second
    }
    val shown = when (phase) {
        is ChartPhase.Whole -> phase.to
        is ChartPhase.Piecewise -> phase.chart
        ChartPhase.Hidden -> payload
    }
    val to = remember(shown) { shown.toChartSpec() }
    val fromPayload = (phase as? ChartPhase.Whole)?.from
    val from = remember(fromPayload) { fromPayload?.toChartSpec() }
    // A change from or to an empty chart has only one chart to draw: it fades, in its own style.
    val leaves = to == null && from != null
    val arrives = to != null && from == null && fromPayload != null
    val stylePayload = when {
        leaves -> fromPayload ?: shown
        phase is ChartPhase.Whole && !arrives -> phase.styleChart
        else -> shown
    }
    val colors = ctx.theme.colors
    // The defaults go through the resolver, so a slide palette replaces them, as it does the background.
    val ink = remember(ctx.colorResolver, colors) { ctx.colorResolver.resolveToken("ink") ?: colors.foreground }
    val surface = ctx.effectiveSolidBg ?: colors.background
    fun paletteOf(chart: ChartPayload): List<Color> {
        val accent = ctx.colorResolver.resolveToken("accent") ?: colors.accent
        return chart.colors.map { ctx.colorResolver.resolve(it, accent) }.ifEmpty {
            val muted = ctx.colorResolver.resolveToken("mutedInk") ?: colors.muted
            listOf(accent, colors.secondary, colors.positive, colors.warning, colors.danger, muted)
        }
    }
    // The chart that the frame changes to, or the only one there is.
    val drawn = (if (leaves) fromPayload else null) ?: shown
    val palette = remember(drawn.colors, ctx.colorResolver, colors) { paletteOf(drawn) }
    val fromPalette = remember(fromPayload?.colors, ctx.colorResolver, colors) { fromPayload?.let(::paletteOf) }
    val density = LocalDensity.current
    val style = remember(ink, surface, palette, stylePayload.labelSize, density, ctx.colorResolver) {
        val labelSize = stylePayload.labelSize?.takeIf { it > 0.0 } ?: DEFAULT_CHART_LABEL_SIZE
        deckChartStyle(ink, surface, palette, labelSize, density, ctx.colorResolver)
    }
    val spec = to ?: from ?: return
    if (phase is ChartPhase.Hidden) return
    if (phase is ChartPhase.Piecewise) {
        val pieces = phase.pieces
        val units = pieces.units
        val pieceOf = remember(units) { { node: Node -> ChartPieces.keyOf(node, units) } }
        val groupOf = remember(units) { pieces::playingPieceOf }
        val progressOf = remember(pieces, ctx.clockProvider) {
            { key: String -> pieces.progressOfKey(key, ctx.clockProvider().t) }
        }
        ChartPiecesFrame(
            spec = spec,
            pieceOf = pieceOf,
            progressOf = progressOf,
            arrival = pieces.arrival,
            style = style,
            groupOf = groupOf,
            modifier = modifier.testTag("doc-chart-${rawNode.id}"),
        )
        return
    }
    val whole = phase as ChartPhase.Whole
    val track = whole.activeTrack
    val progressLambda = remember(track, whole.staticProgress, ctx.clockProvider, ctx.reducedMotion) {
        if (track == null) {
            { whole.staticProgress }
        } else {
            { if (ctx.reducedMotion) 1f else track.progressAt(ctx.clockProvider().t).coerceIn(0f, 1f) }
        }
    }
    val mask = whole.mask
    val visible = remember(mask) { mask?.let { m -> { node: Node -> m.progressOf(node) > 0f } } }
    val fade = when {
        leaves -> Modifier.graphicsLayer { alpha = 1f - progressLambda() }
        arrives -> Modifier.graphicsLayer { alpha = progressLambda() }
        else -> Modifier
    }
    ChartFrame(
        spec = spec,
        progress = if (leaves) { { 1f } } else progressLambda,
        from = if (leaves) null else from,
        style = style,
        visible = visible,
        fromPalette = fromPalette,
        modifier = modifier.testTag("doc-chart-${rawNode.id}").then(fade),
    )
}
