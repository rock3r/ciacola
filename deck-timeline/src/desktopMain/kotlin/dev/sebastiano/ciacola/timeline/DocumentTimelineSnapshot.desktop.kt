package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Immutable
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.LoopStartSpec
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.SegmentPlan
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.sim.PlayheadSlideTiming

/**
 * Diagnostics reported by [DocumentTimelinePlannerCache.buildSnapshot] for incremental planning
 * verification and scale telemetry.
 */
@Immutable
data class DocumentTimelinePlanDiagnostics(
    val replannedSlideIds: Set<String>,
    val replannedTransitions: Set<Pair<String, String>>,
    val cachedSlideCount: Int,
    val cachedTransitionCount: Int,
    val planDurationNanos: Long,
    val estimatedCacheMemoryBytes: Long,
)

/**
 * Metadata linking a visual Timeline track/block back to the exact entity in [DeckDocument].
 */
@Immutable
sealed interface DocumentTimelineTrackRef {
    val trackId: String

    @Immutable
    data class SlideBuildTrack(
        override val trackId: String,
        val slideId: String,
        val sceneIndex: Int,
        val beatIndex: Int,
        val nodeId: String,
        val nodeKind: NodeKind?,
        val buildIndex: Int,
        val buildId: String?,
        val segmentStartMs: Int,
        val trackPlan: TrackPlan,
        val isTextMorph: Boolean,
        val isTextDelivery: Boolean,
        val isUnsequenced: Boolean,
        /** `keyboard` typing a whole text: the keystrokes fit into the duration, whatever the curve. */
        val typesWholeText: Boolean = false,
    ) : DocumentTimelineTrackRef

    @Immutable
    data class SpecimenTrackBar(
        override val trackId: String,
        val slideId: String,
        val sceneIndex: Int,
        val beatIndex: Int,
        val nodeId: String,
        val specimenRef: String,
        val trackName: String,
        val segmentStartMs: Int,
        val trackPlan: TrackPlan,
    ) : DocumentTimelineTrackRef

    @Immutable
    data class TransitionTrackBar(
        override val trackId: String,
        val fromSlideId: String,
        val toSlideId: String,
        val fromSceneIndex: Int,
        val toSceneIndex: Int,
        val nodeId: String,
        val nodeKind: NodeKind?,
        val segmentStartMs: Int,
        val trackPlan: TrackPlan,
        val isTextMorph: Boolean,
    ) : DocumentTimelineTrackRef

    @Immutable
    data class LoopTrackBar(
        override val trackId: String,
        val loopId: String,
        val specimenRef: String,
        val slideId: String,
        val sceneIndex: Int,
        val nodeId: String,
        val loopName: String,
        val label: String,
        val defaultPeriodMs: Long,
        val effectivePeriodMs: Long,
        val perNode: Boolean,
        /** Every active slide (scene index) whose nodes declare or reference this loop's clock key. */
        val sceneIndices: Set<Int> = setOf(sceneIndex),
        val defaultPauseMs: Long = 0L,
        val effectivePauseMs: Long = defaultPauseMs,
        val defaultIterations: Int? = null,
        val effectiveIterations: Int? = defaultIterations,
        /** When the loop starts on its slide (`loopConfigs[loopId].start`); `null` = with the slide. */
        val start: LoopStartSpec? = null,
    ) : DocumentTimelineTrackRef
}

/**
 * Selectable beat header (`beats[beatIndex]`) on the master timeline.
 */
@Immutable
data class DocumentBeatHeaderInfo(
    val slideId: String,
    val sceneIndex: Int,
    val beatIndex: Int,
    val startMs: Int,
    val segmentMs: Int,
    val beatSpec: BeatSpec,
    val participatingNodeIds: List<String>,
) {
    val headerKey: String get() = "$slideId:b$beatIndex"
}

/**
 * Selectable cross-slide transition header (`fromSlide.transition`) on the master timeline.
 */
@Immutable
data class DocumentTransitionHeaderInfo(
    val fromSlideId: String,
    val toSlideId: String,
    val fromSceneIndex: Int,
    val toSceneIndex: Int,
    val startMs: Int,
    val segmentMs: Int,
    val transitionSpec: TransitionSpec,
    val participatingNodeIds: List<String>,
) {
    val headerKey: String get() = "$fromSlideId->$toSlideId"
}

/**
 * Complete analytical Timeline snapshot built directly from [DeckDocument] + [SegmentPlanner]
 * with zero offscreen Compose rendering or frame stepping.
 */
@Immutable
data class DocumentTimelineSnapshot(
    val snapshot: DeckTimelineSnapshot,
    val beatHeaders: List<DocumentBeatHeaderInfo>,
    val transitionHeaders: List<DocumentTransitionHeaderInfo>,
    val trackRefsByTrackId: Map<String, DocumentTimelineTrackRef>,
    val blockRefsByBlockId: Map<String, DocumentTimelineTrackRef>,
    val slideBeatPlans: Map<String, List<SegmentPlan>>,
    val transitionPlans: Map<Pair<String, String>, SegmentPlan>,
    val diagnostics: DocumentTimelinePlanDiagnostics,
) {
    fun beatHeader(slideId: String, beatIndex: Int): DocumentBeatHeaderInfo? =
        beatHeaders.firstOrNull { it.slideId == slideId && it.beatIndex == beatIndex }

    fun transitionHeader(fromSlideId: String, toSlideId: String): DocumentTransitionHeaderInfo? =
        transitionHeaders.firstOrNull { it.fromSlideId == fromSlideId && it.toSlideId == toSlideId }

    /** Per slide: Timeline time of its first beat, then per beat its step start and hold start. */
    private val slideBeatTimes: Map<String, SlideBeatTimes> by lazy {
        val holdStarts = snapshot.stateSpans.asSequence()
            .filter { it.isHold }
            .associate { (it.sceneIndex to it.frameIndex) to it.startMs }
        beatHeaders.groupBy { it.slideId }.mapValues { (_, headers) ->
            val sorted = headers.sortedBy { it.beatIndex }
            val originMs = sorted.first().startMs
            SlideBeatTimes(
                originMs = originMs,
                segmentStartsMs = sorted.map { (it.startMs - originMs).toDouble() },
                restEntriesMs = sorted.map {
                    val holdStart = holdStarts[it.sceneIndex to it.beatIndex] ?: (it.startMs + it.segmentMs)
                    (holdStart - originMs).toDouble()
                },
                // The transition into the slide, which plays just before its first beat.
                arrivalMs = transitionHeaders.firstOrNull { it.toSlideId == headers.first().slideId }
                    ?.segmentMs?.coerceAtLeast(0)?.toDouble() ?: 0.0,
            )
        }
    }

    /**
     * Where [playheadMs] is on [slideId] and when that slide's beats start, in milliseconds since
     * the slide's first beat began on the Timeline, or `null` when the slide is not on it.
     * Simulations run on this time while the playhead drives the stage.
     */
    fun playheadSlideTiming(slideId: String, playheadMs: Int): PlayheadSlideTiming? {
        val times = slideBeatTimes[slideId] ?: return null
        return PlayheadSlideTiming(
            slideMs = (playheadMs - times.originMs).toDouble(),
            segmentStartsMs = times.segmentStartsMs,
            restEntriesMs = times.restEntriesMs,
            arrivalMs = times.arrivalMs,
        )
    }

    private class SlideBeatTimes(
        val originMs: Int,
        val segmentStartsMs: List<Double>,
        val restEntriesMs: List<Double>,
        val arrivalMs: Double,
    )

    companion object {
        val Empty: DocumentTimelineSnapshot = DocumentTimelineSnapshot(
            snapshot = DeckTimelineSnapshot(
                totalDurationMs = 0,
                slides = emptyList(),
                eventBeats = emptyList(),
                tracks = emptyList(),
                stateSpans = emptyList(),
            ),
            beatHeaders = emptyList(),
            transitionHeaders = emptyList(),
            trackRefsByTrackId = emptyMap(),
            blockRefsByBlockId = emptyMap(),
            slideBeatPlans = emptyMap(),
            transitionPlans = emptyMap(),
            diagnostics = DocumentTimelinePlanDiagnostics(
                replannedSlideIds = emptySet(),
                replannedTransitions = emptySet(),
                cachedSlideCount = 0,
                cachedTransitionCount = 0,
                planDurationNanos = 0L,
                estimatedCacheMemoryBytes = 0L,
            ),
        )
    }
}
