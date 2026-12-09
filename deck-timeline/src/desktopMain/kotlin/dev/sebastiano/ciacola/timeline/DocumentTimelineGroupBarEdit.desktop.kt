package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BuildStart
import dev.sebastiano.ciacola.document.BuildStartEdits
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TrackPlan

/** The part of a timeline bar a pointer gesture edits. */
internal enum class TimelineBarEdge {
    /** The bar body: the start moves, the duration stays. */
    Move,

    /** The left edge: the start moves and the end stays, so the duration changes by the opposite amount. */
    Start,

    /** The right edge: the duration changes. */
    End,
}

/**
 * One drag or resize applied to every selected timeline bar with the same time delta.
 *
 * [capture] reads each bar's start and span, the document and the timeline plan before the gesture
 * changes anything. [apply] then writes every bar from those values plus one delta, as one document
 * transform. An edit transaction replays its transform on the document it began with, so the bars
 * must change together in one transform. The result does not depend on the pointer's path. Each bar
 * is written the way a lone drag writes it ([DocumentTimelineTrackEdits]).
 *
 * Which bars take a delta:
 * - A **start** delta (Move, Start) goes only to bars whose start is a free offset: builds that play
 *   with or after the previous build, Magic Move element tracks, and specimen tracks. A build that
 *   opens its own step (on click, or with the slide on step 0) and the slide transition itself start
 *   on their trigger, so they stay put. A build chained after a moving build moves with it and keeps
 *   its own delay.
 * - A **duration** delta (End) goes to every bar, click-started ones included.
 * - Loop bars take neither: the timeline never drags them.
 *
 * The delta is clamped once for the whole group ([clamp]): no offset goes below 0 and no span below
 * the bar's fixed part, and the tightest bar sets the limit for all.
 */
internal class TimelineGroupBarEdit private constructor(
    val edge: TimelineBarEdge,
    val members: List<Member>,
    private val minDeltaMs: Int,
    private val maxDeltaMs: Int,
    private val baseDoc: DeckDocument,
    private val baseSnapshot: DocumentTimelineSnapshot,
    private val themeName: String?,
) {

    /** One selected bar as it was when the gesture began. */
    data class Member(
        val ref: DocumentTimelineTrackRef,
        /** Absolute timeline start. */
        val baseStartMs: Int,
        /** Start relative to the bar's step or transition: the value a lone drag writes. */
        val baseRelativeStartMs: Int,
        val baseSpanMs: Int,
        /** Whether a start delta moves this bar (see [TimelineGroupBarEdit]). */
        val takesStart: Boolean,
        /** A chained build whose lead moves too: a Move leaves its own delay as it is. */
        val followsMovingBuild: Boolean = false,
    ) {
        val trackId: String get() = ref.trackId
    }

    /** [deltaMs] limited so that every bar can take it. */
    fun clamp(deltaMs: Int): Int = deltaMs.coerceIn(minDeltaMs, maxDeltaMs)

    /** [doc] with every member moved or resized by [deltaMs] (clamped) from where it began. */
    fun transform(doc: DeckDocument, deltaMs: Int): DeckDocument {
        val delta = clamp(deltaMs)
        if (delta == 0) return doc
        return members.fold(doc) { acc, m ->
            when (edge) {
                TimelineBarEdge.Move -> if (m.takesStart && !m.followsMovingBuild) moveStart(acc, m, delta) else acc
                TimelineBarEdge.End -> resize(acc, m, m.baseSpanMs + delta)
                TimelineBarEdge.Start -> if (m.takesStart) resize(moveStart(acc, m, delta), m, m.baseSpanMs - delta) else acc
            }
        }
    }

    /**
     * Writes every member at its captured value plus [deltaMs] (clamped): one step of the
     * controller's active gesture, or one undoable edit when no gesture is open.
     */
    fun apply(c: DocumentTimelineController, deltaMs: Int): Boolean {
        val inGesture = c.hasActiveGesture
        if (!inGesture && clamp(deltaMs) == 0) return true
        return c.applyDocumentMutation(label(), useActiveGesture = inGesture) { doc -> transform(doc, deltaMs) }
    }

    /** The undo label: "Move 3 animations", "Resize 2 animations". */
    fun label(): String = "${if (edge == TimelineBarEdge.Move) "Move" else "Resize"} ${animationsLabel(members.size)}"

    /** [DocumentTimelineTrackEdits.dragTrackBarStart] for one member, from the captured values. */
    private fun moveStart(doc: DeckDocument, m: Member, delta: Int): DeckDocument {
        val support = DocumentTimelineMutationSupport
        val target = (m.baseRelativeStartMs + delta).coerceAtLeast(0)
        return when (val ref = m.ref) {
            is DocumentTimelineTrackRef.SlideBuildTrack -> if (ref.isUnsequenced) {
                val phaseDelay = support.phaseDelayForBuild(baseDoc, ref)
                val buildDelay = support.findBuildDelayMs(baseDoc, ref)
                // As a lone drag: eat into the build's own delay first, then the step's stagger offset.
                val (newBuildDelay, manual) = if (buildDelay > 0 && target < phaseDelay + buildDelay) {
                    (target - phaseDelay).coerceAtLeast(0) to 0
                } else {
                    buildDelay to (target - phaseDelay - buildDelay).coerceAtLeast(0)
                }
                val withBuild = if (newBuildDelay == buildDelay) {
                    doc
                } else {
                    support.updateBuildTimingDoc(doc, ref.slideId, ref.nodeId, ref.buildIndex, newBuildDelay, null, null)
                }
                support.updateBeatSpec(withBuild, ref.slideId, ref.beatIndex) { beat ->
                    val prev = beat.stagger ?: Stagger()
                    beat.copy(stagger = prev.copy(manual = LinkedHashMap(prev.manual).apply { put(ref.nodeId, manual) }))
                }
            } else {
                val delay = (target - support.dependencyEndMsForSequencedBuild(baseSnapshot, ref)).coerceAtLeast(0)
                support.updateBuildTimingDoc(doc, ref.slideId, ref.nodeId, ref.buildIndex, delay, null, null)
            }
            is DocumentTimelineTrackRef.TransitionTrackBar -> {
                val manual = (target - support.transitionTrackBaseDelay(baseDoc, themeName, ref)).coerceAtLeast(0)
                support.updateSlideTransition(doc, themeName, ref.fromSlideId) { tr ->
                    val prev = tr.stagger ?: Stagger()
                    tr.copy(stagger = prev.copy(manual = LinkedHashMap(prev.manual).apply { put(ref.nodeId, manual) }))
                }
            }
            is DocumentTimelineTrackRef.SpecimenTrackBar ->
                support.updateSpecimenTrackDoc(doc, ref.slideId, ref.nodeId, ref.trackName, target, null, null)
            is DocumentTimelineTrackRef.LoopTrackBar -> doc
        }
    }

    /** [DocumentTimelineTrackEdits.resizeTrackBarDuration] for one member, from the captured values. */
    private fun resize(doc: DeckDocument, m: Member, requestedSpanMs: Int): DeckDocument {
        val support = DocumentTimelineMutationSupport
        val span = requestedSpanMs.coerceAtLeast(0)
        return when (val ref = m.ref) {
            is DocumentTimelineTrackRef.SlideBuildTrack -> if (ref.isTextMorph) {
                val plan = support.planSlideTextMorphResize(baseDoc, themeName, baseSnapshot, ref, span) ?: return doc
                when {
                    plan.morphPhaseDurations.isNotEmpty() -> support.applySlideTextMorphResizeDoc(doc, ref, plan)
                    plan.fallbackDurationMs != null ->
                        support.updateBuildTimingDoc(doc, ref.slideId, ref.nodeId, ref.buildIndex, null, plan.fallbackDurationMs, null)
                    else -> doc
                }
            } else {
                val duration = support.buildDurationForTotalSpan(baseSnapshot, ref, span)
                support.updateBuildTimingDoc(doc, ref.slideId, ref.nodeId, ref.buildIndex, null, duration, null)
            }
            is DocumentTimelineTrackRef.SpecimenTrackBar ->
                support.updateSpecimenTrackDoc(doc, ref.slideId, ref.nodeId, ref.trackName, null, span, null)
            is DocumentTimelineTrackRef.TransitionTrackBar -> resizeTransition(doc, ref, span)
            is DocumentTimelineTrackRef.LoopTrackBar -> doc
        }
    }

    private fun resizeTransition(doc: DeckDocument, ref: DocumentTimelineTrackRef.TransitionTrackBar, span: Int): DeckDocument {
        val support = DocumentTimelineMutationSupport
        val phase = support.phaseForTransitionKind(ref.trackPlan.kind)
        fun phaseDuration(d: DeckDocument, p: SlotPhase, ms: Int) = support.updateSlideTransition(d, themeName, ref.fromSlideId) {
            it.copy(phases = support.updatePhases(it.phases, p, delayMs = null, durationMs = ms, curve = null))
        }
        fun transitionDuration(d: DeckDocument, ms: Int) =
            support.updateSlideTransition(d, themeName, ref.fromSlideId) { it.copy(durationMs = ms) }
        return when {
            phase != null && ref.isTextMorph -> {
                val plan = support.planTransitionTextMorphResize(baseDoc, themeName, baseSnapshot, ref, span) ?: return doc
                val fallback = plan.fallbackDurationMs
                when {
                    plan.morphPhaseDurations.isNotEmpty() -> support.applyTransitionTextMorphResizeDoc(doc, themeName, ref, plan)
                    fallback != null && phase == SlotPhase.Move -> MagicMoveElementEdits.setDurationDoc(doc, themeName, ref, fallback)
                    fallback != null && plan.baseIsTransitionDuration -> transitionDuration(doc, fallback)
                    fallback != null -> phaseDuration(doc, phase, fallback)
                    else -> doc
                }
            }
            // Each travelling element owns its move duration; an unmatched element owns its exit or enter.
            phase == SlotPhase.Move -> MagicMoveElementEdits.setDurationDoc(doc, themeName, ref, span)
            ref.magicMoveUnmatchedElement(baseDoc) != null -> MagicMoveUnmatchedEdits.setDurationDoc(doc, ref, span)
            phase != null -> phaseDuration(doc, phase, span)
            else -> transitionDuration(doc, span)
        }
    }

    companion object {
        /**
         * The group edit for a gesture on [trackIds] (the selected rows), or `null` when none of them
         * is a bar the timeline can drag. Reads the controller's current document and snapshot, so
         * call it before the gesture changes anything.
         */
        fun capture(c: DocumentTimelineController, trackIds: List<String>, edge: TimelineBarEdge): TimelineGroupBarEdit? {
            val snapshot = c.snapshot
            val doc = c.store.document
            val bars = snapshot.snapshot.tracks.asSequence().flatMap { it.blocks }.associateBy { it.trackId }
            val captured = trackIds.distinct().mapNotNull { id ->
                val ref = snapshot.trackRefsByTrackId[id]?.takeIf { it !is DocumentTimelineTrackRef.LoopTrackBar }
                val bar = bars[id]
                if (ref == null || bar == null) return@mapNotNull null
                Member(
                    ref = ref,
                    baseStartMs = bar.startMs,
                    baseRelativeStartMs = bar.delayMs,
                    baseSpanMs = bar.durationMs,
                    takesStart = takesStartDelta(doc, ref),
                )
            }.sortedBy { it.baseStartMs }
            if (captured.isEmpty()) return null

            val moving = movingBuildKeys(doc, snapshot, captured, edge)
            val members = captured.map { m ->
                if (m.takesStart && followsMovingBuild(doc, snapshot, m.ref, moving)) m.copy(followsMovingBuild = true) else m
            }
            var minDelta = Int.MIN_VALUE
            var maxDelta = Int.MAX_VALUE
            for (m in members) {
                val minSpan = minimumSpanMs(snapshot, m.ref)
                when (edge) {
                    TimelineBarEdge.End -> minDelta = maxOf(minDelta, minSpan - m.baseSpanMs)
                    TimelineBarEdge.Move, TimelineBarEdge.Start -> if (m.takesStart) {
                        // A chained bar whose lead moves too keeps its own delay, so it sets no limit.
                        if (!m.followsMovingBuild) minDelta = maxOf(minDelta, -freeStartOffsetMs(c, m.ref, m.baseRelativeStartMs))
                        if (edge == TimelineBarEdge.Start) maxDelta = minOf(maxDelta, m.baseSpanMs - minSpan)
                    }
                }
            }
            return TimelineGroupBarEdit(
                edge = edge,
                members = members,
                minDeltaMs = minDelta.coerceAtMost(0),
                maxDeltaMs = maxDelta.coerceAtLeast(0),
                baseDoc = doc,
                baseSnapshot = snapshot,
                themeName = c.activeThemeName,
            )
        }

        /**
         * Whether a start delta can move [ref]. A build that opens its own step starts on the click
         * (or with the slide on step 0), and the slide transition starts on the click that leaves
         * the slide, so neither has a free offset to shift.
         */
        internal fun takesStartDelta(doc: DeckDocument, ref: DocumentTimelineTrackRef): Boolean = when (ref) {
            is DocumentTimelineTrackRef.SlideBuildTrack -> {
                val slide = doc.slides.firstOrNull { it.id == ref.slideId }
                when (slide?.let { BuildStartEdits.startOf(it, ref.nodeId, ref.buildIndex) }) {
                    BuildStart.WithPrevious, BuildStart.AfterPrevious -> true
                    else -> false
                }
            }
            is DocumentTimelineTrackRef.TransitionTrackBar -> ref.trackPlan.kind != TrackKind.TransitionSlide
            is DocumentTimelineTrackRef.SpecimenTrackBar -> true
            is DocumentTimelineTrackRef.LoopTrackBar -> false
        }

        /** How far [ref]'s start can move earlier: the part of its start a lone drag can take back to 0. */
        private fun freeStartOffsetMs(c: DocumentTimelineController, ref: DocumentTimelineTrackRef, relativeStartMs: Int): Int {
            val doc = c.store.document
            val floor = when (ref) {
                is DocumentTimelineTrackRef.SlideBuildTrack -> if (ref.isUnsequenced) {
                    DocumentTimelineMutationSupport.phaseDelayForBuild(doc, ref)
                } else {
                    DocumentTimelineMutationSupport.dependencyEndMsForSequencedBuild(c.snapshot, ref)
                }
                is DocumentTimelineTrackRef.TransitionTrackBar ->
                    DocumentTimelineMutationSupport.transitionTrackBaseDelay(doc, c.activeThemeName, ref)
                is DocumentTimelineTrackRef.SpecimenTrackBar, is DocumentTimelineTrackRef.LoopTrackBar -> 0
            }
            return (relativeStartMs - floor).coerceAtLeast(0)
        }

        /** The span a bar keeps at duration 0: the stagger spread of its pieces, which no resize removes. */
        private fun minimumSpanMs(snapshot: DocumentTimelineSnapshot, ref: DocumentTimelineTrackRef): Int {
            val build = ref as? DocumentTimelineTrackRef.SlideBuildTrack ?: return 0
            if (build.isTextMorph) return 0
            val planned = plannedTrack(snapshot, build) ?: build.trackPlan
            if (planned.warpSchedule != null) return 0
            return planned.pieces?.slots?.maxOfOrNull { it.startMs }?.coerceAtLeast(0) ?: 0
        }

        private fun plannedTrack(snapshot: DocumentTimelineSnapshot, ref: DocumentTimelineTrackRef.SlideBuildTrack): TrackPlan? =
            snapshot.slideBeatPlans[ref.slideId]?.getOrNull(ref.beatIndex)?.tracks
                ?.firstOrNull { it.nodeId == ref.nodeId && it.buildIndex == ref.buildIndex }

        private data class BuildKey(val slideId: String, val beatIndex: Int, val nodeId: String, val buildIndex: Int?)

        /**
         * The builds whose start a Move shifts: the members that take a start delta, plus every
         * build chained after one of them (it follows its lead whether it is selected or not).
         */
        private fun movingBuildKeys(
            doc: DeckDocument,
            snapshot: DocumentTimelineSnapshot,
            members: List<Member>,
            edge: TimelineBarEdge,
        ): Set<BuildKey> {
            if (edge != TimelineBarEdge.Move) return emptySet()
            val seeds = members.filter { it.takesStart }.map { it.ref }.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            val moving = HashSet<BuildKey>()
            for ((slideId, beatIndex) in seeds.map { it.slideId to it.beatIndex }.distinct()) {
                val tracks = snapshot.slideBeatPlans[slideId]?.getOrNull(beatIndex)?.tracks ?: continue
                seeds.filter { it.slideId == slideId && it.beatIndex == beatIndex }
                    .forEach { moving += BuildKey(slideId, beatIndex, it.nodeId, it.buildIndex) }
                // Chains can be listed in any order, so spread the move until nothing more joins.
                do {
                    val joined = tracks.filter { t ->
                        t.isSequenced && BuildKey(slideId, beatIndex, t.nodeId, t.buildIndex) !in moving &&
                            followsAMovingDependency(doc, slideId, beatIndex, t, tracks, moving)
                    }
                    joined.forEach { moving += BuildKey(slideId, beatIndex, it.nodeId, it.buildIndex) }
                } while (joined.isNotEmpty())
            }
            return moving
        }

        private fun followsMovingBuild(
            doc: DeckDocument,
            snapshot: DocumentTimelineSnapshot,
            ref: DocumentTimelineTrackRef,
            moving: Set<BuildKey>,
        ): Boolean {
            val build = ref as? DocumentTimelineTrackRef.SlideBuildTrack ?: return false
            if (build.isUnsequenced || moving.isEmpty()) return false
            val tracks = snapshot.slideBeatPlans[build.slideId]?.getOrNull(build.beatIndex)?.tracks ?: return false
            val track = tracks.firstOrNull { it.nodeId == build.nodeId && it.buildIndex == build.buildIndex } ?: return false
            return followsAMovingDependency(doc, build.slideId, build.beatIndex, track, tracks, moving)
        }

        /** Whether the dependency that sets [track]'s start is one of the [moving] builds. */
        private fun followsAMovingDependency(
            doc: DeckDocument,
            slideId: String,
            beatIndex: Int,
            track: TrackPlan,
            tracks: List<TrackPlan>,
            moving: Set<BuildKey>,
        ): Boolean = dependenciesOf(doc, slideId, track, tracks).any {
            BuildKey(slideId, beatIndex, it.nodeId, it.buildIndex) in moving && it.endMs == track.dependencyEndMs
        }

        /**
         * The builds [track] is scheduled after, resolved as the planner does: the previous build of
         * the same node in this step, and the build its `after` names (a node's last build in this
         * step, or `node#buildId`). An `after` that points at itself or a later build of its node is ignored.
         */
        private fun dependenciesOf(doc: DeckDocument, slideId: String, track: TrackPlan, tracks: List<TrackPlan>): List<TrackPlan> {
            val index = track.buildIndex ?: return emptyList()
            val previous = tracks.filter { it.nodeId == track.nodeId && (it.buildIndex ?: -1) in 0 until index }
                .maxByOrNull { it.buildIndex ?: -1 }
            val after = DocumentTimelineMutationSupport.findNodeOnSlide(doc, slideId, track.nodeId)
                ?.builds?.getOrNull(index)?.after?.let { raw ->
                    val targetNodeId = raw.substringBefore('#')
                    val targetBuildId = raw.substringAfter('#', missingDelimiterValue = "").ifEmpty { null }
                    val candidates = tracks.filter { it.nodeId == targetNodeId }
                    val target = if (targetBuildId == null) {
                        candidates.maxByOrNull { it.buildIndex ?: -1 }
                    } else {
                        val builds = DocumentTimelineMutationSupport.findNodeOnSlide(doc, slideId, targetNodeId)?.builds.orEmpty()
                        candidates.firstOrNull { c -> c.buildIndex?.let { builds.getOrNull(it)?.id } == targetBuildId }
                    }
                    target?.takeUnless { it.nodeId == track.nodeId && (it.buildIndex ?: -1) >= index }
                }
            return listOfNotNull(previous, after)
        }
    }
}

/**
 * The group edit for a gesture on [trackId]'s bar, or `null` for a lone drag: the bar is not part
 * of a multi-row selection, or the selection has no bar the timeline can drag.
 */
internal fun DocumentTimelineController.groupBarEditFor(trackId: String, edge: TimelineBarEdge): TimelineGroupBarEdit? {
    if (!hasMultiRowSelection || store.isReadOnly) return null
    // The group reads its refs and base timings from the snapshot once, before beginGesture, so
    // bring the snapshot up to date with a pending reload first, as beginGesture does.
    if (snapshotSync.isBehindStore()) refreshSnapshot()
    if (!hasMultiRowSelection) return null
    val ids = selectedTrackIds
    if (trackId !in ids) return null
    return TimelineGroupBarEdit.capture(this, ids, edge)
}
