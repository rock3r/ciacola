package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.SlideSpec

/** The steps of a slide that a clock segment plays between, and the step whose builds play, if any. */
internal data class SlideBeatContext(
    val fromBeat: Int,
    val toBeat: Int,
    val activeBuildBeat: Int?,
    val isRestingOnSlide: Boolean,
)

internal fun resolveSlideBeatsForClock(
    slide: SlideSpec,
    clock: DeckClock,
    lastBeat: Int,
): SlideBeatContext = when (val seg = clock.segment) {
    is DocSegment.Rest -> {
        if (seg.slideId == slide.id) {
            val b = seg.beat.coerceIn(0, lastBeat)
            SlideBeatContext(b, b, activeBuildBeat = null, isRestingOnSlide = true)
        } else {
            SlideBeatContext(0, 0, activeBuildBeat = null, isRestingOnSlide = true)
        }
    }
    is DocSegment.AtStart -> {
        SlideBeatContext(0, 0, activeBuildBeat = null, isRestingOnSlide = true)
    }
    is DocSegment.Entrance -> {
        if (seg.slideId == slide.id) {
            SlideBeatContext(0, 0, activeBuildBeat = 0, isRestingOnSlide = false)
        } else {
            SlideBeatContext(0, 0, activeBuildBeat = null, isRestingOnSlide = true)
        }
    }
    is DocSegment.Beat -> {
        if (seg.slideId == slide.id) {
            val f = seg.fromBeat.coerceIn(0, lastBeat)
            val t = (f + 1).coerceIn(0, lastBeat)
            SlideBeatContext(f, t, activeBuildBeat = t, isRestingOnSlide = false)
        } else {
            SlideBeatContext(0, 0, activeBuildBeat = null, isRestingOnSlide = true)
        }
    }
    is DocSegment.Cross -> {
        when (slide.id) {
            seg.fromSlideId -> SlideBeatContext(lastBeat, lastBeat, activeBuildBeat = null, isRestingOnSlide = true)
            seg.toSlideId -> SlideBeatContext(0, 0, activeBuildBeat = null, isRestingOnSlide = true)
            else -> SlideBeatContext(0, 0, activeBuildBeat = null, isRestingOnSlide = true)
        }
    }
}
