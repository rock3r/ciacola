package dev.sebastiano.ciacola.document

/**
 * The slide a loop start on this segment refers to: the slide on stage, or the incoming slide of a
 * cross-slide transition.
 */
internal fun DocSegment.loopStartSlideId(): String = when (this) {
    is DocSegment.Rest -> slideId
    is DocSegment.AtStart -> slideId
    is DocSegment.Beat -> slideId
    is DocSegment.Entrance -> slideId
    is DocSegment.Cross -> toSlideId
}

/**
 * The highest beat already reached on [loopStartSlideId] at this segment: `-1` before the beat-0
 * entrance (and during the incoming transition), else the beat whose click has happened.
 */
internal fun DocSegment.reachedBeat(): Int = when (this) {
    is DocSegment.Cross -> -1
    is DocSegment.AtStart -> -1
    is DocSegment.Entrance -> 0
    is DocSegment.Rest -> beat
    is DocSegment.Beat -> fromBeat + 1
}

/** Whether this start's anchor has been reached at [segment] on its slide (the delay is applied separately). */
internal fun LoopStartSpec.isReached(segment: DocSegment, slides: List<SlideSpec>): Boolean = when (after) {
    LoopStartAnchor.Slide -> true
    LoopStartAnchor.TransitionEnd -> segment !is DocSegment.Cross
    LoopStartAnchor.Beat -> {
        val slide = slides.firstOrNull { it.id == segment.loopStartSlideId() }
        val lastBeat = ((slide?.beats?.size ?: 1) - 1).coerceAtLeast(0)
        segment.reachedBeat() >= (anchorBeat ?: 0).coerceAtMost(lastBeat)
    }
}

/**
 * Whether [loopId] already runs when [slideId] starts to appear, in a deck that plays in order: the
 * slide that plays before it shows the same shared loop on its last beat, where every start is reached.
 * The start then does not apply on [slideId].
 */
internal fun DeckDocument.carriesLoopInto(slideId: String, loopId: String): Boolean = slideCarryingLoopInto(slideId, loopId) != null

/**
 * The slide on which the run of [loopId] that plays on [slideId] began, in a deck that plays in order:
 * [slideId] itself, or the first of the slides that carried the loop into it.
 */
internal fun DeckDocument.loopRunStartSlideId(slideId: String, loopId: String): String =
    generateSequence(slideId) { slideCarryingLoopInto(it, loopId) }.last()

/** The slide that plays before [slideId], when it still shows [loopId] on its last beat. */
private fun DeckDocument.slideCarryingLoopInto(slideId: String, loopId: String): String? {
    val played = slides.filterNot { it.skipped }
    val previous = played.getOrNull(played.indexOfFirst { it.id == slideId } - 1) ?: return null
    val shown = ZoomNavigation.resolveReprise(previous, slides.associateBy { it.id })
    val lastBeat = shown.beats.lastIndex.coerceAtLeast(0)
    // The id of a shared loop is "specimen/name".
    val specimenRef = loopId.substringBeforeLast('/')
    val carries = SegmentStaggerOrdering.flattenSlideNodes(shown.nodes.map { JsonMergePatch.resolveNodeAtBeat(it, lastBeat) })
        .any { it.node.specimen?.ref == specimenRef }
    return previous.id.takeIf { carries }
}
