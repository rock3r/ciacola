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
