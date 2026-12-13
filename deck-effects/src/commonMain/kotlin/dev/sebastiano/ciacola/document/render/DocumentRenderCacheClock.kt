package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.RootSegment

/**
 * The duration the document plans for an active [segment], in ms: the same value the duration
 * carriers hand to the root transition. `0` for a resting segment or one without a plan.
 */
internal fun DocumentRenderCache.plannedSegmentMs(segment: DocSegment): Int = when (segment) {
    is DocSegment.Cross -> transitionPlan(segment.fromSlideId, segment.toSlideId).segmentMs
    is DocSegment.Entrance -> segmentPlan(segment.slideId, beat = 0).segmentMs
    is DocSegment.Beat -> segmentPlan(segment.slideId, beat = segment.fromBeat + 1).segmentMs
    is DocSegment.Rest, is DocSegment.AtStart -> 0
}

/**
 * Maps [root] onto a [DeckClock], filling in the planned duration while the root transition
 * does not know its own yet.
 *
 * On the first frame(s) of a segment the root transition can report a 0 ms duration, because
 * the duration carriers that the scenes mount have not registered yet. A 0 ms clock reads as
 * already finished (`progress() == 1`) while its time still says "start", so a Magic Move would
 * paint the incoming slide's background under the outgoing slide's layout for those frames, and
 * a backward segment would show its far end. Using the planned duration keeps time and progress
 * consistent: forward segments start at 0 and backward segments start at their end.
 */
internal fun DocumentRenderCache.deckClockFor(root: RootSegment): DeckClock {
    val clock = DeckClock.fromRootSegment(root, nonSkippedSlides)
    if (!root.active || root.effMs > 0f || clock.isResting) return clock
    val plannedMs = plannedSegmentMs(clock.segment)
    if (plannedMs <= 0) return clock
    return DeckClock.fromRootSegment(root.copy(effMs = plannedMs.toFloat()), nonSkippedSlides)
}

/**
 * Maps the root transition's structure onto the structural [DeckClock] that composition reads.
 *
 * Within a slide it fills in the planned duration as [deckClockFor] does, so the first frame of a
 * beat or entrance already has the clock that the rest of the segment has. Otherwise every slide
 * node would compose a second time, one frame in, only because the duration arrived. A slide
 * change keeps the clock as the root transition reports it.
 */
internal fun DocumentRenderCache.structuralClockFor(root: RootSegment): DeckClock {
    val clock = DeckClock.fromRootSegment(root, nonSkippedSlides)
    return if (clock.segment is DocSegment.Cross) clock else deckClockFor(root)
}
