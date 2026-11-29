package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.sim.SimSegment

/** Maps the deck clock onto the [SimSegment] a simulation on one slide sees. */
object SimulationSegments {
    /**
     * The segment [slideId] is in at [clock], or `null` when the slide is not involved. A slide is
     * [SimSegment.Arriving] while a cross-slide transition brings it in and [SimSegment.Leaving]
     * while one takes it out (in either playback direction).
     */
    fun of(clock: DeckClock, slideId: String, lastBeat: Int): SimSegment? =
        when (val segment = clock.segment) {
            is DocSegment.Rest -> if (segment.slideId == slideId) SimSegment.Rest(segment.beat) else null
            is DocSegment.AtStart -> if (segment.slideId == slideId) SimSegment.AtStart else null
            is DocSegment.Entrance -> if (segment.slideId == slideId) SimSegment.Entrance else null
            is DocSegment.Beat -> if (segment.slideId == slideId) SimSegment.Beat(segment.fromBeat) else null
            is DocSegment.Cross -> when (slideId) {
                segment.toSlideId -> SimSegment.Arriving
                segment.fromSlideId -> SimSegment.Leaving(lastBeat)
                else -> null
            }
        }
}
