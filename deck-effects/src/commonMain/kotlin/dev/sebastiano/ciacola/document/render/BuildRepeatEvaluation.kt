package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import dev.bnorm.storyboard.easel.LocalExportEmittedFrameIndex
import dev.bnorm.storyboard.easel.LocalExportFps
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.BuildRepeatTiming
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PieceSchedule
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.TrackRepeat
import dev.sebastiano.ciacola.document.drawnTimeAt
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.theme.LocalAmbientLoopsPaused

/**
 * A looping emphasis still playing while its beat is held, or while its slide leaves after that: the
 * plan of the segment that entered the beat and the time on that segment's clock ([plan]'s length
 * plus the time since the hold began).
 */
@Immutable
data class HeldLoop(val plan: SegmentPlan, val timeMs: Float)

/** Linear progress of [durationMs] starting at [startMs], at segment time [tMs]. */
internal fun rawProgress(tMs: Float, startMs: Int, durationMs: Int): Float {
    if (durationMs <= 0) {
        return if (startMs <= 0) {
            if (tMs > 0f) 1f else 0f
        } else {
            if (tMs >= startMs.toFloat()) 1f else 0f
        }
    }
    return ((tMs - startMs.toFloat()) / durationMs.toFloat()).coerceIn(0f, 1f)
}

private fun TrackPlan.activeRepeat(reducedMotion: Boolean): TrackRepeat? = repeat?.takeIf { !reducedMotion }

/**
 * Progress of this track (or of its piece starting [slotStartMs] in) at segment time [tMs]:
 * repeated tracks fold each pass, so the effect's own curve eases every pass.
 */
internal fun TrackPlan.progressFor(tMs: Float, slotStartMs: Int, slotDurationMs: Int, reducedMotion: Boolean): Float {
    val drawnMs = drawnTimeFor(tMs, slotStartMs, slotDurationMs)
    val rep = activeRepeat(reducedMotion) ?: return rawProgress(drawnMs, startMs + slotStartMs, slotDurationMs)
    return BuildRepeatTiming.progress(drawnMs - startMs - slotStartMs, rep)
}

/**
 * The time that the piece starting [slotStartMs] in is drawn at ([drawnTimeAt]). [rawProgress] starts an
 * instant piece at 0 only after 0, so that piece takes the real time: else it would come a step late.
 */
internal fun TrackPlan.drawnTimeFor(tMs: Float, slotStartMs: Int, slotDurationMs: Int): Float =
    if (slotDurationMs <= 0 && startMs + slotStartMs <= 0) tMs else drawnTimeAt(tMs)

/** Piece schedule the text renderer draws: a loop's slots run for the whole loop horizon. */
internal fun TrackPlan.textSchedule(reducedMotion: Boolean): PieceSchedule? =
    if (activeRepeat(reducedMotion)?.loops == true) loopPieces ?: pieces else pieces

/**
 * Span of [textSchedule], which bounds the text renderer's elapsed time. A loop on whole text has no
 * pieces, and it still needs the time of all the passes that [textCurve] folds.
 */
internal fun TrackPlan.textSpanMs(reducedMotion: Boolean): Int {
    val loop = activeRepeat(reducedMotion)?.takeIf { it.loops } ?: return durationMs
    return loopPieces?.spanMs ?: (loop.passMs * loop.renderPasses)
}

/** [curve] folded over this track's passes for the text renderer, which times each piece itself. */
internal fun TrackPlan.textCurve(curve: CurveV2?, reducedMotion: Boolean): CurveV2? {
    val rep = activeRepeat(reducedMotion) ?: return curve
    return CurveV2.Repeat(inner = curve ?: this.curve.toCurveV2(), passes = rep.renderPasses, autoReverse = rep.autoReverse)
}

/** Looping emphasis builds of [rawNode] that keep playing while [beat] is held. */
internal fun heldLoopBuilds(rawNode: NodeSpec, beat: Int, heldLoop: HeldLoop?, reducedMotion: Boolean): List<Pair<Int, Build>> {
    if (heldLoop == null || reducedMotion) return emptyList()
    return rawNode.builds.withIndex()
        .filter { (_, b) -> b is Build.Emphasis && b.beat == beat && b.repeat == BuildRepeat.Loop }
        .map { it.index to it.value }
}

/** True when [node] itself loops an emphasis on [beat]. */
internal fun loopsAtBeat(node: NodeSpec, beat: Int): Boolean =
    node.builds.any { it is Build.Emphasis && it.beat == beat && it.repeat == BuildRepeat.Loop }

/** True when [node] or a node inside it loops an emphasis on [beat]. */
internal fun containsLoopAtBeat(node: NodeSpec, beat: Int): Boolean =
    loopsAtBeat(node, beat) || node.children.any { containsLoopAtBeat(it, beat) }

/** True when a node on [slide] (at any depth) loops an emphasis on [beat]. */
internal fun slideLoopsAtBeat(slide: SlideSpec, beat: Int): Boolean = slide.nodes.any { containsLoopAtBeat(it, beat) }

/**
 * The beat whose loops [slide] can play in [segment]: the one it rests on, or its last one while the
 * transition to the next slide plays. `null` in any other segment.
 */
internal fun heldLoopBeat(slide: SlideSpec, segment: DocSegment): Int? = when (segment) {
    is DocSegment.Rest -> segment.beat.takeIf { segment.slideId == slide.id }
    is DocSegment.Cross -> slide.beats.lastIndex.coerceAtLeast(0).takeIf { segment.fromSlideId == slide.id }
    else -> null
}

/**
 * The [HeldLoop] for [slide] while [segment] rests on one of its beats with a looping emphasis, or
 * leaves the slide after such a rest. `null` in any other segment.
 */
internal fun heldLoopFor(
    slide: SlideSpec,
    segment: DocSegment,
    reducedMotion: Boolean,
    heldMillis: (DocSegment) -> Long?,
    planForBeat: (Int) -> SegmentPlan,
): HeldLoop? {
    val beat = heldLoopBeat(slide, segment) ?: return null
    if (reducedMotion || !slideLoopsAtBeat(slide, beat)) return null
    val held = heldMillis(segment) ?: return null
    val plan = planForBeat(beat)
    return HeldLoop(plan = plan, timeMs = plan.segmentMs + held.toFloat())
}

/**
 * Reads the [HeldLoop] of [slide] in [segment], or `null` when no loop can play. A slide that leaves
 * plays its loops only when [session] held its last beat before, so a transition without a hold
 * before it shows the loops at rest. Only slides with a loop to play read the export's frame here.
 */
@Composable
internal fun rememberHeldLoopProvider(
    slide: SlideSpec,
    segment: DocSegment,
    session: RenderSession,
    renderCache: DocumentRenderCache,
    reducedMotion: Boolean,
): (() -> HeldLoop?)? {
    val canLoop = remember(slide, segment, session, reducedMotion) {
        val beat = heldLoopBeat(slide, segment)
        beat != null && !reducedMotion && session.purpose != RenderPurpose.Still && session.playsHeldLoops &&
            slideLoopsAtBeat(slide, beat) && (segment is DocSegment.Rest || session.holdsRest(slide.id, beat))
    }
    if (!canLoop) return null
    val exportFrame = LocalExportEmittedFrameIndex.current
    val exportFps = LocalExportFps.current
    val ambientPaused = LocalAmbientLoopsPaused.current
    return remember(slide, segment, session, renderCache, exportFrame, exportFps, ambientPaused) {
        {
            heldLoopFor(
                slide = slide,
                segment = segment,
                reducedMotion = false,
                heldMillis = { seg -> session.heldRestMillis(seg, exportFrame, exportFps, ambientPaused) },
                planForBeat = { renderCache.segmentPlan(slide.id, beat = it) },
            )
        }
    }
}
