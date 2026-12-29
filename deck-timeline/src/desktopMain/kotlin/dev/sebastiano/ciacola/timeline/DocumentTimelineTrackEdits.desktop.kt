package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.KeyboardTyping
import dev.sebastiano.ciacola.document.LoopConfigSpec
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TrackPlan

/** The bar of [ref] as the open gesture found it, or as it is now when no gesture is open. */
private fun DocumentTimelineController.editBasePlan(ref: DocumentTimelineTrackRef): TrackPlan? =
    editBaseSnapshot.trackRefsByTrackId[ref.trackId]?.barPlan

/**
 * Puts the document back as the open gesture found it and keeps the gesture open: the drag is back
 * where it began. Ending the gesture there records no undo step and pins no value.
 */
internal fun DocumentTimelineController.restoreGestureStart(): Boolean =
    applyDocumentMutation("Restore", useActiveGesture = true) { it }

/**
 * Track-bar direct manipulation (move start, resize duration, curve) for
 * [DocumentTimelineController], routed through the controller's transaction-aware mutation path.
 */
internal object DocumentTimelineTrackEdits {

    /**
     * Adjusts a track bar's start offset in the Timeline:
     * - Unsequenced beat builds write `beats[b].stagger.manual[nodeId]` subtracting phase delay and `build.delayMs`.
     * - Sequenced beat builds (`after` / prior same-node build) write `build.delayMs = max(0, target - depEnd)`.
     * - Cross-slide transition node tracks write `slide.transition.stagger.manual[nodeId]`.
     * - Specimen tracks write `specimen.tracks[trackName].delayMs`.
     *
     * A bar whose start playback ignores ([takesOwnStart]) stays as it is, and nothing is written.
     */
    fun dragTrackBarStart(
        c: DocumentTimelineController,
        ref: DocumentTimelineTrackRef,
        newRelativeStartMs: Int,
        useActiveGesture: Boolean,
    ): Boolean {
        if (!ref.takesOwnStart(c.store.committedDocument, c.activeThemeName)) {
            if (useActiveGesture && c.hasActiveGesture) c.restoreGestureStart()
            return false
        }
        val clamped = newRelativeStartMs.coerceAtLeast(0)
        if (useActiveGesture && c.hasActiveGesture && clamped == c.editBasePlan(ref)?.startMs) return c.restoreGestureStart()
        // Every move of a drag is written onto the document as it was when the drag began (the open
        // gesture's start), never onto the previous move's preview. So the delays this move keeps or
        // replaces are read from that same document. Read from the preview, a bar with its own delay
        // jumped between two positions under a still pointer, and the drop could keep nothing.
        // Without an open gesture the edit applies to the committed document too.
        val doc = c.store.committedDocument
        return when (ref) {
            is DocumentTimelineTrackRef.SlideBuildTrack -> if (ref.isUnsequenced) {
                val phaseDelay = DocumentTimelineMutationSupport.phaseDelayForBuild(doc, ref)
                val buildDelay = DocumentTimelineMutationSupport.findBuildDelayMs(doc, ref)
                if (buildDelay > 0 && clamped < phaseDelay + buildDelay) {
                    val newBuildDelay = (clamped - phaseDelay).coerceAtLeast(0)
                    c.applyDocumentMutation("Move animation start", useActiveGesture) { d ->
                        val withBuild = DocumentTimelineMutationSupport.updateBuildTimingDoc(
                            doc = d,
                            slideId = ref.slideId,
                            nodeId = ref.nodeId,
                            buildIndex = ref.buildIndex,
                            delayMs = newBuildDelay,
                            durationMs = null,
                            curve = null,
                        )
                        DocumentTimelineMutationSupport.updateBeatSpec(withBuild, ref.slideId, ref.beatIndex) { beat ->
                            val prev = beat.stagger ?: Stagger()
                            val nextManual = LinkedHashMap(prev.manual).apply { put(ref.nodeId, 0) }
                            beat.copy(stagger = prev.copy(manual = nextManual))
                        }
                    }
                } else {
                    c.setBeatNodeManualDelay(
                        slideId = ref.slideId,
                        beatIndex = ref.beatIndex,
                        nodeId = ref.nodeId,
                        delayMs = (clamped - phaseDelay - buildDelay).coerceAtLeast(0),
                        useActiveGesture = useActiveGesture,
                    )
                }
            } else {
                val depEndMs = DocumentTimelineMutationSupport.dependencyEndMsForSequencedBuild(c.snapshot, ref)
                c.updateBuildTiming(
                    slideId = ref.slideId,
                    nodeId = ref.nodeId,
                    buildIndex = ref.buildIndex,
                    delayMs = (clamped - depEndMs).coerceAtLeast(0),
                    useActiveGesture = useActiveGesture,
                )
            }
            is DocumentTimelineTrackRef.TransitionTrackBar -> if (ref.trackPlan.kind == TrackKind.TransitionSlide) {
                c.applyDocumentMutation("Move transition delay", useActiveGesture) { d ->
                    DocumentTimelineMutationSupport.updateSlideTransition(d, c.activeThemeName, ref.fromSlideId) {
                        it.copy(delayMs = clamped)
                    }
                }
            } else {
                val baseDelay = DocumentTimelineMutationSupport.transitionTrackBaseDelay(doc, c.activeThemeName, ref)
                c.setTransitionNodeManualDelay(
                    fromSlideId = ref.fromSlideId,
                    nodeId = ref.nodeId,
                    delayMs = (clamped - baseDelay).coerceAtLeast(0),
                    useActiveGesture = useActiveGesture,
                )
            }
            is DocumentTimelineTrackRef.SpecimenTrackBar -> c.updateSpecimenTrack(
                slideId = ref.slideId,
                nodeId = ref.nodeId,
                trackName = ref.trackName,
                delayMs = clamped,
                useActiveGesture = useActiveGesture,
            )
            is DocumentTimelineTrackRef.LoopTrackBar -> false
        }
    }

    /**
     * [doc] with the build of [ref] resized to span [spanMs], as [resizeTrackBarDuration] writes it. A
     * text morph that no phase can bring closer to that length stays as it is.
     */
    fun resizeBuildDoc(
        doc: DeckDocument,
        themeName: String?,
        snapshot: DocumentTimelineSnapshot,
        ref: DocumentTimelineTrackRef.SlideBuildTrack,
        spanMs: Int,
    ): DeckDocument {
        val durationMs = if (ref.isTextMorph) {
            val plan = DocumentTimelineMutationSupport.planSlideTextMorphResize(doc, themeName, snapshot, ref, spanMs) ?: return doc
            if (plan.morphPhaseDurations.isNotEmpty()) return DocumentTimelineMutationSupport.applySlideTextMorphResizeDoc(doc, ref, plan)
            plan.fallbackDurationMs ?: return doc
        } else {
            buildDurationForSpan(doc, snapshot, ref, spanMs)
        }
        return DocumentTimelineMutationSupport.updateBuildTimingDoc(doc, ref.slideId, ref.nodeId, ref.buildIndex, null, durationMs, null)
    }

    /**
     * Resizes a track bar's right edge to [newDurationMs]. Like a move, each step of a drag is written
     * onto the document as the drag began, so it is planned from that document and its snapshot.
     */
    fun resizeTrackBarDuration(
        c: DocumentTimelineController,
        ref: DocumentTimelineTrackRef,
        newDurationMs: Int,
        useActiveGesture: Boolean,
    ): Boolean {
        val clamped = newDurationMs.coerceAtLeast(0)
        val inGesture = useActiveGesture && c.hasActiveGesture
        if (inGesture && clamped == c.editBasePlan(ref)?.durationMs) return c.restoreGestureStart()
        val doc = c.store.committedDocument
        val snapshot = c.editBaseSnapshot
        // A length no phase can reach leaves the bar as it was, not as an earlier step of the drag left it.
        fun refuse(): Boolean {
            if (inGesture) c.restoreGestureStart()
            return false
        }
        // The duration of a spring-timed bar would be stored without any effect. That of an object an
        // unmatched container carries would change the transition's phase for every other object.
        if (!ref.takesOwnLength(doc)) return refuse()
        return when (ref) {
            is DocumentTimelineTrackRef.SlideBuildTrack -> {
                if (ref.isTextMorph) {
                    val plan = DocumentTimelineMutationSupport.planSlideTextMorphResize(
                        doc = doc,
                        themeName = c.activeThemeName,
                        snapshot = snapshot,
                        ref = ref,
                        requestedSpanMs = clamped,
                    ) ?: return refuse()
                    when {
                        plan.morphPhaseDurations.isNotEmpty() -> c.applyDocumentMutation(
                            label = "Resize text morph duration",
                            useActiveGesture = useActiveGesture,
                        ) { d ->
                            DocumentTimelineMutationSupport.applySlideTextMorphResizeDoc(d, ref, plan)
                        }
                        plan.fallbackDurationMs != null -> c.updateBuildTiming(
                            slideId = ref.slideId,
                            nodeId = ref.nodeId,
                            buildIndex = ref.buildIndex,
                            durationMs = plan.fallbackDurationMs,
                            useActiveGesture = useActiveGesture,
                        )
                        else -> true
                    }
                } else {
                    val buildDurationMs = buildDurationForSpan(doc, snapshot, ref, clamped)
                    c.updateBuildTiming(
                        slideId = ref.slideId,
                        nodeId = ref.nodeId,
                        buildIndex = ref.buildIndex,
                        durationMs = buildDurationMs,
                        useActiveGesture = useActiveGesture,
                    )
                }
            }
            is DocumentTimelineTrackRef.SpecimenTrackBar -> c.updateSpecimenTrack(
                slideId = ref.slideId,
                nodeId = ref.nodeId,
                trackName = ref.trackName,
                durationMs = clamped,
                useActiveGesture = useActiveGesture,
            )
            is DocumentTimelineTrackRef.TransitionTrackBar -> {
                val phase = DocumentTimelineMutationSupport.phaseForTransitionKind(ref.trackPlan.kind)
                if (phase != null && ref.isTextMorph) {
                    val plan = DocumentTimelineMutationSupport.planTransitionTextMorphResize(
                        doc = doc,
                        themeName = c.activeThemeName,
                        snapshot = snapshot,
                        ref = ref,
                        requestedSpanMs = clamped,
                    ) ?: return refuse()
                    when {
                        plan.morphPhaseDurations.isNotEmpty() -> c.applyDocumentMutation(
                            label = "Resize transition text morph duration",
                            useActiveGesture = useActiveGesture,
                        ) { d ->
                            DocumentTimelineMutationSupport.applyTransitionTextMorphResizeDoc(d, c.activeThemeName, ref, plan)
                        }
                        // A moving text element's base is its own: resizing it never retimes the others.
                        plan.fallbackDurationMs != null && phase == SlotPhase.Move ->
                            MagicMoveElementEdits.setDuration(c, ref, plan.fallbackDurationMs, useActiveGesture)
                        // Write the planned base as it is: the inspector's 10 s cap on the
                        // transition field does not apply to a timeline resize.
                        plan.fallbackDurationMs != null && plan.baseIsTransitionDuration -> c.applyDocumentMutation(
                            label = "Resize transition text morph duration",
                            useActiveGesture = useActiveGesture,
                        ) { d ->
                            DocumentTimelineMutationSupport.updateSlideTransition(d, c.activeThemeName, ref.fromSlideId) {
                                it.copy(durationMs = plan.fallbackDurationMs)
                            }
                        }
                        plan.fallbackDurationMs != null -> c.updateTransitionPhaseTiming(
                            fromSlideId = ref.fromSlideId,
                            phase = phase,
                            durationMs = plan.fallbackDurationMs,
                            useActiveGesture = useActiveGesture,
                        )
                        else -> true
                    }
                } else if (phase == SlotPhase.Move) {
                    // Each travelling element owns its move duration (`transition.elements`).
                    MagicMoveElementEdits.setDuration(c, ref, clamped, useActiveGesture)
                } else if (ref.magicMoveUnmatchedElement(c.store.document) != null) {
                    // An unmatched element owns its exit or enter duration too (`magicMove` on its node).
                    MagicMoveUnmatchedEdits.setDuration(c, ref, clamped, useActiveGesture)
                } else if (phase != null) {
                    c.updateTransitionPhaseTiming(
                        fromSlideId = ref.fromSlideId,
                        phase = phase,
                        durationMs = clamped,
                        useActiveGesture = useActiveGesture,
                    )
                } else {
                    c.applyDocumentMutation("Resize transition duration", useActiveGesture) { d ->
                        DocumentTimelineMutationSupport.updateSlideTransition(d, c.activeThemeName, ref.fromSlideId) {
                            it.copy(durationMs = clamped)
                        }
                    }
                }
            }
            is DocumentTimelineTrackRef.LoopTrackBar -> c.setLoopPeriodMs(
                loopId = ref.loopId,
                periodMs = clamped.toLong().coerceAtLeast(100L),
                useActiveGesture = useActiveGesture,
            )
        }
    }

    /**
     * The duration that makes the bar of the non-morph build [ref] span [spanMs]. It adds to
     * [DocumentTimelineMutationSupport.buildDurationForTotalSpan] the builds whose piece starts
     * follow the duration: whole-text typing, and a chart or table delivered piece after piece.
     */
    fun buildDurationForSpan(
        doc: DeckDocument,
        snapshot: DocumentTimelineSnapshot,
        ref: DocumentTimelineTrackRef.SlideBuildTrack,
        spanMs: Int,
    ): Int {
        val planned = TimelineGroupBarEdit.plannedTrack(snapshot, ref) ?: ref.trackPlan
        // Typing fits its keystrokes into the duration, whatever the repeat count.
        if (TimelineGroupBarEdit.typesWholeText(doc, snapshot, ref)) return KeyboardTyping.durationForSpan(planned.pieces, spanMs)
        val slots = planned.pieces?.slots.orEmpty()
        if (slots.isEmpty() || !TimelineGroupBarEdit.chartPiecesSpacedByDuration(doc, ref)) {
            return DocumentTimelineMutationSupport.buildDurationForTotalSpan(snapshot, ref, spanMs)
        }
        // A piece starts after the pieces before it, or at its manual start; the last to end sets the span.
        // A build keeps its own delays, so no theme is needed.
        val manual = DocumentTimelineMutationSupport.currentFragmentManualDelays(doc, themeName = null, ref = ref)
        val pieceMs = slots.withIndex().minOf { (rank, slot) ->
            val before = if (slot.durationMs > 0) slot.startMs / slot.durationMs else rank
            manual[slot.address]?.let { spanMs - it } ?: (spanMs / (before + 1))
        }
        return pieceMs.coerceAtLeast(0) / (planned.repeat?.passes?.coerceAtLeast(1) ?: 1)
    }

    fun updateTrackCurve(
        c: DocumentTimelineController,
        ref: DocumentTimelineTrackRef,
        curve: Curve,
        useActiveGesture: Boolean,
    ): Boolean = when (ref) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> c.updateBuildTiming(
            slideId = ref.slideId,
            nodeId = ref.nodeId,
            buildIndex = ref.buildIndex,
            curve = curve,
            useActiveGesture = useActiveGesture,
        )
        is DocumentTimelineTrackRef.SpecimenTrackBar -> c.updateSpecimenTrack(
            slideId = ref.slideId,
            nodeId = ref.nodeId,
            trackName = ref.trackName,
            curve = curve,
            useActiveGesture = useActiveGesture,
        )
        is DocumentTimelineTrackRef.TransitionTrackBar -> {
            val phase = DocumentTimelineMutationSupport.phaseForTransitionKind(ref.trackPlan.kind)
            if (phase == SlotPhase.Move) {
                MagicMoveElementEdits.setCurve(c, ref, curve, useActiveGesture)
            } else if (ref.magicMoveUnmatchedElement(c.store.document) != null) {
                MagicMoveUnmatchedEdits.setCurve(c, ref, curve, useActiveGesture)
            } else if (phase != null) {
                c.updateTransitionPhaseTiming(
                    fromSlideId = ref.fromSlideId,
                    phase = phase,
                    curve = curve,
                    useActiveGesture = useActiveGesture,
                )
            } else {
                c.applyDocumentMutation("Update transition curve", useActiveGesture) { d ->
                    DocumentTimelineMutationSupport.updateSlideTransition(d, c.activeThemeName, ref.fromSlideId) {
                        // A spring settles in its own time, so it never keeps a duration of its own.
                        if (curve is Curve.Spring) it.copy(curve = curve, durationMs = null) else it.copy(curve = curve)
                    }
                }
            }
        }
        is DocumentTimelineTrackRef.LoopTrackBar -> false
    }

    /** The longest pause Studio sets in a loop of [periodMs]: it leaves 50 ms to move. A deck file can hold a longer one. */
    fun maxLoopPauseMs(periodMs: Long): Long = (periodMs - 50L).coerceAtLeast(0L)

    fun setLoopPeriodMs(c: DocumentTimelineController, loopId: String, periodMs: Long, useActiveGesture: Boolean): Boolean =
        c.applyDocumentMutation("Update loop period", useActiveGesture) { doc ->
            val safePeriod = periodMs.coerceAtLeast(100L)
            val updatedPeriods = LinkedHashMap(doc.loopPeriodsMs).apply { put(loopId, safePeriod) }
            val existingCfg = doc.loopConfigs[loopId]
            val existingPause = existingCfg?.pauseMs
            val updatedConfigs = if (existingCfg != null && existingPause != null && existingPause > maxLoopPauseMs(safePeriod)) {
                LinkedHashMap(doc.loopConfigs).apply {
                    put(loopId, existingCfg.copy(pauseMs = maxLoopPauseMs(safePeriod)))
                }
            } else {
                doc.loopConfigs
            }
            doc.copy(loopPeriodsMs = updatedPeriods, loopConfigs = updatedConfigs)
        }

    fun setLoopPauseMs(c: DocumentTimelineController, loopId: String, pauseMs: Long, useActiveGesture: Boolean): Boolean =
        c.applyDocumentMutation("Update loop pause", useActiveGesture) { doc ->
            val ref = c.snapshot.trackRefsByTrackId["doc:loop:$loopId"] as? DocumentTimelineTrackRef.LoopTrackBar
            val effectivePeriod = doc.loopPeriodsMs[loopId] ?: ref?.defaultPeriodMs ?: 1_000L
            val clampedPause = pauseMs.coerceIn(0L, maxLoopPauseMs(effectivePeriod))
            val prev = doc.loopConfigs[loopId] ?: LoopConfigSpec()
            val next = prev.copy(pauseMs = clampedPause)
            doc.copy(loopConfigs = LinkedHashMap(doc.loopConfigs).apply { put(loopId, next) })
        }

    fun setLoopIterations(c: DocumentTimelineController, loopId: String, iterations: Int?, useActiveGesture: Boolean): Boolean =
        c.applyDocumentMutation("Update loop repeat", useActiveGesture) { doc ->
            val ref = c.snapshot.trackRefsByTrackId["doc:loop:$loopId"] as? DocumentTimelineTrackRef.LoopTrackBar
            val defaultIterations = ref?.defaultIterations
            val stored = when {
                iterations == null || iterations == LoopConfigSpec.INFINITE_ITERATIONS ->
                    if (defaultIterations != null) LoopConfigSpec.INFINITE_ITERATIONS else null
                else -> iterations.coerceIn(1, 99)
            }
            val prev = doc.loopConfigs[loopId] ?: LoopConfigSpec()
            val next = prev.copy(iterations = stored)
            val updated = LinkedHashMap(doc.loopConfigs)
            if (next.isDefault) {
                updated.remove(loopId)
            } else {
                updated[loopId] = next
            }
            doc.copy(loopConfigs = updated)
        }

    fun resetLoopConfig(c: DocumentTimelineController, loopId: String): Boolean =
        c.applyDocumentMutation("Reset loop settings", useActiveGesture = false) { doc ->
            if (loopId !in doc.loopPeriodsMs && loopId !in doc.loopConfigs) return@applyDocumentMutation doc
            doc.copy(
                loopPeriodsMs = LinkedHashMap(doc.loopPeriodsMs).apply { remove(loopId) },
                loopConfigs = LinkedHashMap(doc.loopConfigs).apply { remove(loopId) },
            )
        }
}
