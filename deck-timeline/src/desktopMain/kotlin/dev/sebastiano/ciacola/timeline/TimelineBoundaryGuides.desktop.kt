package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.Dp
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.floor

/**
 * The purple that marks slide transitions in the timeline. The header band paints its transition
 * chips with it, and the track guides paint their transition columns with a faint version of it.
 */
internal fun timelineTransitionAccent(isDark: Boolean): Color =
    if (isDark) Color(0xFFA77BFF) else Color(0xFF7A4CE0)

/**
 * Times, in track milliseconds, where the track area draws its vertical guides.
 *
 * - [slideBoundariesMs]: the start and end of each slide segment. Each is drawn as a full line.
 * - [beatsMs]: the start of each build step inside a slide that is not also a slide boundary.
 *   Each is drawn as a dotted line.
 * - [transitionRangesMs]: the span of each transition that has a type and a length. Each is drawn
 *   as a faint purple column.
 */
@Immutable
internal data class TimelineGuides(
    val slideBoundariesMs: List<Int>,
    val beatsMs: List<Int>,
    val transitionRangesMs: List<Pair<Int, Int>>,
) {
    companion object {
        val Empty = TimelineGuides(emptyList(), emptyList(), emptyList())
    }
}

/**
 * Builds the guide times from the header band [entries], so the guides use exactly the slide,
 * beat and transition positions that the header band draws above the tracks.
 */
internal fun buildTimelineGuides(entries: List<HeaderBandEntry>): TimelineGuides {
    val boundaries = sortedSetOf<Int>()
    val beats = sortedSetOf<Int>()
    val transitions = ArrayList<Pair<Int, Int>>()
    for (entry in entries) {
        when (entry) {
            is HeaderBandEntry.Slide -> {
                boundaries += entry.startMs
                boundaries += entry.endMs
            }
            is HeaderBandEntry.Beat -> beats += entry.startMs
            is HeaderBandEntry.Transition -> {
                if (entry.info.transitionSpec.type != TransitionType.None && entry.info.segmentMs > 0) {
                    transitions += entry.startMs to entry.endMs
                }
            }
        }
    }
    beats.removeAll(boundaries)
    return TimelineGuides(boundaries.toList(), beats.toList(), transitions)
}

/** Guide positions in track-lane pixels: the same x the header band and ruler use. */
@Immutable
internal data class TimelineGuideXs(
    val slideBoundaryXs: List<Float>,
    val beatXs: List<Float>,
    val transitionXRanges: List<Pair<Float, Float>>,
)

/**
 * Maps [guides] to x positions on [surface] with [viewport]. It keeps only the guides that are
 * visible in a lane [widthPx] wide.
 */
internal fun timelineGuideXs(
    guides: TimelineGuides,
    viewport: TimelineViewportState,
    surface: TimelineSurface,
    widthPx: Float,
): TimelineGuideXs {
    fun x(ms: Int) = viewport.xForTime(ms.toFloat(), surface)
    fun visible(x: Float) = x in -1f..(widthPx + 1f)
    return TimelineGuideXs(
        slideBoundaryXs = guides.slideBoundariesMs.map(::x).filter(::visible),
        beatXs = guides.beatsMs.map(::x).filter(::visible),
        transitionXRanges = guides.transitionRangesMs
            .map { (start, end) -> x(start) to x(end) }
            .filter { (x0, x1) -> x1 >= 0f && x0 <= widthPx },
    )
}

/** Colors of the track guides. All of them stay faint so bars on top keep full contrast. */
@Immutable
internal data class TimelineGuideColors(
    val slideBoundary: Color,
    val beat: Color,
    val transitionFill: Color,
)

internal fun timelineGuideColors(isDark: Boolean, lineColor: Color): TimelineGuideColors =
    TimelineGuideColors(
        slideBoundary = lineColor.copy(alpha = if (isDark) 0.32f else 0.30f),
        beat = lineColor.copy(alpha = if (isDark) 0.40f else 0.38f),
        transitionFill = timelineTransitionAccent(isDark).copy(alpha = if (isDark) 0.08f else 0.06f),
    )

/**
 * Draws the slide, beat and transition guides behind the content of the track list, in one draw
 * pass. The lane starts [laneStartDp] from the left edge, after the label column. The guides only
 * draw, so they never take pointer input and never change layout. The draw reads the viewport
 * state, so zoom and scroll only redraw it.
 */
internal fun Modifier.timelineBoundaryGuides(
    guides: () -> TimelineGuides,
    viewport: TimelineViewportState,
    surface: TimelineSurface,
    laneStartDp: () -> Dp,
    colors: TimelineGuideColors,
): Modifier = drawBehind {
    val laneStart = laneStartDp().toPx()
    val laneWidth = size.width - laneStart
    if (laneWidth <= 0f) return@drawBehind
    val xs = timelineGuideXs(guides(), viewport, surface, laneWidth)
    val dotted = PathEffect.dashPathEffect(floatArrayOf(1f, 3f))
    clipRect(left = laneStart) {
        for ((x0, x1) in xs.transitionXRanges) {
            val left = laneStart + x0.coerceAtLeast(0f)
            val right = laneStart + x1.coerceAtMost(laneWidth)
            if (right > left) {
                drawRect(colors.transitionFill, topLeft = Offset(left, 0f), size = Size(right - left, size.height))
            }
        }
        // Snap hairlines to the pixel centre so they stay 1px and crisp at every zoom.
        for (x in xs.beatXs) {
            val px = floor(laneStart + x) + 0.5f
            drawLine(colors.beat, Offset(px, 0f), Offset(px, size.height), strokeWidth = 1f, pathEffect = dotted)
        }
        for (x in xs.slideBoundaryXs) {
            val px = floor(laneStart + x) + 0.5f
            drawLine(colors.slideBoundary, Offset(px, 0f), Offset(px, size.height), strokeWidth = 1f)
        }
    }
}
