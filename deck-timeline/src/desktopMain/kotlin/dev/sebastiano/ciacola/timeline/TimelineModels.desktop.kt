package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Immutable
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import java.util.Locale

/** Visual rest between beats: the deck waits for a click here (not part of real playback time). */
internal const val CLICK_HOLD_MS = 1_500

/**
 * Shortest hold drawn for an `autoAdvanceMs: 0` beat. At runtime the deck moves on at once, but
 * [DeckTimelineSnapshot.stateFractionForTimeMs] and [timelinePlayheadLocation] skip zero-length
 * spans. With a 0 ms hold, the beat's own time would resolve to the next step (or the slide's end
 * state) instead of the beat at rest. One millisecond keeps that resting point and is not visible.
 */
internal const val MIN_AUTO_ADVANCE_HOLD_MS = 1

/**
 * How long [beat] rests on the Timeline. A beat with `autoAdvanceMs` moves on by itself after that
 * delay when presenting (`AutoAdvanceController.onForwardAdvanceArrived`), also into the next slide
 * from a slide's last beat. Any other beat waits for a click, drawn as [CLICK_HOLD_MS].
 */
internal fun beatHoldMs(beat: BeatSpec): Int =
    beat.autoAdvanceMs?.coerceAtLeast(MIN_AUTO_ADVANCE_HOLD_MS) ?: CLICK_HOLD_MS

data class SlideSectionBar(
    val sceneIndex: Int,
    val label: String,
    val startMs: Int,
    val endMs: Int,
    val overlapInMs: Int,
    val overlapOutMs: Int,
    val beatCount: Int,
)

data class EventBeatLine(
    val beatGlobalIndex: Int,
    val stateIndex: Int,
    val sceneIndex: Int,
    val frameIndex: Int,
    val timeMs: Int,
    val segmentDurationMs: Int,
    val isSlideBoundary: Boolean,
    val isInjected: Boolean,
)

data class TimelineBlockBar(
    val id: String,
    val trackId: String,
    val label: String,
    val category: TrackCategory,
    val sceneIndex: Int,
    val endSceneIndex: Int = sceneIndex,
    val triggerBeatInScene: Int,
    val startMs: Int,
    val durationMs: Int,
    val delayMs: Int = 0,
    val staggerIndex: Int? = null,
    val staggerCount: Int? = null,
    val staggerStepMs: Int? = null,
    val morphDurationMs: Int? = null,
    val loopId: String? = null,
    val loopPeriodMs: Long? = null,
    val sharedKey: String? = null,
    val defaultOffsetXDp: Float = 0f,
    val defaultOffsetYDp: Float = 0f,
    /**
     * What the bar's start waits for, in timeline ms: the end of the animation it follows when it
     * is chained, else the click (or, on step 0, the slide's arrival). `null` when the bar starts
     * right there and is not chained. The lane draws a dotted line from here to the bar.
     */
    val leadAnchorMs: Int? = null,
    /** What [leadAnchorMs] is, for the tooltip. */
    val startTrigger: TimelineStartTrigger = TimelineStartTrigger.Click,
    /** The bar starts after another animation ends (`after`, or an earlier build of its element). */
    val isChained: Boolean = false,
    /**
     * The bar is an emphasis that plays back to its start after each pass. The lane and the Animate
     * pane draw this as an icon, not as text in [label] (#201).
     */
    val autoReverse: Boolean = false,
)

/** What a timeline bar's start waits for. */
enum class TimelineStartTrigger(private val what: String) {
    /** A click opens the bar's step. */
    Click("the click"),

    /** Step 0: the slide's arrival. */
    SlideStart("the slide"),

    /** The end of the animation it is chained to (`after`, or an earlier build of its element). */
    PreviousEnd("the animation before it ends"),
    ;

    /** The tooltip line for a bar that starts [delayMs] after this trigger, in the timeline's time format. */
    fun describe(delayMs: Int): String = when {
        delayMs > 0 -> {
            val unit = if (delayMs < 1_000) TimelineRulerUnit.Millis else TimelineRulerUnit.Seconds
            "Starts ${formatTimelineTime(delayMs, unit, fractionDigits = 1)} after $what"
        }
        this == PreviousEnd -> "Starts when $what"
        else -> "Starts with $what"
    }
}

/** The trigger of [track] on step [beatIndex] (see [TimelineStartTrigger]). */
internal fun timelineStartTrigger(track: dev.sebastiano.ciacola.document.TrackPlan, beatIndex: Int): TimelineStartTrigger = when {
    track.isSequenced -> TimelineStartTrigger.PreviousEnd
    beatIndex == 0 -> TimelineStartTrigger.SlideStart
    else -> TimelineStartTrigger.Click
}

/**
 * The [TimelineBlockBar.leadAnchorMs] of [track] within its step: the end of the animation it
 * follows when it is chained, else 0 (the click, or the slide's arrival on step 0). `null` when
 * the bar is not chained and starts at 0, so there is nothing to bind and no delay to show. The
 * gap covers every source of delay: the build's own, its step's phase, stagger, and the chain.
 */
internal fun timelineLeadAnchorMs(track: dev.sebastiano.ciacola.document.TrackPlan): Int? {
    val anchor = if (track.isSequenced) track.dependencyEndMs.coerceIn(0, track.startMs) else 0
    return anchor.takeIf { track.isSequenced || track.startMs > it }
}

/**
 * One timeline row. [label] is the full description (build or target slide, and element) for the
 * tooltip and the search. The track list shows [name] (the element) followed by [kind] (`Enter`,
 * `Change`, `Exit`, `Magic Move`, `Loop`) in the secondary text colour.
 *
 * Immutable: the plan builds a new row for each change and never edits [blocks]. Compose compares
 * rows by value, so a re-plan that leaves a row equal does not recompose it.
 */
@Immutable
data class TimelineTrackRow(
    val trackId: String,
    val label: String,
    val category: TrackCategory,
    val sceneIndex: Int?,
    val indentLevel: Int = 0,
    val blocks: List<TimelineBlockBar>,
    val name: String = label,
    val kind: String? = null,
)

data class StateTimeSpan(
    val stateIndex: Int,
    val sceneIndex: Int,
    val frameIndex: Int,
    val startMs: Int,
    val durationMs: Int,
    val isBoundary: Boolean,
    /** A click hold: the deck rests on Value state [stateIndex] (fraction 0) for the whole span. */
    val isHold: Boolean = false,
)

data class DeckTimelineSnapshot(
    val totalDurationMs: Int,
    val slides: List<SlideSectionBar>,
    val eventBeats: List<EventBeatLine>,
    val tracks: List<TimelineTrackRow>,
    val stateSpans: List<StateTimeSpan> = emptyList(),
) {
    fun stateFractionForTimeMs(timeMs: Int): Pair<Int, Float> {
        if (stateSpans.isEmpty()) return 0 to 0f
        val clamped = timeMs.coerceIn(0, totalDurationMs.coerceAtLeast(1))
        for (span in stateSpans) {
            if (span.durationMs <= 0 && span != stateSpans.last()) continue
            val end = span.startMs + span.durationMs
            if (clamped < end || span == stateSpans.last()) {
                if (span.isHold) return span.stateIndex to 0f
                val frac = if (span.durationMs <= 0) {
                    0f
                } else {
                    ((clamped - span.startMs).toFloat() / span.durationMs.toFloat()).coerceIn(0f, 1f)
                }
                return span.stateIndex to frac
            }
        }
        return stateSpans.last().stateIndex to 0f
    }

    /**
     * Time of `(stateIndex, fraction)`. A settled Value state (`fraction == 0`) maps to the start
     * of its click hold, matching its [EventBeatLine.timeMs].
     */
    fun timeMsForStateFraction(stateIndex: Int, fraction: Float): Int {
        if (stateSpans.isEmpty()) return 0
        val clampedFrac = fraction.coerceIn(0f, 1f)
        if (clampedFrac <= 0f) {
            val hold = stateSpans.firstOrNull { it.stateIndex == stateIndex && it.isHold }
            if (hold != null) return hold.startMs
        }
        val segment = stateSpans.firstOrNull { it.stateIndex == stateIndex && !it.isHold }
        if (segment != null) {
            return segment.startMs + (clampedFrac * segment.durationMs).toInt()
        }
        val hold = stateSpans.lastOrNull { it.stateIndex == stateIndex && it.isHold }
        if (hold != null) return hold.startMs
        val fallback = stateSpans.lastOrNull { it.stateIndex <= stateIndex } ?: stateSpans.first()
        return fallback.startMs + fallback.durationMs
    }
}

/** Where the playhead is, in slides and build steps (0-based indices). */
sealed interface TimelinePlayheadLocation {
    /** Resting on [beat] of [beatCount] of [scene]. */
    data class Hold(val scene: Int, val beat: Int, val beatCount: Int) : TimelinePlayheadLocation

    /** Between build step [beat] and the next one on [scene]. */
    data class StepChange(val scene: Int, val beat: Int) : TimelinePlayheadLocation

    /** In the transition from the last build step ([fromBeatCount]) of [fromScene] into [toScene]. */
    data class SlideChange(val fromScene: Int, val fromBeatCount: Int, val toScene: Int) : TimelinePlayheadLocation

    /** In [scene]'s entrance (when playing one slide). */
    data class Entrance(val scene: Int) : TimelinePlayheadLocation

    /** Inside a loop's own timeline. */
    data object Loop : TimelinePlayheadLocation
}

/** The [TimelinePlayheadLocation] of [timeMs], from the playhead's active [StateTimeSpan]. */
fun timelinePlayheadLocation(
    snapshot: DeckTimelineSnapshot,
    timeMs: Int,
    activeSubLoopId: String?,
    fallbackIndex: Storyboard.Index,
    sceneBeatsCountProvider: (sceneIndex: Int) -> Int,
    playCurrentSlideOnly: Boolean = false,
): TimelinePlayheadLocation {
    if (activeSubLoopId != null) return TimelinePlayheadLocation.Loop
    val spans = snapshot.stateSpans
    if (spans.isEmpty()) {
        val beats = sceneBeatsCountProvider(fallbackIndex.sceneIndex).coerceAtLeast(1)
        return TimelinePlayheadLocation.Hold(fallbackIndex.sceneIndex, fallbackIndex.frameIndex, beats)
    }
    val clampedMs = timeMs.coerceAtLeast(0).coerceIn(0, snapshot.totalDurationMs.coerceAtLeast(1))
    val span = spans.firstOrNull { s ->
        (s.durationMs > 0 || s == spans.last()) &&
            (clampedMs < s.startMs + s.durationMs || s == spans.last())
    } ?: spans.last()

    val beatCount = sceneBeatsCountProvider(span.sceneIndex).coerceAtLeast(1)
    return when {
        span.isHold -> TimelinePlayheadLocation.Hold(span.sceneIndex, span.frameIndex, beatCount)
        span.isBoundary && span.frameIndex < 0 -> {
            if (playCurrentSlideOnly) {
                TimelinePlayheadLocation.Entrance(span.sceneIndex)
            } else {
                val fromScene = (span.sceneIndex - 1).coerceAtLeast(0)
                TimelinePlayheadLocation.SlideChange(fromScene, sceneBeatsCountProvider(fromScene).coerceAtLeast(1), span.sceneIndex)
            }
        }
        span.isBoundary || span.frameIndex + 1 >= beatCount -> {
            val toScene = (span.sceneIndex + 1).coerceAtMost((snapshot.slides.size - 1).coerceAtLeast(span.sceneIndex))
            if (toScene != span.sceneIndex) {
                TimelinePlayheadLocation.SlideChange(span.sceneIndex, beatCount, toScene)
            } else {
                TimelinePlayheadLocation.Hold(span.sceneIndex, span.frameIndex, beatCount)
            }
        }
        else -> TimelinePlayheadLocation.StepChange(span.sceneIndex, span.frameIndex)
    }
}

/** A short label for the toolbar readout: `Slide 3 · 2/4`, `Slide 3 → 4`, `Loop`. */
fun TimelinePlayheadLocation.readoutLabel(): String = when (this) {
    is TimelinePlayheadLocation.Hold -> "Slide ${scene + 1} · ${beat + 1}/$beatCount"
    is TimelinePlayheadLocation.StepChange -> "Slide ${scene + 1} · ${beat + 1} → ${beat + 2}"
    is TimelinePlayheadLocation.SlideChange -> "Slide ${fromScene + 1} → ${toScene + 1}"
    is TimelinePlayheadLocation.Entrance -> "Slide ${scene + 1} · entrance"
    TimelinePlayheadLocation.Loop -> "Loop"
}

/** The location in words, for the readout's tooltip and accessibility: `Slide 3, Build Step 2 of 4`. */
fun TimelinePlayheadLocation.description(): String = when (this) {
    is TimelinePlayheadLocation.Hold -> "Slide ${scene + 1}, Build Step ${beat + 1} of $beatCount"
    is TimelinePlayheadLocation.StepChange -> "Slide ${scene + 1}, from Build Step ${beat + 1} to ${beat + 2}"
    is TimelinePlayheadLocation.SlideChange -> "From slide ${fromScene + 1} to slide ${toScene + 1}"
    is TimelinePlayheadLocation.Entrance -> "Slide ${scene + 1}, entrance"
    TimelinePlayheadLocation.Loop -> "Inside the loop's timeline"
}

/**
 * Formats the transport timecode & `S_:B_` location badge from the playhead's active [StateTimeSpan].
 */
fun formatTimelineLocationBadge(
    snapshot: DeckTimelineSnapshot,
    timeMs: Int,
    activeSubLoopId: String?,
    fallbackIndex: Storyboard.Index,
    sceneBeatsCountProvider: (sceneIndex: Int) -> Int,
    playCurrentSlideOnly: Boolean = false,
): String {
    val safeMs = timeMs.coerceAtLeast(0)
    val formattedTime = String.format(Locale.US, "%02d.%03ds", safeMs / 1000, safeMs % 1000)
    val location = timelinePlayheadLocation(snapshot, timeMs, activeSubLoopId, fallbackIndex, sceneBeatsCountProvider, playCurrentSlideOnly)
    val locationPart = when (location) {
        is TimelinePlayheadLocation.Hold -> "S${location.scene + 1}:B${location.beat + 1}/${location.beatCount}"
        is TimelinePlayheadLocation.StepChange -> "S${location.scene + 1}:B${location.beat + 1} → B${location.beat + 2}"
        is TimelinePlayheadLocation.SlideChange -> "S${location.fromScene + 1}:B${location.fromBeatCount} → S${location.toScene + 1}:B1"
        is TimelinePlayheadLocation.Entrance -> "S${location.scene + 1} · entrance"
        TimelinePlayheadLocation.Loop -> "Loop"
    }
    return "$formattedTime · $locationPart"
}
