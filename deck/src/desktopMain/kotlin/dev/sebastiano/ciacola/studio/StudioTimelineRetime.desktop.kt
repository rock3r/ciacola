package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.timeline.DeckTimelineSnapshot
import dev.sebastiano.ciacola.timeline.StateTimeSpan

/**
 * Where a parked playhead belongs after the timeline was re-planned from [before] to [after], for
 * example after a reload from disk or an edit to the timing of a build.
 *
 * The playhead keeps its stage state and its offset into that state's span. When nothing before
 * the span changed, the playhead keeps its time. When an earlier slide got longer or shorter, the
 * playhead moves with its span. When the span got shorter than the offset, the playhead lands at
 * the end of the span, so the stage stays in the same build step.
 *
 * Returns `null` when the state of the playhead no longer exists in [after].
 */
internal fun remapPlayheadAfterRetime(before: DeckTimelineSnapshot, after: DeckTimelineSnapshot, playheadMs: Int): Int? {
    val oldSpan = before.spanAtTimeMs(playheadMs) ?: return null
    val newSpan = after.stateSpans.firstOrNull { it.stateIndex == oldSpan.stateIndex && it.isHold == oldSpan.isHold }
        ?: return null
    val offset = (playheadMs - oldSpan.startMs).coerceAtLeast(0)
    val maxOffset = if (newSpan == after.stateSpans.last()) newSpan.durationMs else (newSpan.durationMs - 1)
    return newSpan.startMs + offset.coerceAtMost(maxOffset.coerceAtLeast(0))
}

/** The span that [DeckTimelineSnapshot.stateFractionForTimeMs] resolves [timeMs] to. */
private fun DeckTimelineSnapshot.spanAtTimeMs(timeMs: Int): StateTimeSpan? {
    if (stateSpans.isEmpty()) return null
    val clamped = timeMs.coerceIn(0, totalDurationMs.coerceAtLeast(1))
    return stateSpans.firstOrNull { span ->
        (span.durationMs > 0 || span == stateSpans.last()) &&
            (clamped < span.startMs + span.durationMs || span == stateSpans.last())
    } ?: stateSpans.last()
}

/**
 * How long the segment that the stage is paused or playing inside was when its scene was composed.
 *
 * Compose fixes the length of a running transition when the segment starts. A new document changes
 * the plan, but not that length, and a seek inside the segment does not either. The stage would then
 * read each fraction of the new plan as a fraction of the old length, so it shows a different moment
 * than the playhead and never reaches the end of a segment that got longer. Only a rebuilt scene has
 * the new length, so the sync effects rebuild it when [isOutdated] says so.
 */
internal class ComposedSegmentLength {
    private var stateIndex = -1
    private var durationMs = 0

    /** Whether a seek in place to [fraction] of segment [stateIndex] would use a length that [snapshot] changed. */
    fun isOutdated(snapshot: DeckTimelineSnapshot, stateIndex: Int, fraction: Float): Boolean =
        fraction > 0f && stateIndex == this.stateIndex && snapshot.segmentDurationMs(stateIndex) != durationMs

    /**
     * Remembers the segment between states [from] and [to], planned as in [snapshot]. Call it when the
     * stage enters a segment, by any navigation, and after each seek. A stage that rests on a state
     * ([from] equals [to]) is in no segment: Compose starts a new transition when it leaves that state.
     */
    fun record(snapshot: DeckTimelineSnapshot, from: Int, to: Int) {
        stateIndex = if (to == from + 1) from else -1
        durationMs = snapshot.segmentDurationMs(from)
    }
}

private fun DeckTimelineSnapshot.segmentDurationMs(stateIndex: Int): Int =
    stateSpans.firstOrNull { it.stateIndex == stateIndex && !it.isHold }?.durationMs ?: 0
