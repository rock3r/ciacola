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
