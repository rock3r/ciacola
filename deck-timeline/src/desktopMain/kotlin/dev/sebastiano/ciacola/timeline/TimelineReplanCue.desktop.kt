package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import dev.sebastiano.ciacola.ui.StudioChangeCue

/** A time range of the master timeline that a re-plan changed, in milliseconds. */
@Immutable
data class TimelineCueSpan(val startMs: Int, val endMs: Int)

/**
 * The build steps that changed between two plans of the timeline, for the re-plan cue (#514).
 *
 * Only steps whose own content changed count. A slide that only moved in time, because a slide
 * before it grew or shrank, has no span: the cue shows where the change is, not everything it moved.
 *
 * - A slide that gained steps: the new steps. They are found after the steps both plans share at
 *   the start of the slide.
 * - A slide that lost steps: the whole slide, as it is now.
 * - A slide with the same number of steps: each step whose length or settings changed.
 * - A slide that is new in [after]: the whole slide.
 *
 * Before the first plan ([before] has no steps) there is nothing to compare, so there is no span.
 */
fun timelineReplanCueSpans(before: List<DocumentBeatHeaderInfo>, after: List<DocumentBeatHeaderInfo>): List<TimelineCueSpan> {
    if (before.isEmpty()) return emptyList()
    val beforeBySlide = before.groupBy { it.slideId }.mapValues { (_, beats) -> beats.sortedBy { it.beatIndex } }
    return after.groupBy { it.slideId }.flatMap { (slideId, unsorted) ->
        val now = unsorted.sortedBy { it.beatIndex }
        val was = beforeBySlide[slideId]
        when {
            was == null || now.size < was.size -> listOf(span(now.first(), now.last()))
            now.size > was.size -> {
                val shared = was.indices.firstOrNull { !sameStep(was[it], now[it]) } ?: was.size
                val added = now.subList(shared, shared + (now.size - was.size))
                listOf(span(added.first(), added.last()))
            }
            else -> now.indices.filter { !sameStep(was[it], now[it]) }.map { span(now[it], now[it]) }
        }
    }.sortedBy { it.startMs }
}

private fun sameStep(a: DocumentBeatHeaderInfo, b: DocumentBeatHeaderInfo): Boolean =
    a.segmentMs == b.segmentMs && a.beatSpec == b.beatSpec

private fun span(first: DocumentBeatHeaderInfo, last: DocumentBeatHeaderInfo): TimelineCueSpan =
    TimelineCueSpan(first.startMs, last.startMs + last.segmentMs)

/**
 * Plans the timeline now and, when the steps changed since [before], starts the re-plan cue on
 * them. Studio calls it after Add Build Step, Undo and Redo: changes the user did not make in the
 * timeline itself.
 */
fun DocumentTimelineController.cueReplanSince(before: DocumentTimelineSnapshot) {
    val after = refreshSnapshot()
    val spans = timelineReplanCueSpans(before.beatHeaders, after.beatHeaders)
    if (spans.isNotEmpty()) replanCue.show(spans)
}

/**
 * Draws [cue] over the content as a soft [accent] fill on each changed span, placed with [xForTime].
 * A span narrower than [minWidth] (a new, empty build step has no length) is drawn [minWidth] wide
 * around its centre, as wide as the step's tick. It only draws, so the band keeps its layout and its input.
 */
internal fun Modifier.timelineReplanCue(
    cue: StudioChangeCue<List<TimelineCueSpan>>,
    accent: Color,
    minWidth: Dp,
    xForTime: (Float) -> Float,
): Modifier = drawWithContent {
    drawContent()
    val alpha = cue.alpha
    val spans = cue.target
    if (alpha <= 0f || spans == null) return@drawWithContent
    val fill = accent.copy(alpha = StudioChangeCue.FILL_ALPHA * alpha)
    val minWidthPx = minWidth.toPx()
    for (span in spans) {
        val start = xForTime(span.startMs.toFloat())
        val end = xForTime(span.endMs.toFloat())
        val grow = ((minWidthPx - (end - start)) / 2f).coerceAtLeast(0f)
        val left = (start - grow).coerceAtLeast(0f)
        val right = (end + grow).coerceAtMost(size.width)
        if (right > left) drawRect(fill, topLeft = Offset(left, 0f), size = Size(right - left, size.height))
    }
}
