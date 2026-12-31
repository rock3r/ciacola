package dev.sebastiano.ciacola.capture

import dev.sebastiano.ciacola.decks.countOf
import dev.sebastiano.ciacola.timeline.DeckTimelineSnapshot
import dev.sebastiano.ciacola.timeline.StateTimeSpan
import dev.sebastiano.ciacola.timeline.loopBarOriginMs

/** Where a deck time falls: a beat at rest, or a point in the transition that leads into a beat. */
internal data class CaptureLocation(
    val sceneIndex: Int,
    val beat: Int,
    val inTransition: Boolean,
    /** Offset into the transition into [beat], or `null` at rest. */
    val atMs: Int?,
    val transitionMs: Int,
    val timeMs: Int,
)

/** Where the stage has to seek for a deck time, in Animatic terms. */
internal data class CaptureSeek(val stateIndex: Int, val fraction: Float)

/**
 * Maps between deck time (the Studio Timeline's axis) and `(slide, beat, offset)`.
 *
 * The Timeline is a flat list of spans. Each beat has a click hold (the beat at rest). The
 * transition that leads into a beat is everything between the previous hold's end and this
 * beat's hold: a build step inside a slide, or a slide change plus the next slide's entrance.
 */
internal class CaptureTimeline(private val snapshot: DeckTimelineSnapshot) {

    private val holds: List<StateTimeSpan> = snapshot.stateSpans.filter { it.isHold }

    val totalDurationMs: Int get() = snapshot.totalDurationMs

    init {
        require(holds.isNotEmpty()) { "The deck has no beats on its Timeline" }
    }

    /** Deck time where the transition into hold [holdIdx] starts. */
    private fun transitionStartMs(holdIdx: Int): Int =
        if (holdIdx == 0) holds[0].startMs else holds[holdIdx - 1].let { it.startMs + it.durationMs }

    private fun holdIndexOf(sceneIndex: Int, beat: Int): Int {
        val idx = holds.indexOfFirst { it.sceneIndex == sceneIndex && it.frameIndex == beat }
        require(idx >= 0) {
            val beats = holds.count { it.sceneIndex == sceneIndex }
            "Beat $beat is out of range for slide ${sceneIndex + 1} (${countOf(beats, "beat")}, numbered from 0)"
        }
        return idx
    }

    /** Length of the transition that leads into ([sceneIndex], [beat]). */
    fun transitionMs(sceneIndex: Int, beat: Int): Int {
        val idx = holdIndexOf(sceneIndex, beat)
        return holds[idx].startMs - transitionStartMs(idx)
    }

    /**
     * Deck time of ([sceneIndex], [beat]). With [atMs], the time is that far into the transition
     * that leads into the beat, clamped to the moment the beat comes to rest.
     */
    fun timeMsFor(sceneIndex: Int, beat: Int, atMs: Int? = null): Int {
        val idx = holdIndexOf(sceneIndex, beat)
        val hold = holds[idx]
        if (atMs == null) return hold.startMs
        require(atMs >= 0) { "The offset into a transition must be 0 or more, got $atMs" }
        return (transitionStartMs(idx) + atMs).coerceAtMost(hold.startMs)
    }

    /** First and last moment of a beat: the transition that leads into it, then the beat at rest. */
    fun beatRangeMs(sceneIndex: Int, beat: Int): IntRange {
        val idx = holdIndexOf(sceneIndex, beat)
        val hold = holds[idx]
        val end = hold.startMs + hold.durationMs
        // A hold's end is already the first moment of the next transition, except at the end of the deck.
        val last = if (idx == holds.lastIndex) end.coerceAtMost(totalDurationMs) else end - 1
        return transitionStartMs(idx)..last.coerceAtLeast(hold.startMs)
    }

    /** From the last moment at rest before a beat to the moment that beat comes to rest. */
    fun transitionRangeMs(sceneIndex: Int, beat: Int): IntRange {
        val idx = holdIndexOf(sceneIndex, beat)
        require(idx > 0) { "No transition leads into the first beat of the deck" }
        return (transitionStartMs(idx) - 1).coerceAtLeast(holds[idx - 1].startMs)..holds[idx].startMs
    }

    /** Where deck time [timeMs] falls. Times outside the Timeline are clamped to it. */
    fun locate(timeMs: Int): CaptureLocation {
        val t = timeMs.coerceIn(0, totalDurationMs)
        for ((idx, hold) in holds.withIndex()) {
            val start = transitionStartMs(idx)
            val transitionMs = hold.startMs - start
            if (t < hold.startMs && t >= start) {
                return CaptureLocation(hold.sceneIndex, hold.frameIndex, true, t - start, transitionMs, t)
            }
            if (t >= hold.startMs && (t < hold.startMs + hold.durationMs || idx == holds.lastIndex)) {
                return CaptureLocation(hold.sceneIndex, hold.frameIndex, false, null, transitionMs, t)
            }
        }
        val last = holds.last()
        return CaptureLocation(last.sceneIndex, last.frameIndex, false, null, transitionMs(last.sceneIndex, last.frameIndex), t)
    }

    /** The Animatic seek target for deck time [timeMs], the same one Studio's playhead uses. */
    fun seekFor(timeMs: Int): CaptureSeek {
        val (state, fraction) = snapshot.stateFractionForTimeMs(timeMs.coerceIn(0, totalDurationMs))
        return CaptureSeek(state, fraction)
    }

    /** Deck time where slide [sceneIndex] starts, including its incoming transition. */
    fun slideStartMs(sceneIndex: Int): Int = snapshot.slides.firstOrNull { it.sceneIndex == sceneIndex }?.startMs ?: 0

    /** Time since slide [sceneIndex] started, at deck time [timeMs]. */
    fun loopMsFor(timeMs: Long, sceneIndex: Int): Long = (timeMs - slideStartMs(sceneIndex)).coerceAtLeast(0L)

    /**
     * Where loop [loopId] starts on the deck clock for a frame whose stage sits at deck time
     * [stageTimeMs], the same origin Studio's playhead uses: the start of the loop's Timeline bar.
     * A slide's loop bar covers the slide and its incoming and outgoing transitions, so an outgoing
     * slide's loop keeps its phase while the next slide comes in.
     *
     * The bar is chosen from the stage position, never from the loop clock. A loop clock that runs
     * on past the slide (a long loop video, or a large `loopMs`) must keep the origin of the slide
     * on stage, even when the same loop also appears on a later slide. `null` when the loop has no bar.
     */
    fun loopOriginMs(loopId: String, stageTimeMs: Long): Long? {
        val row = snapshot.tracks.firstOrNull { it.trackId == "doc:loop:$loopId" } ?: return null
        return loopBarOriginMs(row, stageTimeMs)
    }

    /** [loopOriginMs] for the stage position of [frame]; the loop clock never picks the bar. */
    fun loopOriginMs(loopId: String, frame: PlannedFrame): Long? = loopOriginMs(loopId, frame.moment.timeMs.toLong())
}
