package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildStart
import dev.sebastiano.ciacola.document.BuildStartEdits
import dev.sebastiano.ciacola.document.ChartDelivery
import dev.sebastiano.ciacola.document.DataDelivery
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.KeyboardTyping
import dev.sebastiano.ciacola.document.MagicMoveUnmatchedTiming
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.warpSchedule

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
 *   on their trigger, so they stay put. A selected build chained after another build gets its delay
 *   from where that lead ends after the move ([TimelineStepReplan]), so it still moves by the delta
 *   when its lead moves by all of it, part of it, or none of it.
 * - A **duration** delta (End) goes to every bar, click-started ones included.
 * - Loop bars take neither: the timeline never drags them.
 * - A group resize (End, Start) takes only bars whose span follows their duration one to one
 *   ([resizesOneToOne]). Text morphs, spring-timed bars and charts delivered piece by piece
 *   with no stagger spread cannot take the same delta, so they move with the group but do not resize with
 *   it. Resizing such a bar on its own still works.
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
    /** For a Move, the replan of each step (slide id, step index) with a moving build. */
    private val stepReplans: Map<Pair<String, Int>, TimelineStepReplan>,
) {

    /** Where the dependencies of the chained build [ref] end once the group moves by [delta]. */
    private fun chainedDependencyEndMs(ref: DocumentTimelineTrackRef.SlideBuildTrack, delta: Int): Int =
        chainedDependencyEndMs(baseSnapshot, stepReplans, ref, delta)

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
                TimelineBarEdge.Move -> if (m.takesStart) moveStart(acc, m, delta) else acc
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

    /** The undo label: "Move 3 animations", "Resize 2 animations". An animation with several bars counts once. */
    fun label(): String {
        val builds = members.map { it.ref }.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        val count = members.size - builds.size + builds.oncePerBuild().size
        return "${if (edge == TimelineBarEdge.Move) "Move" else "Resize"} ${animationsLabel(count)}"
    }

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
                val delay = (target - chainedDependencyEndMs(ref, delta)).coerceAtLeast(0)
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
    /** Called only for bars that [resizesOneToOne]: [capture] leaves the others out of a group resize. */
    private fun resize(doc: DeckDocument, m: Member, requestedSpanMs: Int): DeckDocument {
        val support = DocumentTimelineMutationSupport
        val span = requestedSpanMs.coerceAtLeast(0)
        return when (val ref = m.ref) {
            is DocumentTimelineTrackRef.SlideBuildTrack -> {
                // Whole-text typing fits its keystrokes into the duration, so its span is the duration,
                // whatever the repeat count. Empty text has no keystrokes and keeps the usual conversion.
                val duration = if (typesWholeText(doc, baseSnapshot, ref)) span else support.buildDurationForTotalSpan(baseSnapshot, ref, span)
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
                val ref = snapshot.trackRefsByTrackId[id]
                    ?.takeIf { takesPartInGroup(doc, c.activeThemeName, it) && (edge == TimelineBarEdge.Move || resizesOneToOne(doc, snapshot, it)) }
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

            val members = captured
            val replans = if (edge == TimelineBarEdge.Move) stepReplans(doc, snapshot, members) else emptyMap()
            // A chained build's lead may move too, by all or part of the delta, so its limit depends
            // on the delta. Each lead moves by at most the delta, so the room only grows with it.
            val chained = members.filter { m ->
                edge == TimelineBarEdge.Move && m.takesStart &&
                    (m.ref as? DocumentTimelineTrackRef.SlideBuildTrack)?.isUnsequenced == false
            }
            var minDelta = Int.MIN_VALUE
            var maxDelta = Int.MAX_VALUE
            for (m in members) {
                val minSpan = minimumSpanMs(doc, snapshot, m.ref)
                when (edge) {
                    TimelineBarEdge.End -> minDelta = maxOf(minDelta, minSpan - m.baseSpanMs)
                    TimelineBarEdge.Move, TimelineBarEdge.Start -> if (m.takesStart) {
                        if (m !in chained) minDelta = maxOf(minDelta, -freeStartOffsetMs(c, m.ref, m.baseRelativeStartMs))
                        if (edge == TimelineBarEdge.Start) maxDelta = minOf(maxDelta, m.baseSpanMs - minSpan)
                    }
                }
            }
            if (chained.isNotEmpty()) {
                minDelta = maxOf(minDelta, lowestDelta { delta ->
                    chained.all { m ->
                        val ref = m.ref as DocumentTimelineTrackRef.SlideBuildTrack
                        m.baseRelativeStartMs + delta >= chainedDependencyEndMs(snapshot, replans, ref, delta)
                    }
                })
            }
            return TimelineGroupBarEdit(
                edge = edge,
                members = members,
                minDeltaMs = minDelta.coerceAtMost(0),
                maxDeltaMs = maxDelta.coerceAtLeast(0),
                baseDoc = doc,
                baseSnapshot = snapshot,
                themeName = c.activeThemeName,
                stepReplans = replans,
            )
        }

        private const val LOWEST_DELTA_MS = -1_000_000

        /** The lowest delta that [fits], for a check that holds at 0 and stays true as the delta grows. */
        private fun lowestDelta(fits: (Int) -> Boolean): Int {
            if (fits(LOWEST_DELTA_MS)) return LOWEST_DELTA_MS
            var tooLow = LOWEST_DELTA_MS
            var ok = 0
            while (ok - tooLow > 1) {
                val mid = tooLow + (ok - tooLow) / 2
                if (fits(mid)) ok = mid else tooLow = mid
            }
            return ok
        }

        private fun chainedDependencyEndMs(
            snapshot: DocumentTimelineSnapshot,
            replans: Map<Pair<String, Int>, TimelineStepReplan>,
            ref: DocumentTimelineTrackRef.SlideBuildTrack,
            delta: Int,
        ): Int {
            val shift = replans[ref.slideId to ref.beatIndex]?.dependencyEndShiftMs(ref.nodeId, ref.buildIndex, delta) ?: 0
            return DocumentTimelineMutationSupport.dependencyEndMsForSequencedBuild(snapshot, ref) + shift
        }

        /** The replan of every step where a Move shifts a build: the members that take a start delta. */
        private fun stepReplans(
            doc: DeckDocument,
            snapshot: DocumentTimelineSnapshot,
            members: List<Member>,
        ): Map<Pair<String, Int>, TimelineStepReplan> =
            members.filter { it.takesStart }.map { it.ref }.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                .groupBy { it.slideId to it.beatIndex }
                .mapNotNull { (step, seeds) ->
                    val tracks = snapshot.slideBeatPlans[step.first]?.getOrNull(step.second)?.tracks ?: return@mapNotNull null
                    step to TimelineStepReplan.of(doc, step.first, tracks, seeds.map { it.nodeId to it.buildIndex }.toSet())
                }
                .toMap()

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

        /**
         * The span a bar keeps at duration 0: the stagger spread of its pieces, which no resize removes,
         * or a code warp's floor. Whole-text typing has none, because its keystrokes shrink with the duration.
         */
        private fun minimumSpanMs(doc: DeckDocument, snapshot: DocumentTimelineSnapshot, ref: DocumentTimelineTrackRef): Int {
            val build = ref as? DocumentTimelineTrackRef.SlideBuildTrack ?: return 0
            if (build.isTextMorph || typesWholeText(doc, snapshot, build)) return 0
            val planned = plannedTrack(snapshot, build) ?: build.trackPlan
            // A code warp's phases keep minimum lengths, so even a zero token duration spans this long.
            if (planned.warpSchedule != null) return warpSchedule(0, reducedMotion = false).totalSpanMs
            return planned.pieces?.slots?.maxOfOrNull { it.startMs }?.coerceAtLeast(0) ?: 0
        }

        /**
         * Whether [ref] can take part in a group edit at all. Not a loop bar. Not an unmatched Magic
         * Move row whose timing playback ignores: a top-level row on a transition that cuts unmatched
         * objects (the cut ignores its delay and duration), or a nested row that its unmatched
         * container carries (its track is a copy of the container's).
         */
        internal fun takesPartInGroup(doc: DeckDocument, themeName: String?, ref: DocumentTimelineTrackRef): Boolean = when (ref) {
            is DocumentTimelineTrackRef.LoopTrackBar -> false
            is DocumentTimelineTrackRef.TransitionTrackBar -> !isCarriedUnmatchedRow(doc, ref) &&
                !(ref.magicMoveUnmatchedElement(doc) != null &&
                    MagicMoveElementEdits.effectiveTransition(doc, themeName, ref.fromSlideId)?.fadeUnmatched == false)
            else -> true
        }

        /** Whether [ref] is the exit or enter row of a node nested in an unmatched container, which carries it. */
        private fun isCarriedUnmatchedRow(doc: DeckDocument, ref: DocumentTimelineTrackRef.TransitionTrackBar): Boolean {
            val kind = ref.trackPlan.kind
            if ((kind != TrackKind.TransitionExit && kind != TrackKind.TransitionEnter) || ref.nodeId.startsWith("@")) return false
            val slide = drawnSlide(doc, ref.unmatchedSlideId) ?: return false
            return !MagicMoveUnmatchedTiming.playsOwnMotion(slide, ref.nodeId)
        }

        /**
         * Whether a group resize can give [ref] exactly the group's span delta by writing its duration.
         * Not for a text morph (its spans depend on its spring phases), a spring-timed bar (its span
         * is the spring's settle time, whatever the duration says), or a chart delivered piece by
         * piece with no stagger spread (each piece starts at its rank times the duration, so the
         * span grows by the delta once per piece). [takesPartInGroup] has already left out the
         * unmatched rows whose timing playback ignores.
         */
        internal fun resizesOneToOne(
            doc: DeckDocument,
            snapshot: DocumentTimelineSnapshot,
            ref: DocumentTimelineTrackRef,
        ): Boolean =
            when (ref) {
                is DocumentTimelineTrackRef.SlideBuildTrack -> !ref.isTextMorph &&
                    (typesWholeText(doc, snapshot, ref) || !(plannedTrack(snapshot, ref) ?: ref.trackPlan).isSpringTimed) &&
                    !chartPiecesSpacedByDuration(doc, ref)
                is DocumentTimelineTrackRef.TransitionTrackBar -> !ref.isTextMorph && !ref.trackPlan.isSpringTimed
                is DocumentTimelineTrackRef.SpecimenTrackBar -> !ref.trackPlan.isSpringTimed
                is DocumentTimelineTrackRef.LoopTrackBar -> false
            }

        /**
         * Whether [ref] is `keyboard` typing a whole text node with keystrokes, which the planner fits
         * into the duration. Empty text plans no keystrokes, so it is not counted.
         */
        internal fun typesWholeText(doc: DeckDocument, snapshot: DocumentTimelineSnapshot, ref: DocumentTimelineTrackRef.SlideBuildTrack): Boolean =
            typesWholeText(
                node = DocumentTimelineMutationSupport.findNodeOnSlide(doc, ref.slideId, ref.nodeId),
                buildIndex = ref.buildIndex,
                plan = plannedTrack(snapshot, ref) ?: ref.trackPlan,
            )

        /** The same for the build of [node] at [buildIndex], played as [plan]. */
        internal fun typesWholeText(node: NodeSpec?, buildIndex: Int, plan: TrackPlan): Boolean {
            if (node == null || plan.pieces?.slots.isNullOrEmpty()) return false
            val (effect, by) = when (val build = node.builds.getOrNull(buildIndex)) {
                is Build.Enter -> build.effect to build.by
                is Build.Exit -> build.effect to build.by
                is Build.Emphasis -> build.effect to build.by
                else -> return false
            }
            return KeyboardTyping.typesWholeText(effect, by, node)
        }

        /**
         * Whether [ref] delivers a chart or table piece by piece with no stagger spread, so the planner starts
         * each piece at its rank times the duration. Read from the authored build, not the captured
         * schedule, because a fixed stagger can match those offsets by chance.
         */
        internal fun chartPiecesSpacedByDuration(doc: DeckDocument, ref: DocumentTimelineTrackRef.SlideBuildTrack): Boolean {
            val node = DocumentTimelineMutationSupport.findNodeOnSlide(doc, ref.slideId, ref.nodeId) ?: return false
            val (by, stagger) = when (val build = node.builds.getOrNull(ref.buildIndex)) {
                is Build.Enter -> build.by to build.stagger
                is Build.Exit -> build.by to build.stagger
                is Build.Emphasis -> build.by to build.stagger
                else -> return false
            }
            if (!DataDelivery.isDataUnit(by)) return false
            val atBuild = ChartDelivery.nodeAtBuild(node, ref.buildIndex) ?: return false
            if (atBuild.chart == null && atBuild.table == null) return false
            return stagger == null || (stagger.ms <= 0 && stagger.totalMs == null)
        }

        internal fun plannedTrack(snapshot: DocumentTimelineSnapshot, ref: DocumentTimelineTrackRef.SlideBuildTrack): TrackPlan? =
            snapshot.slideBeatPlans[ref.slideId]?.getOrNull(ref.beatIndex)?.tracks
                ?.firstOrNull { it.nodeId == ref.nodeId && it.buildIndex == ref.buildIndex }
    }
}

/**
 * The group edit for a gesture on [trackId]'s bar, or `null` for a lone drag: the bar is not part
 * of a multi-row selection, or the selection has no bar the timeline can drag.
 *
 * [rowOf] maps a track to the row that shows it. A merged row is selected through one of its bars
 * (its first, unless another was clicked), so grabbing any bar of a selected row joins the group,
 * and the grabbed bar takes the place of the row's selected bar.
 */
internal fun DocumentTimelineController.groupBarEditFor(
    trackId: String,
    edge: TimelineBarEdge,
    rowOf: (String) -> String? = { null },
): TimelineGroupBarEdit? {
    if (!hasMultiRowSelection || store.isReadOnly) return null
    // The group reads its refs and base timings from the snapshot once, before beginGesture, so
    // bring the snapshot up to date with a pending reload first, as beginGesture does.
    if (snapshotSync.isBehindStore()) refreshSnapshot()
    if (!hasMultiRowSelection) return null
    val selected = selectedTrackIds
    val ids = if (trackId in selected) {
        selected
    } else {
        val row = rowOf(trackId) ?: return null
        val rowIndex = selected.indexOfFirst { (rowOf(it) ?: it) == row }
        if (rowIndex < 0) return null
        selected.toMutableList().apply { set(rowIndex, trackId) }
    }
    // A grabbed bar the group leaves out (one that cannot take a group resize) gets a lone edit instead.
    return TimelineGroupBarEdit.capture(this, ids, edge)?.takeIf { group -> group.members.any { it.trackId == trackId } }
}

/** Whether a spring sets how long the track plays: the time it needs to settle, whatever the duration says. */
internal val TrackPlan.isSpringTimed: Boolean
    get() = curve is Curve.Spring || pieces?.slots?.any { it.curve is Curve.Spring } == true

/**
 * Whether the length of the bar can be edited. Not when a spring sets it. A text morph keeps its
 * handle: a resize there changes the phases that have no spring. So does typing, which follows its
 * duration with a spring too.
 */
internal val DocumentTimelineTrackRef.hasEditableLength: Boolean
    get() = when (this) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> isTextMorph || typesWholeText || !trackPlan.isSpringTimed
        is DocumentTimelineTrackRef.TransitionTrackBar -> isTextMorph || !trackPlan.isSpringTimed
        is DocumentTimelineTrackRef.SpecimenTrackBar -> !trackPlan.isSpringTimed
        is DocumentTimelineTrackRef.LoopTrackBar -> false
    }
