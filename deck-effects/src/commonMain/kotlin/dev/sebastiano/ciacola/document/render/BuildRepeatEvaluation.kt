package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Immutable
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildRepeat
import dev.sebastiano.ciacola.document.BuildRepeatTiming
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PieceSchedule
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.TrackRepeat
import dev.sebastiano.ciacola.effects.v2.CurveV2

/**
 * A looping emphasis still playing while its beat is held: the plan of the segment that entered
 * the beat and the time on that segment's clock ([plan]'s length plus how long the beat has been
 * held).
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
    val rep = activeRepeat(reducedMotion) ?: return rawProgress(tMs, startMs + slotStartMs, slotDurationMs)
    return BuildRepeatTiming.progress(tMs - startMs - slotStartMs, rep)
}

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

/** True when a node on [slide] (at any depth) loops an emphasis on [beat]. */
internal fun slideLoopsAtBeat(slide: SlideSpec, beat: Int): Boolean {
    fun loops(node: NodeSpec): Boolean =
        node.builds.any { it is Build.Emphasis && it.beat == beat && it.repeat == BuildRepeat.Loop } ||
            node.children.any(::loops)
    return slide.nodes.any(::loops)
}

/**
 * The [HeldLoop] for [slide] while [segment] rests on one of its beats with a looping emphasis,
 * or `null` (also while animating, so the next rest starts its count afresh).
 */
internal fun heldLoopFor(
    slide: SlideSpec,
    segment: DocSegment,
    reducedMotion: Boolean,
    heldMillis: (DocSegment) -> Long?,
    planForBeat: (Int) -> SegmentPlan,
): HeldLoop? {
    val rest = segment as? DocSegment.Rest
    if (rest == null) {
        heldMillis(segment)
        return null
    }
    if (rest.slideId != slide.id || reducedMotion || !slideLoopsAtBeat(slide, rest.beat)) return null
    val held = heldMillis(segment) ?: return null
    val plan = planForBeat(rest.beat)
    return HeldLoop(plan = plan, timeMs = plan.segmentMs + held.toFloat())
}
