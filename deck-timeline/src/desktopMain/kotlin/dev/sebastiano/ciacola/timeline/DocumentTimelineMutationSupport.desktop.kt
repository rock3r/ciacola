package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Immutable
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurveEvaluator
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MagicMoveElementSpec
import dev.sebastiano.ciacola.document.MagicMoveElementTiming
import dev.sebastiano.ciacola.document.ManualDelayKeys
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.PieceSchedule
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Slot
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.SpecimenTrackOverride
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextMorphPhaseDefaults
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TrackPlan
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.forTextChange
import dev.sebastiano.ciacola.document.relativeToMove
import dev.sebastiano.ciacola.document.warpSchedule
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val SEGMENT_PLANNER_DEFAULT_DURATION_MS: Int = 500
internal const val AUTO_CURRENT_SLIDE_TRACK_THRESHOLD: Int = 80

/**
 * Filter scope for tracks & headers shown in the analytical Timeline Studio.
 * Large decks (`tracks > 80`) automatically default to [CurrentSlide] until the user switches.
 */
enum class TimelineTrackFilterMode {
    CurrentSlide,
    AllSlides,
}

/**
 * Effective resolved phase timings matching [dev.sebastiano.ciacola.document.SegmentPlanner]
 * defaults so phase bars display real timing values rather than hardcoded placeholders.
 */
@Immutable
data class ResolvedPhaseTimings(
    val exit: Timing,
    val move: Timing,
    val enter: Timing,
    /**
     * The phases with an animation that follows its duration, whatever curve the phase shows: one
     * without a spring next to one with a spring, or `keyboard` typing a whole text.
     */
    val followsDuration: Set<SlotPhase> = emptySet(),
) {
    fun of(phase: SlotPhase): Timing = when (phase) {
        SlotPhase.Exit -> exit
        SlotPhase.Move -> move
        SlotPhase.Enter -> enter
    }

    /** Whether springs set the length of all of [phase], so its duration cannot be edited. */
    fun isSpringTimed(phase: SlotPhase): Boolean = of(phase).curve is Curve.Spring && phase !in followsDuration

    /** How long [phase] plays. */
    fun durationMsOf(phase: SlotPhase): Int =
        if (phase in followsDuration) (of(phase).durationMs ?: 0).coerceAtLeast(0) else effectiveTimingDurationMs(of(phase))
}

/**
 * Active selection inside the document-backed Timeline Studio (tracks, beat headers, transition
 * headers, loops, and intra-text fragments).
 */
@Immutable
sealed interface DocumentTimelineSelection {
    data object None : DocumentTimelineSelection

    @Immutable
    data class Track(
        val trackId: String,
        val blockId: String? = null,
    ) : DocumentTimelineSelection

    @Immutable
    data class BeatHeader(
        val slideId: String,
        val beatIndex: Int,
    ) : DocumentTimelineSelection

    @Immutable
    data class TransitionHeader(
        val fromSlideId: String,
        val toSlideId: String,
    ) : DocumentTimelineSelection

    @Immutable
    data class Loop(
        val loopId: String,
    ) : DocumentTimelineSelection
}

/**
 * Pure document query, phase-resolution, and immutable transform helpers backing
 * [DocumentTimelineController].
 */
internal object DocumentTimelineMutationSupport {
    fun resolveActiveTheme(doc: DeckDocument, themeName: String?): DeckThemeSpec? {
        val name = themeName ?: doc.defaultTheme
        return name?.let { doc.themes[it] } ?: doc.themes.values.firstOrNull()
    }

    fun Stagger.pruneIfDefault(): Stagger? = takeIf { it != Stagger() }

    private fun piecesOf(ref: DocumentTimelineTrackRef?): PieceSchedule? = when (ref) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> ref.trackPlan.pieces
        is DocumentTimelineTrackRef.TransitionTrackBar -> ref.trackPlan.pieces
        else -> null
    }

    fun fragmentSlotsFor(ref: DocumentTimelineTrackRef?): List<Slot> {
        val pieces = piecesOf(ref) ?: return emptyList()
        return pieces.slots.filter { it.address != Slot.SIZE_ADDRESS }
    }

    /** The addresses of the pieces that leave in a text morph. An exit build has none. */
    fun leavingFragmentsFor(ref: DocumentTimelineTrackRef?): List<String> = ManualDelayKeys.leavingAddresses(piecesOf(ref))

    fun effectiveTransitionSpec(
        doc: DeckDocument,
        themeName: String?,
        fromSlideId: String,
    ): TransitionSpec {
        val slide = doc.slides.firstOrNull { it.id == fromSlideId }
        val activeTheme = resolveActiveTheme(doc, themeName)
        return slide?.transition
            ?: activeTheme?.motion?.transition
            ?: TransitionSpec(type = TransitionType.Dissolve)
    }

    fun resolvedBeatPhases(
        doc: DeckDocument,
        themeName: String?,
        snapshot: DocumentTimelineSnapshot,
        slideId: String,
        beatIndex: Int,
    ): ResolvedPhaseTimings {
        val themeMotion = resolveActiveTheme(doc, themeName)?.motion
        val defaultDur = themeMotion?.durationMs ?: SEGMENT_PLANNER_DEFAULT_DURATION_MS
        val defaultCurve = themeMotion?.curve ?: Curve.EaseInOut
        val beat = doc.slides.firstOrNull { it.id == slideId }?.beats?.getOrNull(beatIndex)
        val phases = beat?.phases
        val plan = snapshot.slideBeatPlans[slideId]?.getOrNull(beatIndex)

        // A build in pieces spans its stagger too, but the phase times each piece.
        fun phaseDurationOf(track: TrackPlan): Int {
            val build = track.buildIndex?.let { findNodeOnSlide(doc, slideId, track.nodeId)?.builds?.getOrNull(it) }
            val inPieces = build != null && BuildEffectEdits.byOf(build) != DeliveryBy.Whole
            val spanMs = track.pieces?.slots?.firstOrNull()?.durationMs?.takeIf { inPieces } ?: track.durationMs
            return spanMs / (track.repeat?.passes ?: 1).coerceAtLeast(1)
        }

        fun tracksOf(phase: SlotPhase): List<TrackPlan> =
            trackKindsOf(phase).flatMap { kind -> plan?.tracks.orEmpty().filter { it.kind == kind } }

        // As in the planner, an animation's own timing wins over the phase's. A text morph is the
        // exception: the phases of the step win there.
        fun isTextMorph(track: TrackPlan): Boolean = track.kind == TrackKind.Change && track.pieces != null

        fun ownTiming(track: TrackPlan?): Build? = track?.takeUnless(::isTextMorph)?.buildIndex
            ?.let { findNodeOnSlide(doc, slideId, track.nodeId)?.builds?.getOrNull(it) }

        /** The first animation of [phase] that a new duration of the phase makes longer or shorter. */
        fun trackFollowingDuration(explicit: Timing?, phase: SlotPhase): TrackPlan? = tracksOf(phase).firstOrNull { track ->
            if (isTextMorph(track)) return@firstOrNull (explicit?.curve ?: track.curve) !is Curve.Spring
            val build = ownTiming(track) ?: return@firstOrNull !track.isSpringTimed
            // A chart that builds in over several steps has its timing from its first step.
            build.beat == beatIndex &&
                (!track.isSpringTimed || TimelineGroupBarEdit.typesWholeText(findNodeOnSlide(doc, slideId, track.nodeId), track.buildIndex!!, track))
        }

        fun resolvePhase(explicit: Timing?, phase: SlotPhase): Timing {
            val shown = tracksOf(phase).firstOrNull()
            val delay = explicit?.delayMs ?: 0
            val curve = ownTiming(shown)?.curve ?: explicit?.curve ?: shown?.curve ?: defaultCurve
            // A spring ignores its duration, so the phase shows the one that an edit changes.
            val timed = if (curve is Curve.Spring) trackFollowingDuration(explicit, phase) ?: shown else shown
            val dur = ownTiming(timed)?.durationMs ?: explicit?.durationMs ?: timed?.let(::phaseDurationOf) ?: defaultDur
            return Timing(delayMs = delay, durationMs = dur, curve = curve)
        }
        return ResolvedPhaseTimings(
            exit = resolvePhase(phases?.exit, SlotPhase.Exit),
            move = resolvePhase(phases?.move, SlotPhase.Move),
            enter = resolvePhase(phases?.enter, SlotPhase.Enter),
            followsDuration = buildSet {
                if (trackFollowingDuration(phases?.exit, SlotPhase.Exit) != null) add(SlotPhase.Exit)
                if (trackFollowingDuration(phases?.move, SlotPhase.Move) != null) add(SlotPhase.Move)
                if (trackFollowingDuration(phases?.enter, SlotPhase.Enter) != null) add(SlotPhase.Enter)
            },
        )
    }

    /** The tracks of a Build Step that [phase] times. */
    fun trackKindsOf(phase: SlotPhase): List<TrackKind> = when (phase) {
        SlotPhase.Exit -> listOf(TrackKind.Exit)
        SlotPhase.Move -> listOf(TrackKind.Change, TrackKind.Emphasis)
        SlotPhase.Enter -> listOf(TrackKind.Enter)
    }

    /**
     * Gives [durationMs] and [curve] to the animations that start on the step and belong to [phase],
     * where they have a value of their own: that value wins over the phase's, so the phase alone would
     * change nothing. `null` changes nothing. A text morph reads the phases of the step already.
     */
    fun updateOwnTimingOfPhase(
        doc: DeckDocument,
        snapshot: DocumentTimelineSnapshot,
        slideId: String,
        beatIndex: Int,
        phase: SlotPhase,
        durationMs: Int?,
        curve: Curve?,
    ): DeckDocument {
        if (durationMs == null && curve == null) return doc
        val kinds = trackKindsOf(phase)
        return snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .filter { it.slideId == slideId && it.beatIndex == beatIndex && it.trackPlan.kind in kinds && !it.isTextMorph }
            .fold(doc) { acc, ref ->
                val build = findNodeOnSlide(acc, slideId, ref.nodeId)?.builds?.getOrNull(ref.buildIndex)
                // A chart that builds in over several steps has its timing from its first step.
                if (build == null || build.beat != beatIndex) return@fold acc
                updateBuildTimingDoc(
                    doc = acc,
                    slideId = slideId,
                    nodeId = ref.nodeId,
                    buildIndex = ref.buildIndex,
                    delayMs = null,
                    durationMs = durationMs.takeIf { build.durationMs != null },
                    curve = curve.takeIf { build.curve != null },
                )
            }
    }

    fun resolvedTransitionPhases(
        doc: DeckDocument,
        themeName: String?,
        fromSlideId: String,
    ): ResolvedPhaseTimings {
        val themeMotion = resolveActiveTheme(doc, themeName)?.motion
        val transition = effectiveTransitionSpec(doc, themeName, fromSlideId)
        val defaultDur = transition.durationMs ?: themeMotion?.durationMs ?: SEGMENT_PLANNER_DEFAULT_DURATION_MS
        val defaultCurve = transition.curve ?: themeMotion?.curve ?: Curve.EaseInOut
        val phases = transition.phases

        fun resolvePhase(explicit: Timing?): Timing = Timing(
            delayMs = explicit?.delayMs ?: 0,
            durationMs = explicit?.durationMs ?: defaultDur,
            curve = explicit?.curve ?: defaultCurve,
        )
        return ResolvedPhaseTimings(
            exit = resolvePhase(phases?.exit),
            move = resolvePhase(phases?.move),
            enter = resolvePhase(phases?.enter),
        )
    }

    fun resolvedTextMorphPhases(
        doc: DeckDocument,
        themeName: String?,
        ref: DocumentTimelineTrackRef,
    ): ResolvedPhaseTimings {
        val morph = currentTextMorphSpec(doc, themeName, ref)
        val parentPhases = when (ref) {
            is DocumentTimelineTrackRef.SlideBuildTrack -> stepPhasesForText(doc, ref)
            is DocumentTimelineTrackRef.TransitionTrackBar ->
                effectiveTransitionSpec(doc, themeName, ref.fromSlideId).phases?.relativeToMove()
            else -> null
        }
        val themeMotion = resolveActiveTheme(doc, themeName)?.motion
        val defaultDur = themeMotion?.durationMs ?: SEGMENT_PLANNER_DEFAULT_DURATION_MS
        val defaultCurve = themeMotion?.curve ?: Curve.EaseInOut
        // The planned slots carry the resolved sequence (see TextMorphPhaseDefaults). The `@size`
        // slot counts for Move, so a morph whose words all change still shows its real move timing.
        val pieces = when (ref) {
            is DocumentTimelineTrackRef.SlideBuildTrack -> ref.trackPlan.pieces
            is DocumentTimelineTrackRef.TransitionTrackBar -> ref.trackPlan.pieces
            else -> null
        }
        val slots = pieces?.slots.orEmpty()

        // A word placed by hand keeps its own start, so it says nothing about the phase's delay.
        val manualAddresses = handPlacedAddresses(morph, pieces)

        fun resolvePhase(phase: SlotPhase, morphT: Timing?, parentT: Timing?, defaultDelayMs: () -> Int): Timing {
            val phaseSlots = slots.filter { it.phase == phase }
            // The planner's own phase delay, before stagger offsets: a cascaded word starts later
            // than the phase, so its start would add the offset again on every edit.
            val cascaded = phaseSlots.filter { it.address !in manualAddresses }
            val slotDelay = if (cascaded.isEmpty()) null else pieces?.phaseDelaysMs?.get(phase) ?: cascaded.minOf { it.startMs }
            val slotDur = phaseSlots.firstOrNull()?.durationMs
            val slotCurve = phaseSlots.firstOrNull()?.curve
            // What plays wins; the explicit fields only fill in phases that have no pieces.
            return Timing(
                delayMs = slotDelay ?: morphT?.delayMs ?: parentT?.delayMs ?: defaultDelayMs(),
                durationMs = slotDur ?: morphT?.durationMs ?: parentT?.durationMs ?: defaultDur,
                curve = slotCurve ?: morphT?.curve ?: parentT?.curve ?: defaultCurve,
            )
        }
        val exit = resolvePhase(SlotPhase.Exit, morph?.phases?.exit, parentPhases?.exit) { 0 }
        val move = resolvePhase(SlotPhase.Move, morph?.phases?.move, parentPhases?.move) { 0 }
        // With every entering word placed by hand, Enter keeps its default place in the sequence.
        val enter = resolvePhase(SlotPhase.Enter, morph?.phases?.enter, parentPhases?.enter) {
            (move.delayMs ?: 0) +
                ((move.durationMs ?: 0) * TextMorphPhaseDefaults.ENTER_AFTER_MOVE_FRACTION).roundToInt()
        }
        return ResolvedPhaseTimings(exit = exit, move = move, enter = enter)
    }

    /** The first build that [nodeId] plays on a step: the one that a manual start moves. */
    private fun firstBuildTrack(snapshot: DocumentTimelineSnapshot, slideId: String, beatIndex: Int, nodeId: String): TrackPlan? =
        snapshot.slideBeatPlans[slideId]?.getOrNull(beatIndex)?.tracks
            ?.firstOrNull { it.nodeId == nodeId && it.kind != TrackKind.SpecimenTrack }

    /** Whether [nodeId] waits for another element on a step. A manual start does not count there. */
    fun waitsForAnotherNode(snapshot: DocumentTimelineSnapshot, slideId: String, beatIndex: Int, nodeId: String): Boolean =
        firstBuildTrack(snapshot, slideId, beatIndex, nodeId)?.isSequenced == true

    /**
     * What the step's Elements table shows as the start of [nodeId]: its manual start, or the offset that the
     * stagger gives it. For a node that waits for another one, it is where the node starts in the step.
     */
    fun plannedNodeDelayMs(
        doc: DeckDocument,
        snapshot: DocumentTimelineSnapshot,
        slideId: String,
        beatIndex: Int,
        nodeId: String,
    ): Int {
        val slide = doc.slides.firstOrNull { it.id == slideId }
        val track = firstBuildTrack(snapshot, slideId, beatIndex, nodeId)
        if (track?.isSequenced == true) return track.startMs
        val manual = slide?.beats?.getOrNull(beatIndex)?.stagger?.manual?.get(nodeId)
        if (manual != null) return manual
        if (track == null) return 0
        val phaseDelay = when (track.kind) {
            TrackKind.Exit -> slide?.beats?.getOrNull(beatIndex)?.phases?.exit?.delayMs ?: 0
            TrackKind.Enter -> slide?.beats?.getOrNull(beatIndex)?.phases?.enter?.delayMs ?: 0
            else -> slide?.beats?.getOrNull(beatIndex)?.phases?.move?.delayMs ?: 0
        }
        // The build's own delay comes on top of the stagger offset, so it is not part of it.
        val build = track.buildIndex?.let { findNodeOnSlide(doc, slideId, nodeId)?.builds?.getOrNull(it) }
        return (track.startMs - phaseDelay - (build?.delayMs ?: 0)).coerceAtLeast(0)
    }

    /**
     * What the transition's Elements table shows as the start of [nodeId]: its manual start, or the offset that
     * the stagger gives it. For a node that takes no start of its own ([takesOwnStart]), it is where the node
     * starts in the transition.
     */
    fun plannedTransitionNodeDelayMs(
        doc: DeckDocument,
        themeName: String?,
        snapshot: DocumentTimelineSnapshot,
        fromSlideId: String,
        toSlideId: String,
        nodeId: String,
    ): Int {
        val tr = effectiveTransitionSpec(doc, themeName, fromSlideId)
        val bars = snapshot.transitionBars(fromSlideId, toSlideId, nodeId)
        if (bars.isNotEmpty() && bars.none { it.takesOwnStart(doc, themeName) }) return bars.first().trackPlan.startMs
        val manual = tr.stagger?.manual?.get(nodeId)
        if (manual != null) return manual
        val plan = snapshot.transitionPlans[fromSlideId to toSlideId]
        val track = plan?.tracks?.firstOrNull { it.nodeId == nodeId && it.kind != TrackKind.TransitionSlide }
            ?: return 0
        // An unmatched element's own `magicMove` delay replaces its phase's. Only a top-level one plays its own.
        fun ownMotion(slideId: String) = drawnSlide(doc, slideId)?.nodes?.firstOrNull { it.id == nodeId }?.magicMove
        val baseDelay = (tr.delayMs ?: 0) + when (track.kind) {
            TrackKind.TransitionExit -> ownMotion(fromSlideId)?.exit?.delayMs?.coerceAtLeast(0) ?: tr.phases?.exit?.delayMs ?: 0
            TrackKind.TransitionEnter -> ownMotion(toSlideId)?.enter?.delayMs?.coerceAtLeast(0) ?: tr.phases?.enter?.delayMs ?: 0
            else -> tr.phases?.move?.delayMs ?: 0
        }
        return (track.startMs - baseDelay).coerceAtLeast(0)
    }

    /** The addresses of the pieces of [morph] placed by hand, as [pieces] names them. */
    private fun handPlacedAddresses(morph: TextMorphSpec?, pieces: PieceSchedule?): Set<String> =
        ManualDelayKeys.byPieceAddress(morph?.stagger?.manual.orEmpty(), ManualDelayKeys.leavingAddresses(pieces)).keys

    /**
     * [manual] with the delay of the piece at [address] under that address only. A leaving piece can
     * have its delay under an older form of its key; without this, that form would stay behind.
     */
    fun withCurrentKey(manual: Map<String, Int>, ref: DocumentTimelineTrackRef, address: String): Map<String, Int> =
        ManualDelayKeys.byPieceAddress(manual, ManualDelayKeys.leavingAddresses(piecesOf(ref)).filter { it == address })

    /** The hand-set delays of [ref]'s pieces, by the address each piece has in the plan. */
    fun currentFragmentManualDelays(doc: DeckDocument, themeName: String?, ref: DocumentTimelineTrackRef): Map<String, Int> =
        ManualDelayKeys.byPieceAddress(savedFragmentManualDelays(doc, themeName, ref), ManualDelayKeys.leavingAddresses(piecesOf(ref)))

    private fun savedFragmentManualDelays(doc: DeckDocument, themeName: String?, ref: DocumentTimelineTrackRef): Map<String, Int> = when (ref) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> {
            val node = findNodeOnSlide(doc, ref.slideId, ref.nodeId)
            val build = node?.builds?.getOrNull(ref.buildIndex)
            when (build) {
                is Build.Change -> node?.let { BuildChangeEdits.effectiveMorph(it, ref.buildIndex) }?.stagger?.manual.orEmpty()
                is Build.Enter -> build.stagger?.manual.orEmpty()
                is Build.Exit -> build.stagger?.manual.orEmpty()
                is Build.Emphasis -> build.stagger?.manual.orEmpty()
                is Build.Playback, is Build.Sim, null -> emptyMap()
            }
        }
        is DocumentTimelineTrackRef.TransitionTrackBar -> {
            val spec = effectiveTransitionSpec(doc, themeName, ref.fromSlideId).text[ref.nodeId]
                ?: pairedTextMorph(doc, ref)
            spec?.stagger?.manual.orEmpty()
        }
        else -> emptyMap()
    }

    fun currentTextMorphSpec(doc: DeckDocument, themeName: String?, ref: DocumentTimelineTrackRef): TextMorphSpec? = when (ref) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> {
            if (!ref.isTextMorph) return null
            findNodeOnSlide(doc, ref.slideId, ref.nodeId)
                ?.let { BuildChangeEdits.effectiveMorph(it, ref.buildIndex) }
                ?: TextMorphSpec()
        }
        is DocumentTimelineTrackRef.TransitionTrackBar -> {
            if (!ref.isTextMorph) return null
            effectiveTransitionSpec(doc, themeName, ref.fromSlideId).text[ref.nodeId]
                ?: pairedTextMorph(doc, ref)
                ?: TextMorphSpec()
        }
        else -> null
    }

    fun mutateTextTrackStaggerDoc(
        doc: DeckDocument,
        themeName: String?,
        ref: DocumentTimelineTrackRef,
        transform: (Stagger) -> Stagger?,
    ): DeckDocument = when (ref) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> updateNodeOnSlide(doc, ref.slideId, ref.nodeId) { node ->
            val build = node.builds.getOrNull(ref.buildIndex) ?: return@updateNodeOnSlide node
            val updatedBuilds = node.builds.toMutableList()
            updatedBuilds[ref.buildIndex] = when (build) {
                is Build.Change -> {
                    val baseMorph = BuildChangeEdits.effectiveMorph(node, ref.buildIndex)
                    val nextStagger = transform(baseMorph.stagger ?: Stagger())
                    build.copy(morph = baseMorph.copy(stagger = nextStagger))
                }
                is Build.Enter -> build.copy(stagger = transform(build.stagger ?: Stagger()))
                is Build.Exit -> build.copy(stagger = transform(build.stagger ?: Stagger()))
                is Build.Emphasis -> build.copy(stagger = transform(build.stagger ?: Stagger()))
                is Build.Playback, is Build.Sim -> build
            }
            node.copy(builds = updatedBuilds)
        }
        is DocumentTimelineTrackRef.TransitionTrackBar -> updateSlideTransition(doc, themeName, ref.fromSlideId) { tr ->
            val baseMorph = tr.text[ref.nodeId]
                ?: pairedTextMorph(doc, ref)
                ?: TextMorphSpec()
            val nextStagger = transform(baseMorph.stagger ?: Stagger())
            val nextMap = LinkedHashMap(tr.text)
            nextMap[ref.nodeId] = baseMorph.copy(stagger = nextStagger)
            tr.copy(text = nextMap)
        }
        else -> doc
    }

    /**
     * Edits one phase of a text morph. The morph's own phases replace the inherited ones as a whole,
     * so a morph without its own starts from the step's or transition's: the other phases stay put.
     */
    fun updateTextMorphPhaseTimingDoc(
        doc: DeckDocument,
        themeName: String?,
        ref: DocumentTimelineTrackRef,
        phase: SlotPhase,
        delayMs: Int?,
        durationMs: Int?,
        curve: Curve?,
    ): DeckDocument = when (ref) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> updateNodeOnSlide(doc, ref.slideId, ref.nodeId) { node ->
            val build = node.builds.getOrNull(ref.buildIndex) as? Build.Change ?: return@updateNodeOnSlide node
            val baseMorph = BuildChangeEdits.effectiveMorph(node, ref.buildIndex)
            val basePhases = baseMorph.phases ?: stepPhasesForText(doc, ref)
            val nextMorph = baseMorph.copy(
                phases = updatePhases(basePhases, phase, delayMs, durationMs, curve, keepExistingDuration = curve !is Curve.Spring),
            )
            val updatedBuilds = node.builds.toMutableList()
            updatedBuilds[ref.buildIndex] = build.copy(morph = nextMorph)
            node.copy(builds = updatedBuilds)
        }
        is DocumentTimelineTrackRef.TransitionTrackBar -> updateSlideTransition(doc, themeName, ref.fromSlideId) { tr ->
            val baseMorph = tr.text[ref.nodeId]
                ?: pairedTextMorph(doc, ref)
                ?: TextMorphSpec()
            val element = tr.elements[ref.nodeId].takeIf { ref.trackPlan.kind == TrackKind.TransitionMove }
            val basePhases = baseMorph.phases
                ?: MagicMoveElementTiming.textParentPhases(element, tr.phases?.relativeToMove())
            val nextMorph = baseMorph.copy(
                phases = updatePhases(basePhases, phase, delayMs, durationMs, curve, keepExistingDuration = curve !is Curve.Spring),
            )
            val nextMap = LinkedHashMap(tr.text)
            nextMap[ref.nodeId] = nextMorph
            tr.copy(text = nextMap)
        }
        else -> doc
    }

    /** Changes the timing of one build. A new spring curve clears its duration ([SpringDurations]). */
    fun updateBuildTimingDoc(
        doc: DeckDocument,
        slideId: String,
        nodeId: String,
        buildIndex: Int,
        delayMs: Int?,
        durationMs: Int?,
        curve: Curve?,
    ): DeckDocument = updateNodeOnSlide(doc, slideId, nodeId) { node ->
        if (buildIndex !in node.builds.indices) return@updateNodeOnSlide node
        val updated = node.builds.toMutableList()
        val build = updated[buildIndex]
        updated[buildIndex] = build.withTiming(
            delayMs = delayMs?.coerceAtLeast(0),
            durationMs = durationMs?.coerceAtLeast(0),
            curve = curve,
            keepsDuration = curve !is Curve.Spring || SpringDurations.typesWholeText(node, build),
        )
        node.copy(builds = updated)
    }

    fun updateSpecimenTrackDoc(
        doc: DeckDocument,
        slideId: String,
        nodeId: String,
        trackName: String,
        delayMs: Int?,
        durationMs: Int?,
        curve: Curve?,
    ): DeckDocument = updateNodeOnSlide(doc, slideId, nodeId) { node ->
        val sp = node.specimen ?: return@updateNodeOnSlide node
        val prev = sp.tracks[trackName] ?: SpecimenTrackOverride()
        val next = prev.copy(
            delayMs = delayMs?.coerceAtLeast(0) ?: prev.delayMs,
            durationMs = durationMs?.coerceAtLeast(0) ?: prev.durationMs.takeIf { curve !is Curve.Spring },
            curve = curve ?: prev.curve,
        )
        val nextMap = LinkedHashMap(sp.tracks)
        nextMap[trackName] = next
        node.copy(specimen = sp.copy(tracks = nextMap))
    }

    fun updateBeatSpec(
        doc: DeckDocument,
        slideId: String,
        beatIndex: Int,
        transform: (BeatSpec) -> BeatSpec,
    ): DeckDocument {
        val sIdx = doc.slides.indexOfFirst { it.id == slideId }
        if (sIdx < 0) return doc
        val slide = doc.slides[sIdx]
        if (beatIndex !in slide.beats.indices) return doc
        val updatedBeats = slide.beats.toMutableList()
        updatedBeats[beatIndex] = transform(updatedBeats[beatIndex])
        val updatedSlides = doc.slides.toMutableList()
        updatedSlides[sIdx] = slide.copy(beats = updatedBeats)
        return doc.copy(slides = updatedSlides)
    }

    fun updateSlideTransition(
        doc: DeckDocument,
        themeName: String?,
        fromSlideId: String,
        transform: (TransitionSpec) -> TransitionSpec,
    ): DeckDocument {
        val sIdx = doc.slides.indexOfFirst { it.id == fromSlideId }
        if (sIdx < 0) return doc
        val slide = doc.slides[sIdx]
        val base = slide.transition
            ?: resolveActiveTheme(doc, themeName)?.motion?.transition
            ?: TransitionSpec(type = TransitionType.Dissolve)
        val updatedSlides = doc.slides.toMutableList()
        updatedSlides[sIdx] = slide.copy(transition = transform(base))
        return doc.copy(slides = updatedSlides)
    }

    fun updateNodeOnSlide(
        doc: DeckDocument,
        slideId: String,
        nodeId: String,
        transform: (NodeSpec) -> NodeSpec,
    ): DeckDocument {
        val sIdx = doc.slides.indexOfFirst { it.id == slideId }
        if (sIdx < 0) return doc
        val slide = doc.slides[sIdx]
        val updatedNodes = slide.nodes.map { rewriteNode(it, nodeId, transform) }
        val updatedSlides = doc.slides.toMutableList()
        updatedSlides[sIdx] = slide.copy(nodes = updatedNodes)
        return doc.copy(slides = updatedSlides)
    }

    fun rewriteNode(node: NodeSpec, targetId: String, transform: (NodeSpec) -> NodeSpec): NodeSpec {
        val withChildren = when {
            node.stack != null -> node.copy(
                stack = node.stack!!.copy(children = node.stack!!.children.map { rewriteNode(it, targetId, transform) }),
            )
            node.row != null -> node.copy(
                row = node.row!!.copy(children = node.row!!.children.map { rewriteNode(it, targetId, transform) }),
            )
            node.column != null -> node.copy(
                column = node.column!!.copy(children = node.column!!.children.map { rewriteNode(it, targetId, transform) }),
            )
            node.loupe != null -> node.copy(
                loupe = node.loupe!!.copy(children = node.loupe!!.children.map { rewriteNode(it, targetId, transform) }),
            )
            else -> node
        }
        return if (withChildren.id == targetId) transform(withChildren) else withChildren
    }

    fun findNodeOnSlide(doc: DeckDocument, slideId: String, nodeId: String): NodeSpec? =
        doc.slides.firstOrNull { it.id == slideId }?.let { findNodeIn(it, nodeId) }

    fun findNodeIn(slide: SlideSpec, nodeId: String): NodeSpec? {
        fun search(nodes: List<NodeSpec>): NodeSpec? {
            for (n in nodes) {
                if (n.id == nodeId) return n
                search(n.children)?.let { return it }
            }
            return null
        }
        return search(slide.nodes)
    }

    fun updatePhases(
        phases: Phases?,
        phase: SlotPhase,
        delayMs: Int?,
        durationMs: Int?,
        curve: Curve?,
        keepExistingDelay: Boolean = true,
        keepExistingDuration: Boolean = true,
        keepExistingCurve: Boolean = true,
    ): Phases {
        val base = phases ?: Phases()
        fun merge(existing: Timing?): Timing = Timing(
            delayMs = delayMs?.coerceAtLeast(0) ?: if (keepExistingDelay) existing?.delayMs else null,
            durationMs = durationMs?.coerceAtLeast(0) ?: if (keepExistingDuration) existing?.durationMs else null,
            curve = curve ?: if (keepExistingCurve) existing?.curve else null,
        )
        return when (phase) {
            SlotPhase.Exit -> base.copy(exit = merge(base.exit))
            SlotPhase.Move -> base.copy(move = merge(base.move))
            SlotPhase.Enter -> base.copy(enter = merge(base.enter))
        }
    }

    fun phaseDelayForBuild(doc: DeckDocument, ref: DocumentTimelineTrackRef.SlideBuildTrack): Int {
        val slide = doc.slides.firstOrNull { it.id == ref.slideId } ?: return 0
        val beat = slide.beats.getOrNull(ref.beatIndex) ?: return 0
        val phases = beat.phases ?: return 0
        val timing = when (ref.trackPlan.kind) {
            TrackKind.Exit -> phases.exit
            TrackKind.Enter -> phases.enter
            else -> phases.move
        }
        return timing?.delayMs ?: 0
    }

    fun findBuildDelayMs(doc: DeckDocument, ref: DocumentTimelineTrackRef.SlideBuildTrack): Int {
        val node = findNodeOnSlide(doc, ref.slideId, ref.nodeId) ?: return 0
        return node.builds.getOrNull(ref.buildIndex)?.delayMs ?: 0
    }

    fun dependencyEndMsForSequencedBuild(
        snapshot: DocumentTimelineSnapshot,
        ref: DocumentTimelineTrackRef.SlideBuildTrack,
    ): Int {
        val beatPlan = snapshot.slideBeatPlans[ref.slideId]?.getOrNull(ref.beatIndex)
        val planned = beatPlan?.tracks?.firstOrNull {
            it.nodeId == ref.nodeId && it.buildIndex == ref.buildIndex
        } ?: ref.trackPlan
        return planned.dependencyEndMs
    }

    /**
     * Mutation plan for resizing a text-morph timeline bar to a requested total span.
     * - [fallbackDurationMs]: the morph's new base duration `D`, written to `build.durationMs` (slide
     *   build), or to the field the transition's `D` comes from: `transition.phases.move.durationMs`
     *   when that is set, else `transition.durationMs` ([baseIsTransitionDuration]). Writing `D` where
     *   it already lives keeps every default proportional.
     * - [morphPhaseDurations]: explicit per-phase durations to persist on the morph's `phases` when
     *   explicit phase durations control or bound the span.
     */
    data class TextMorphResizePlan(
        val fallbackDurationMs: Int? = null,
        val morphPhaseDurations: Map<SlotPhase, Int> = emptyMap(),
        /** Delays pinned to their current value, so writing durations does not move a phase's start. */
        val morphPhaseDelays: Map<SlotPhase, Int> = emptyMap(),
        /** A transition's `D` lives in `transition.durationMs`, not in an explicit move phase. */
        val baseIsTransitionDuration: Boolean = false,
    )

    /**
     * Converts a requested total displayed track span [requestedSpanMs] into the per-fragment
     * or token `build.durationMs` to persist on a non-morph [ref]:
     * - Code warp: inverts [warpSchedule]'s `totalSpanMs`.
     * - Staggered delivery (`by != Whole`): subtracts the max fragment start offset.
     * - Whole build: returns [requestedSpanMs] unchanged.
     */
    fun buildDurationForTotalSpan(
        snapshot: DocumentTimelineSnapshot,
        ref: DocumentTimelineTrackRef.SlideBuildTrack,
        requestedSpanMs: Int,
    ): Int {
        val clamped = requestedSpanMs.coerceAtLeast(0)
        val beatPlan = snapshot.slideBeatPlans[ref.slideId]?.getOrNull(ref.beatIndex)
        val planned = beatPlan?.tracks?.firstOrNull {
            it.nodeId == ref.nodeId && it.buildIndex == ref.buildIndex
        } ?: ref.trackPlan

        if (planned.warpSchedule != null) {
            return invertWarpSpanToTokenDurationMs(clamped)
        }
        // A repeated build's bar spans every counted pass, and `durationMs` is one pass.
        val passes = planned.repeat?.passes?.coerceAtLeast(1) ?: 1
        val pieces = planned.pieces
        if (pieces == null || pieces.slots.isEmpty()) return clamped / passes
        val maxSlotStart = pieces.slots.maxOf { it.startMs }
        return ((clamped - maxSlotStart).coerceAtLeast(0)) / passes
    }

    /**
     * Plans the duration mutation(s) for resizing a slide text-morph build [ref] to [requestedSpanMs].
     * Returns `null` when no editable morph phase can achieve or move toward [requestedSpanMs]
     * (e.g., all present phases are spring-driven or already pinned at an irreducible floor).
     */
    fun planSlideTextMorphResize(
        doc: DeckDocument,
        themeName: String?,
        snapshot: DocumentTimelineSnapshot,
        ref: DocumentTimelineTrackRef.SlideBuildTrack,
        requestedSpanMs: Int,
    ): TextMorphResizePlan? {
        val clamped = requestedSpanMs.coerceAtLeast(0)
        val beatPlan = snapshot.slideBeatPlans[ref.slideId]?.getOrNull(ref.beatIndex)
        val planned = beatPlan?.tracks?.firstOrNull {
            it.nodeId == ref.nodeId && it.buildIndex == ref.buildIndex
        } ?: ref.trackPlan
        val pieces = planned.pieces ?: return TextMorphResizePlan(fallbackDurationMs = clamped)

        val slide = doc.slides.firstOrNull { it.id == ref.slideId }
        val node = findNodeOnSlide(doc, ref.slideId, ref.nodeId)
        val build = node?.builds?.getOrNull(ref.buildIndex) as? Build.Change
        val beatPhases = slide?.beats?.getOrNull(ref.beatIndex)?.phases
        val resolvedMorph = if (node != null && build != null) {
            val beforeNode = JsonMergePatch.resolveNodeBeforeBuild(node, ref.buildIndex)
            val afterNode = JsonMergePatch.resolveNodeAfterBuild(node, ref.buildIndex)
            build.morph ?: afterNode.text?.morph ?: beforeNode.text?.morph
        } else {
            null
        }
        val effectivePhases = resolvedMorph?.phases ?: stepPhasesForText(doc, ref)
        val themeMotion = resolveActiveTheme(doc, themeName)?.motion
        val fallbackCurve = build?.curve
            ?: beatPhases?.move?.curve
            ?: themeMotion?.curve
            ?: Curve.EaseInOut

        val baseDurationMs = when (fallbackCurve) {
            is Curve.Spring -> CurveEvaluator.springSettleDurationMs(fallbackCurve.damping, fallbackCurve.stiffness)
            else -> build?.durationMs ?: beatPhases?.move?.durationMs ?: themeMotion?.durationMs
                ?: SEGMENT_PLANNER_DEFAULT_DURATION_MS
        }
        return TextMorphResizePlanner.plan(
            pieces = pieces,
            currentSpanMs = planned.durationMs,
            requestedSpanMs = clamped,
            currentBaseDurationMs = baseDurationMs,
            fallbackCurve = fallbackCurve,
            phasesForBase = { effectivePhases },
            baseIsEditable = fallbackCurve !is Curve.Spring,
            manualAddresses = handPlacedAddresses(resolvedMorph, pieces),
        )
    }

    /**
     * Plans the duration mutation(s) for resizing a cross-slide text-morph transition track [ref]
     * to [requestedSpanMs]. Returns `null` when no editable morph phase can move toward [requestedSpanMs].
     */
    fun planTransitionTextMorphResize(
        doc: DeckDocument,
        themeName: String?,
        snapshot: DocumentTimelineSnapshot,
        ref: DocumentTimelineTrackRef.TransitionTrackBar,
        requestedSpanMs: Int,
    ): TextMorphResizePlan? {
        val clamped = requestedSpanMs.coerceAtLeast(0)
        val trPlan = snapshot.transitionPlans[ref.fromSlideId to ref.toSlideId]
        val planned = trPlan?.tracks?.firstOrNull {
            it.nodeId == ref.nodeId && it.kind == ref.trackPlan.kind
        } ?: ref.trackPlan
        val pieces = planned.pieces ?: return TextMorphResizePlan(fallbackDurationMs = clamped)

        val tr = effectiveTransitionSpec(doc, themeName, ref.fromSlideId)
        val resolvedMorph = tr.text[ref.nodeId] ?: pairedTextMorph(doc, ref)
        // A Magic Move element's own duration and curve (`transition.elements`) are its morph base.
        val element = tr.elements[ref.nodeId].takeIf { ref.trackPlan.kind == TrackKind.TransitionMove }
        val relativeParentPhases = MagicMoveElementTiming.textParentPhases(element, tr.phases?.relativeToMove())
        val effectivePhases = resolvedMorph?.phases ?: relativeParentPhases
        val themeMotion = resolveActiveTheme(doc, themeName)?.motion
        val defaultCurve = tr.curve ?: themeMotion?.curve ?: Curve.EaseInOut
        val sharedCurve = tr.phases?.move?.curve ?: defaultCurve
        val sharedDurationMs = when (sharedCurve) {
            is Curve.Spring -> CurveEvaluator.springSettleDurationMs(sharedCurve.damping, sharedCurve.stiffness)
            else -> tr.phases?.move?.durationMs ?: tr.durationMs ?: themeMotion?.durationMs
                ?: SEGMENT_PLANNER_DEFAULT_DURATION_MS
        }
        val (moveCurve, baseDurationMs) = MagicMoveElementTiming.resolve(element, sharedCurve, sharedDurationMs)
        // Without its own phases, the morph's move inherits the transition's move duration, which
        // is also the base the defaults scale from: resizing then rewrites that shared duration.
        val parentMove = relativeParentPhases?.move
        val moveTracksBase = resolvedMorph?.phases == null && parentMove?.durationMs != null
        // A move track's new base is written as the element's own duration (`transition.elements`).
        // Each candidate is then planned as it will be after that write: the element's duration drops
        // the inherited move phase duration, so the bar ends at the requested length.
        val writesElementDuration = ref.trackPlan.kind == TrackKind.TransitionMove
        val parentPhasesAfterWrite: (Int) -> Phases? = { base ->
            MagicMoveElementTiming.textParentPhases(
                (element ?: MagicMoveElementSpec()).copy(durationMs = base),
                tr.phases?.relativeToMove(),
            )
        }
        return TextMorphResizePlanner.plan(
            pieces = pieces,
            currentSpanMs = planned.durationMs,
            requestedSpanMs = clamped,
            currentBaseDurationMs = baseDurationMs,
            fallbackCurve = moveCurve,
            phasesForBase = { base ->
                when {
                    resolvedMorph?.phases != null -> effectivePhases
                    // The current base is the schedule as it is now; every other base is a write.
                    writesElementDuration -> if (base == baseDurationMs) effectivePhases else parentPhasesAfterWrite(base)
                    moveTracksBase -> relativeParentPhases?.copy(move = parentMove?.copy(durationMs = base))
                    else -> effectivePhases
                }
            },
            baseIsEditable = moveCurve !is Curve.Spring,
            manualAddresses = handPlacedAddresses(resolvedMorph, pieces),
        )?.let { plan ->
            // Without an explicit move duration, `D` is the transition's own duration. Writing it
            // there, not as a new move phase, keeps the defaults proportional on the next plan.
            if (plan.fallbackDurationMs != null && (element?.durationMs != null || tr.phases?.move?.durationMs == null)) {
                plan.copy(baseIsTransitionDuration = true)
            } else {
                plan
            }
        }
    }

    /** Applies a [TextMorphResizePlan] to a slide build's timing and/or `build.morph.phases`. */
    fun applySlideTextMorphResizeDoc(
        doc: DeckDocument,
        ref: DocumentTimelineTrackRef.SlideBuildTrack,
        plan: TextMorphResizePlan,
    ): DeckDocument {
        val beatPhases = stepPhasesForText(doc, ref)
        return updateNodeOnSlide(doc, ref.slideId, ref.nodeId) { node ->
            val build = node.builds.getOrNull(ref.buildIndex) as? Build.Change ?: return@updateNodeOnSlide node
            val beforeNode = JsonMergePatch.resolveNodeBeforeBuild(node, ref.buildIndex)
            val afterNode = JsonMergePatch.resolveNodeAfterBuild(node, ref.buildIndex)
            val baseMorph = build.morph ?: afterNode.text?.morph ?: beforeNode.text?.morph ?: TextMorphSpec()
            val nextPhases = applyMorphPhaseDurations(
                basePhases = baseMorph.phases ?: beatPhases,
                plan = plan,
            )
            val updatedBuilds = node.builds.toMutableList()
            updatedBuilds[ref.buildIndex] = build.copy(
                durationMs = plan.fallbackDurationMs ?: build.durationMs,
                morph = baseMorph.copy(phases = nextPhases),
            )
            node.copy(builds = updatedBuilds)
        }
    }

    /** Applies a per-node [TextMorphResizePlan] to `slide.transition.text[nodeId].phases`. */
    fun applyTransitionTextMorphResizeDoc(
        doc: DeckDocument,
        themeName: String?,
        ref: DocumentTimelineTrackRef.TransitionTrackBar,
        plan: TextMorphResizePlan,
    ): DeckDocument {
        return updateSlideTransition(doc, themeName, ref.fromSlideId) { tr ->
            val baseMorph = tr.text[ref.nodeId] ?: pairedTextMorph(doc, ref) ?: TextMorphSpec()
            // The same parent phases the planner used: an element's own duration or curve drops the
            // shared move phase's, so writing them back here would retime the element.
            val element = tr.elements[ref.nodeId].takeIf { ref.trackPlan.kind == TrackKind.TransitionMove }
            val nextPhases = applyMorphPhaseDurations(
                basePhases = baseMorph.phases
                    ?: MagicMoveElementTiming.textParentPhases(element,tr.phases?.relativeToMove()),
                plan = plan,
            )
            val nextMap = LinkedHashMap(tr.text)
            nextMap[ref.nodeId] = baseMorph.copy(phases = nextPhases)
            tr.copy(text = nextMap)
        }
    }

    private fun applyMorphPhaseDurations(
        basePhases: Phases?,
        plan: TextMorphResizePlan,
    ): Phases {
        var acc = basePhases ?: Phases()
        for (phase in SlotPhase.entries) {
            val durationMs = plan.morphPhaseDurations[phase]
            val delayMs = plan.morphPhaseDelays[phase]
            if (durationMs == null && delayMs == null) continue
            acc = updatePhases(phases = acc, phase = phase, delayMs = delayMs, durationMs = durationMs, curve = null)
        }
        return acc
    }

    /** The phases of [ref]'s step, as the planner gives them to a text morph without its own. */
    private fun stepPhasesForText(doc: DeckDocument, ref: DocumentTimelineTrackRef.SlideBuildTrack): Phases? =
        doc.slides.firstOrNull { it.id == ref.slideId }?.beats?.getOrNull(ref.beatIndex)?.phases?.forTextChange(ref.trackPlan.isSequenced)

    private fun phaseTiming(phases: Phases?, phase: SlotPhase): Timing? = when (phase) {
        SlotPhase.Exit -> phases?.exit
        SlotPhase.Move -> phases?.move
        SlotPhase.Enter -> phases?.enter
    }

    private fun invertWarpSpanToTokenDurationMs(targetSpanMs: Int): Int {
        if (targetSpanMs <= 0) return 0
        var lo = 0
        var hi = targetSpanMs * 2 + 200
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (warpSchedule(mid, reducedMotion = false).totalSpanMs < targetSpanMs) {
                lo = mid + 1
            } else {
                hi = mid
            }
        }
        if (lo == 0) return 0
        val loDiff = abs(warpSchedule(lo, reducedMotion = false).totalSpanMs - targetSpanMs)
        val prevDiff = abs(warpSchedule(lo - 1, reducedMotion = false).totalSpanMs - targetSpanMs)
        return if (prevDiff <= loDiff) lo - 1 else lo
    }

    fun transitionTrackBaseDelay(
        doc: DeckDocument,
        themeName: String?,
        ref: DocumentTimelineTrackRef.TransitionTrackBar,
    ): Int {
        // An unmatched element's own `magicMove` delay replaces its phase's.
        if (ref.playsOwnUnmatchedMotion(drawnSlide(doc, ref.unmatchedSlideId))) return MagicMoveUnmatchedEdits.ownBaseDelayMs(doc, themeName, ref)
        val tr = doc.slides.firstOrNull { it.id == ref.fromSlideId }?.transition
            ?: resolveActiveTheme(doc, themeName)?.motion?.transition
            ?: return 0
        val trDelay = tr.delayMs ?: 0
        val phases = tr.phases
        val phaseDelay = when (ref.trackPlan.kind) {
            TrackKind.TransitionExit -> phases?.exit?.delayMs ?: 0
            TrackKind.TransitionEnter -> phases?.enter?.delayMs ?: 0
            else -> phases?.move?.delayMs ?: 0
        }
        return trDelay + phaseDelay
    }

    fun phaseForTransitionKind(kind: TrackKind): SlotPhase? = when (kind) {
        TrackKind.TransitionExit -> SlotPhase.Exit
        TrackKind.TransitionMove -> SlotPhase.Move
        TrackKind.TransitionEnter -> SlotPhase.Enter
        else -> null
    }

    private fun Build.withTiming(delayMs: Int?, durationMs: Int?, curve: Curve?, keepsDuration: Boolean): Build = when (this) {
        is Build.Enter -> copy(
            delayMs = delayMs ?: this.delayMs,
            durationMs = durationMs ?: this.durationMs.takeIf { keepsDuration },
            curve = curve ?: this.curve,
        )
        is Build.Exit -> copy(
            delayMs = delayMs ?: this.delayMs,
            durationMs = durationMs ?: this.durationMs.takeIf { keepsDuration },
            curve = curve ?: this.curve,
        )
        is Build.Emphasis -> copy(
            delayMs = delayMs ?: this.delayMs,
            durationMs = durationMs ?: this.durationMs.takeIf { keepsDuration },
            curve = curve ?: this.curve,
        )
        is Build.Change -> copy(
            delayMs = delayMs ?: this.delayMs,
            durationMs = durationMs ?: this.durationMs.takeIf { keepsDuration },
            curve = curve ?: this.curve,
        )
        is Build.Playback, is Build.Sim -> this
    }
}
