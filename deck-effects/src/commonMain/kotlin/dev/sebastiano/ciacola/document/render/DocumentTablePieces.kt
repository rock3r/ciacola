package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PieceDelivery
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TableDelivery
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import dev.sebastiano.ciacola.effects.v2.EffectArgs
import dev.sebastiano.ciacola.effects.v2.EffectBuildKind
import dev.sebastiano.ciacola.effects.v2.EffectEvalContext
import dev.sebastiano.ciacola.effects.v2.LayerState
import dev.sebastiano.ciacola.effects.v2.PieceContext
import dev.sebastiano.ciacola.effects.v2.StageTravel
import kotlinx.serialization.json.JsonElement

/**
 * One `enter` or `exit` build of a table node that delivers pieces ([TableDelivery]) and plays in
 * the current segment. [pieces] are its pieces in delivery order (after `reverse`); [preDelivered]
 * are the pieces a `perBeat` enter brought in on earlier beats.
 */
@Immutable
internal class TablePieceTrack(
    /** The piece unit, or `null` for a whole-table enter or exit that the node's own layer plays. */
    val unit: DeliveryBy?,
    val kind: EffectBuildKind,
    val track: TrackPlan,
    private val effectId: String,
    private val args: EffectArgs,
    private val pieces: List<String>,
    private val preDelivered: Set<String>,
) {
    private val slots = track.pieces?.slots.orEmpty().associateBy { it.address }
    private val rank = pieces.withIndex().associate { (i, p) -> p to i }

    /** The layer of [piece] at clock time [t]. */
    fun layer(piece: String, t: Float, context: EffectEvalContext, reducedMotion: Boolean): LayerState {
        // A whole-table build plays on the node's layer; the cells stay as they are.
        if (unit == null) return LayerState.Identity
        val slot = slots[piece]
            ?: return when {
                // An exit takes every piece; a piece no slot names was never there to take.
                kind == EffectBuildKind.Exit -> LayerState.Hidden
                // A piece of an earlier step is in place; one of a later step waits.
                piece in preDelivered || piece !in rank -> LayerState.Identity
                else -> LayerState.Hidden
            }
        val progress = track.progressFor(t, slot.startMs, slot.durationMs, reducedMotion)
        return BuildEffects.evaluateLayer(
            effectId = if (reducedMotion) BuildEffects.DISSOLVE else effectId,
            kind = kind,
            progress = progress,
            context = context.copy(piece = PieceContext(index = rank[piece] ?: 0, count = pieces.size)),
            args = if (reducedMotion) EffectArgs.Empty else args,
            curve = if (track.useEffectDefaultCurve) null else slot.curve.toCurveV2(),
        )
    }
}

/**
 * What each cell of a table node draws: the layer of the piece it belongs to. [tracks] are the
 * segment's enter and exit builds in play order, piece builds and whole-table builds alike;
 * [restMask] holds back the pieces a `perBeat` enter has not delivered yet. A cell follows the
 * latest track that has started by `t`, or the first track before any has, so a whole-table
 * entrance after an exit by pieces brings every cell back. An exit leaves hidden the cells that
 * were hidden when it started.
 *
 * [nodeBounds] gives the node's bounds as the node's own evaluator resolves them (after every
 * `change` that moved or resized it), so size-dependent effects such as `rise` travel the same
 * distance by pieces as on the whole node. [stageTravel] is the node's own too. Both are read when a cell draws.
 */
@Immutable
internal class TablePieceLayers(
    private val tracks: List<TablePieceTrack>,
    private val restMask: TableRestMask?,
    private val baseContext: EffectEvalContext,
    private val nodeBounds: () -> Rect,
    private val reducedMotion: Boolean,
    private val stageTravel: () -> StageTravel?,
) {
    // Cells of one frame share the bounds: build the context once per change of bounds.
    private var lastBounds: Rect? = null
    private var lastContext: EffectEvalContext = baseContext

    private fun context(): EffectEvalContext {
        val bounds = nodeBounds()
        val travel = stageTravel()
        if (bounds != lastBounds || travel != lastContext.stageTravel) {
            lastBounds = bounds
            lastContext = baseContext.copy(nodeBounds = bounds, stageTravel = travel)
        }
        return lastContext
    }

    fun layer(row: Int, column: Int, t: Float): LayerState {
        if (restMask != null && restMask.holdsBack(row, column)) return LayerState.Hidden
        if (tracks.isEmpty()) return LayerState.Identity
        return layerOf(tracks.indexOfLast { t >= it.track.startMs }.coerceAtLeast(0), row, column, t)
    }

    /**
     * The layer of a cell under track [index]. An exit takes only what is on stage when it starts:
     * a cell the track before it left hidden (a piece a `perBeat` entrance has not delivered yet,
     * or one an earlier exit took) stays hidden through the exit, by pieces or whole.
     */
    private fun layerOf(index: Int, row: Int, column: Int, t: Float): LayerState {
        val track = tracks[index]
        if (track.kind == EffectBuildKind.Exit && index > 0) {
            val before = layerOf(index - 1, row, column, track.track.startMs.toFloat())
            if (before.alpha <= 0f) return LayerState.Hidden
        }
        val unit = track.unit ?: return LayerState.Identity
        return track.layer(TableDelivery.pieceOf(row, column, unit), t, context(), reducedMotion)
    }
}

/** The pieces of a `perBeat` enter in [unit] that are in place; the others are hidden. */
@Immutable
internal data class TableRestMask(val unit: DeliveryBy, val planned: Set<String>, val delivered: Set<String>) {
    /** True for a cell of a piece the entrance planned but has not delivered yet. A piece a later change adds shows. */
    fun holdsBack(row: Int, column: Int): Boolean {
        val piece = TableDelivery.pieceOf(row, column, unit)
        return piece in planned && piece !in delivered
    }
}

/**
 * Tells which cells (row, column) of the table [rawNode] are still hidden when [slide] rests on [beat],
 * because a `perBeat` enter has not delivered them yet. [rawNode] is the node as the deck stores it.
 */
fun hiddenTableCells(rawNode: NodeSpec, slide: SlideSpec, beat: Int): (row: Int, column: Int) -> Boolean {
    val mask = restMask(rawNode, slide, JsonMergePatch::resolveNodeAfterBuild, throughBeat = beat, skip = emptySet())
    return { row, column -> mask != null && mask.holdsBack(row, column) }
}

/** The beat whose segment is playing on [slideId], or `null` at rest. */
private fun activeTableBeat(segment: DocSegment, slideId: String): Int? = when {
    segment is DocSegment.Beat && segment.slideId == slideId -> segment.fromBeat + 1
    segment is DocSegment.Entrance && segment.slideId == slideId -> 0
    else -> null
}

/**
 * The piece layers of [rawNode] for the current segment, or `null` when the table draws whole (the
 * node's own layer then plays its builds). It does not read the clock: the layers read it when a
 * cell draws. [resolvedNode] is the node as its evaluator resolves it at the current time; effect
 * bounds come from it, as for the whole node ([estimateNodeBounds]).
 */
internal fun tablePieceLayers(
    rawNode: NodeSpec,
    ctx: DocumentNodeRenderContext,
    density: Float,
    resolvedNode: () -> NodeSpec,
    stageTravel: () -> StageTravel?,
): TablePieceLayers? {
    val activeBeat = activeTableBeat(ctx.structuralClock.segment, ctx.slide.id)
    val beat = activeBeat ?: ctx.beatIndex
    val tracks = ArrayList<TablePieceTrack>()
    val tracked = HashSet<Int>()
    if (activeBeat != null) {
        for ((index, build) in rawNode.builds.withIndex()) {
            val piece = pieceTrack(rawNode, index, build, beat, ctx) ?: wholeTrack(rawNode, index, build, ctx) ?: continue
            tracks += piece
            if (piece.unit != null) tracked += index
        }
    }
    // Without a piece build in the segment, the node's own layer plays everything.
    if (tracks.none { it.unit != null }) tracks.clear()
    tracks.sortBy { it.track.startMs }
    val mask = restMask(rawNode, ctx.slide, ctx.resolveNodeAfterBuild, throughBeat = if (activeBeat == null) beat else beat - 1, skip = tracked)
    if (tracks.isEmpty() && mask == null) return null
    val context = EffectEvalContext(stageSize = ctx.stageSize, density = density, reducedMotion = ctx.reducedMotion)
    val stageSize = ctx.stageSize
    return TablePieceLayers(tracks, mask, context, { estimateNodeBounds(resolvedNode(), stageSize) }, ctx.reducedMotion, stageTravel)
}

private fun pieceTrack(rawNode: NodeSpec, index: Int, build: Build, beat: Int, ctx: DocumentNodeRenderContext): TablePieceTrack? {
    val (kind, effectKind) = when (build) {
        is Build.Enter -> TrackKind.Enter to EffectBuildKind.Enter
        is Build.Exit -> TrackKind.Exit to EffectBuildKind.Exit
        else -> return null
    }
    val by = if (build is Build.Enter) build.by else (build as Build.Exit).by
    if (!TableDelivery.isTableUnit(by)) return null
    val track = ctx.segmentPlan.tracks.firstOrNull {
        it.kind == kind && it.nodeId == rawNode.id && it.buildIndex == index && it.pieces != null
    } ?: return null
    val pieces = deliveredPieces(rawNode, index, build, by, ctx.resolveNodeAfterBuild) ?: return null
    val perBeat = build is Build.Enter && build.perBeat
    val pre = if (perBeat && beat > build.beat) pieces.take(beat - build.beat).toSet() else emptySet()
    val (effect, rawArgs, direction, channels) = when (build) {
        is Build.Enter -> TableBuildArgs(build.effect, build.args, build.direction, build.channels)
        is Build.Exit -> TableBuildArgs(build.effect, build.args, build.direction, build.channels)
        else -> return null
    }
    val args = buildEffectArgs(rawArgs, direction, ctx.colorResolver, channels).withThemeTint(effect, ctx.colorResolver)
    return TablePieceTrack(by, effectKind, track, effect, args, pieces, pre)
}

/** A whole-table enter or exit playing in the segment, which hands the cells back to the node's layer. */
private fun wholeTrack(rawNode: NodeSpec, index: Int, build: Build, ctx: DocumentNodeRenderContext): TablePieceTrack? {
    val (kind, effectKind) = when (build) {
        is Build.Enter -> TrackKind.Enter to EffectBuildKind.Enter
        is Build.Exit -> TrackKind.Exit to EffectBuildKind.Exit
        else -> return null
    }
    val track = ctx.segmentPlan.tracks.firstOrNull { it.kind == kind && it.nodeId == rawNode.id && it.buildIndex == index } ?: return null
    return TablePieceTrack(null, effectKind, track, "", EffectArgs.Empty, emptyList(), emptySet())
}

private data class TableBuildArgs(
    val effect: String,
    val args: Map<String, JsonElement>,
    val direction: String?,
    val channels: Map<String, MotionChannelSpec>,
)

/** The pieces [build] delivers, in order (after `reverse`), or `null` when it plays on the whole table. */
private fun deliveredPieces(
    rawNode: NodeSpec,
    index: Int,
    build: Build,
    by: DeliveryBy,
    resolveNodeAfterBuild: (NodeSpec, Int) -> NodeSpec,
): List<String>? {
    val (effect, reverse) = when (build) {
        is Build.Enter -> build.effect to (build.stagger?.reverse == true)
        is Build.Exit -> build.effect to (build.stagger?.reverse == true)
        else -> return null
    }
    // The table when the build starts, after every change before it (as the planner resolves it).
    val node = runCatching { resolveNodeAfterBuild(rawNode, index) }.getOrNull() ?: return null
    val table = node.table ?: return null
    if (!PieceDelivery.deliversPieces(BuildEffectRegistry.Standard.find(effect), by, node)) return null
    return TableDelivery.dataPieces(table, by).let { if (reverse) it.reversed() else it }
}

/**
 * The mask of a `perBeat` enter still delivering after every build through [throughBeat], in play
 * order (by beat, then list order), or `null` when the table shows whole. An exit ends a delivery.
 * Builds in [skip] play in the segment and mask their own pieces.
 */
private fun restMask(
    rawNode: NodeSpec,
    slide: SlideSpec,
    resolveNodeAfterBuild: (NodeSpec, Int) -> NodeSpec,
    throughBeat: Int,
    skip: Set<Int>,
): TableRestMask? {
    val lastBeat = slide.beats.lastIndex
    var mask: TableRestMask? = null
    val ordered = rawNode.builds.withIndex().filter { it.value.beat <= throughBeat }.sortedWith(compareBy({ it.value.beat }, { it.index }))
    for ((index, build) in ordered) {
        when (build) {
            is Build.Enter -> {
                mask = null
                if (!build.perBeat || index in skip || !TableDelivery.isTableUnit(build.by)) continue
                val pieces = deliveredPieces(rawNode, index, build, build.by, resolveNodeAfterBuild) ?: continue
                val count = if (throughBeat >= lastBeat) pieces.size else (throughBeat - build.beat + 1).coerceIn(0, pieces.size)
                if (count < pieces.size) mask = TableRestMask(build.by, pieces.toSet(), pieces.take(count).toSet())
            }
            is Build.Exit -> mask = null
            else -> Unit
        }
    }
    return mask
}
