package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.StaggerOrder
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.timeline.DocumentTimelineMutationSupport.pruneIfDefault

internal fun DocumentTimelineController.updateBeatStaggerImpl(
    slideId: String,
    beatIndex: Int,
    ms: Int?,
    order: StaggerOrder?,
    reverse: Boolean?,
    useActiveGesture: Boolean,
): Boolean = applyDocumentMutation("Update Build Step stagger", useActiveGesture) { doc ->
    DocumentTimelineMutationSupport.updateBeatSpec(doc, slideId, beatIndex) { beat ->
        val prev = beat.stagger ?: Stagger()
        beat.copy(
            stagger = prev.copy(
                ms = (ms ?: prev.ms).coerceAtLeast(0),
                // A total spread overrides `ms`, so a typed `ms` replaces it.
                totalMs = if (ms == null) prev.totalMs else null,
                order = order ?: prev.order,
                reverse = reverse ?: prev.reverse,
            ),
        )
    }
}

internal fun DocumentTimelineController.updateBeatPhaseTimingImpl(
    slideId: String,
    beatIndex: Int,
    phase: SlotPhase,
    delayMs: Int?,
    durationMs: Int?,
    curve: Curve?,
    keepExistingDelay: Boolean,
    keepExistingDuration: Boolean,
    keepExistingCurve: Boolean,
    useActiveGesture: Boolean,
): Boolean = applyDocumentMutation("Update Build Step ${phase.name.lowercase()} phase", useActiveGesture) { doc ->
    val clearsDuration = curve is Curve.Spring && !SpringDurations.stepPhaseIsRead(doc, snapshot, slideId, beatIndex, phase)
    val timed = DocumentTimelineMutationSupport.updateOwnTimingOfPhase(doc, snapshot, slideId, beatIndex, phase, durationMs, curve)
    DocumentTimelineMutationSupport.updateBeatSpec(timed, slideId, beatIndex) { beat ->
        beat.copy(
            phases = DocumentTimelineMutationSupport.updatePhases(
                phases = beat.phases,
                phase = phase,
                delayMs = delayMs,
                durationMs = durationMs,
                curve = curve,
                keepExistingDelay = keepExistingDelay,
                keepExistingDuration = keepExistingDuration && !clearsDuration,
                keepExistingCurve = keepExistingCurve,
            ),
        )
    }
}

internal fun DocumentTimelineController.setBeatNodeManualDelayImpl(
    slideId: String,
    beatIndex: Int,
    nodeId: String,
    delayMs: Int,
    useActiveGesture: Boolean,
): Boolean = applyDocumentMutation("Set manual stagger", useActiveGesture) { doc ->
    DocumentTimelineMutationSupport.updateBeatSpec(doc, slideId, beatIndex) { beat ->
        val prev = beat.stagger ?: Stagger()
        val nextManual = LinkedHashMap(prev.manual)
        nextManual[nodeId] = delayMs.coerceAtLeast(0)
        beat.copy(stagger = prev.copy(manual = nextManual))
    }
}

internal fun DocumentTimelineController.resetBeatNodeManualDelayImpl(
    slideId: String,
    beatIndex: Int,
    nodeId: String,
): Boolean = applyDocumentMutation("Reset manual stagger", useActiveGesture = false) { doc ->
    DocumentTimelineMutationSupport.updateBeatSpec(doc, slideId, beatIndex) { beat ->
        val prev = beat.stagger ?: return@updateBeatSpec beat
        if (nodeId !in prev.manual) return@updateBeatSpec beat
        val nextManual = LinkedHashMap(prev.manual).apply { remove(nodeId) }
        beat.copy(stagger = prev.copy(manual = nextManual).pruneIfDefault())
    }
}

internal fun DocumentTimelineController.updateTransitionTypeImpl(
    fromSlideId: String,
    type: TransitionType,
): Boolean = applyDocumentMutation("Change transition type", useActiveGesture = false) { doc ->
    DocumentTimelineMutationSupport.updateSlideTransition(doc, activeThemeName, fromSlideId) { tr ->
        ZoomNavigationEdits.withType(doc, fromSlideId, tr, type)
    }
}

internal fun DocumentTimelineController.updateTransitionDirectionImpl(
    fromSlideId: String,
    direction: String?,
): Boolean = applyDocumentMutation("Change transition direction", useActiveGesture = false) { doc ->
    DocumentTimelineMutationSupport.updateSlideTransition(doc, activeThemeName, fromSlideId) { tr ->
        ZoomNavigationEdits.withDirection(doc, fromSlideId, tr, direction)
    }
}

/** The longest transition the Duration field sets. A bar drag can set a longer one. */
internal const val MAX_TRANSITION_FIELD_MS: Int = 10_000

internal fun DocumentTimelineController.updateTransitionDurationImpl(
    fromSlideId: String,
    durationMs: Int,
    useActiveGesture: Boolean,
): Boolean = applyDocumentMutation("Update transition duration", useActiveGesture) { doc ->
    DocumentTimelineMutationSupport.updateSlideTransition(doc, activeThemeName, fromSlideId) { tr ->
        tr.copy(durationMs = durationMs.coerceIn(0, MAX_TRANSITION_FIELD_MS))
    }
}

internal fun DocumentTimelineController.updateTransitionStaggerImpl(
    fromSlideId: String,
    ms: Int?,
    order: StaggerOrder?,
    reverse: Boolean?,
    useActiveGesture: Boolean,
): Boolean = applyDocumentMutation("Update transition stagger", useActiveGesture) { doc ->
    DocumentTimelineMutationSupport.updateSlideTransition(doc, activeThemeName, fromSlideId) { tr ->
        val prev = tr.stagger ?: Stagger()
        tr.copy(
            stagger = prev.copy(
                ms = (ms ?: prev.ms).coerceAtLeast(0),
                // A total spread overrides `ms`, so a typed `ms` replaces it.
                totalMs = if (ms == null) prev.totalMs else null,
                order = order ?: prev.order,
                reverse = reverse ?: prev.reverse,
            ),
        )
    }
}

internal fun DocumentTimelineController.updateTransitionPhaseTimingImpl(
    fromSlideId: String,
    phase: SlotPhase,
    delayMs: Int?,
    durationMs: Int?,
    curve: Curve?,
    keepExistingDelay: Boolean,
    keepExistingDuration: Boolean,
    keepExistingCurve: Boolean,
    useActiveGesture: Boolean,
): Boolean = applyDocumentMutation("Update transition ${phase.name.lowercase()} phase", useActiveGesture) { doc ->
    DocumentTimelineMutationSupport.updateSlideTransition(doc, activeThemeName, fromSlideId) { tr ->
        val clearsDuration = curve is Curve.Spring && !SpringDurations.transitionPhaseIsRead(doc, snapshot, tr, fromSlideId, phase)
        tr.copy(
            phases = DocumentTimelineMutationSupport.updatePhases(
                phases = tr.phases,
                phase = phase,
                delayMs = delayMs,
                durationMs = durationMs,
                curve = curve,
                keepExistingDelay = keepExistingDelay,
                keepExistingDuration = keepExistingDuration && !clearsDuration,
                keepExistingCurve = keepExistingCurve,
            ),
        )
    }
}

internal fun DocumentTimelineController.setTransitionNodeManualDelayImpl(
    fromSlideId: String,
    nodeId: String,
    delayMs: Int,
    useActiveGesture: Boolean,
): Boolean = applyDocumentMutation("Set transition manual stagger", useActiveGesture) { doc ->
    DocumentTimelineMutationSupport.updateSlideTransition(doc, activeThemeName, fromSlideId) { tr ->
        val prev = tr.stagger ?: Stagger()
        val nextManual = LinkedHashMap(prev.manual)
        nextManual[nodeId] = delayMs.coerceAtLeast(0)
        tr.copy(stagger = prev.copy(manual = nextManual))
    }
}

internal fun DocumentTimelineController.resetTransitionNodeManualDelayImpl(
    fromSlideId: String,
    nodeId: String,
): Boolean = applyDocumentMutation("Reset transition manual stagger", useActiveGesture = false) { doc ->
    DocumentTimelineMutationSupport.updateSlideTransition(doc, activeThemeName, fromSlideId) { tr ->
        val prev = tr.stagger ?: return@updateSlideTransition tr
        if (nodeId !in prev.manual) return@updateSlideTransition tr
        val nextManual = LinkedHashMap(prev.manual).apply { remove(nodeId) }
        tr.copy(stagger = prev.copy(manual = nextManual).pruneIfDefault())
    }
}

internal fun DocumentTimelineController.setFragmentManualDelayImpl(
    ref: DocumentTimelineTrackRef,
    fragmentAddress: String,
    delayMs: Int,
    useActiveGesture: Boolean,
): Boolean {
    val clamped = delayMs.coerceAtLeast(0)
    return mutateTextTrackStaggerImpl(
        ref = ref,
        // The fragment address is a document key, not author vocabulary (#180).
        label = "Set fragment delay",
        useActiveGesture = useActiveGesture,
    ) { prev ->
        val nextManual = LinkedHashMap(DocumentTimelineMutationSupport.withCurrentKey(prev.manual, ref, fragmentAddress))
        nextManual[fragmentAddress] = clamped
        prev.copy(manual = nextManual)
    }
}

internal fun DocumentTimelineController.resetFragmentManualDelayImpl(
    ref: DocumentTimelineTrackRef,
    fragmentAddress: String,
): Boolean = mutateTextTrackStaggerImpl(
    ref = ref,
    label = "Reset fragment delay",
    useActiveGesture = false,
) { prev ->
    val manual = DocumentTimelineMutationSupport.withCurrentKey(prev.manual, ref, fragmentAddress)
    if (fragmentAddress !in manual) return@mutateTextTrackStaggerImpl prev
    val nextManual = LinkedHashMap(manual).apply { remove(fragmentAddress) }
    prev.copy(manual = nextManual).pruneIfDefault()
}

/** Removes every hand-set piece delay of [ref] in one undo step; its stagger rule stays. */
internal fun DocumentTimelineController.resetAllFragmentManualDelays(ref: DocumentTimelineTrackRef): Boolean =
    mutateTextTrackStaggerImpl(ref, label = "Reset fragment delays", useActiveGesture = false) { prev ->
        prev.copy(manual = emptyMap()).pruneIfDefault()
    }

internal fun DocumentTimelineController.updateTextMorphStaggerImpl(
    ref: DocumentTimelineTrackRef,
    ms: Int?,
    order: StaggerOrder?,
    reverse: Boolean?,
    useActiveGesture: Boolean,
): Boolean = mutateTextTrackStaggerImpl(
    ref = ref,
    label = "Update text fragment stagger",
    useActiveGesture = useActiveGesture,
) { prev ->
    prev.copy(
        ms = (ms ?: prev.ms).coerceAtLeast(0),
        // A total spread overrides `ms`, so a typed `ms` replaces it.
        totalMs = if (ms == null) prev.totalMs else null,
        order = order ?: prev.order,
        reverse = reverse ?: prev.reverse,
    )
}

internal fun DocumentTimelineController.updateTextMorphPhaseTimingImpl(
    ref: DocumentTimelineTrackRef,
    phase: SlotPhase,
    delayMs: Int?,
    durationMs: Int?,
    curve: Curve?,
    useActiveGesture: Boolean,
): Boolean {
    val isMorph = when (ref) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> ref.isTextMorph
        is DocumentTimelineTrackRef.TransitionTrackBar -> ref.isTextMorph
        else -> false
    }
    if (!isMorph) return false
    val label = if (ref is DocumentTimelineTrackRef.TransitionTrackBar) {
        "Update transition text morph ${phase.name.lowercase()} phase"
    } else {
        "Update text morph ${phase.name.lowercase()} phase"
    }
    return applyDocumentMutation(label, useActiveGesture) { doc ->
        DocumentTimelineMutationSupport.updateTextMorphPhaseTimingDoc(
            doc, activeThemeName, ref, phase, delayMs, durationMs, curve,
        )
    }
}

private fun DocumentTimelineController.mutateTextTrackStaggerImpl(
    ref: DocumentTimelineTrackRef,
    label: String,
    useActiveGesture: Boolean,
    transform: (Stagger) -> Stagger?,
): Boolean {
    if (ref !is DocumentTimelineTrackRef.SlideBuildTrack &&
        ref !is DocumentTimelineTrackRef.TransitionTrackBar
    ) {
        return false
    }
    return applyDocumentMutation(label, useActiveGesture) { doc ->
        DocumentTimelineMutationSupport.mutateTextTrackStaggerDoc(doc, activeThemeName, ref, transform)
    }
}

/** Whether [slideId] can take another Build Step: the deck is writable, and it is not a return slide, which always has one. */
fun DocumentTimelineController.canAddBuildStep(slideId: String): Boolean =
    !store.isReadOnly && store.document.slides.any { it.id == slideId && it.reprise == null }

internal fun DocumentTimelineController.insertBeatImpl(slideId: String, atBeat: Int): Boolean {
    if (!canAddBuildStep(slideId)) return false
    onBeforeBuildStepEdit?.invoke()
    val ok = applyDocumentMutation("Add Build Step", useActiveGesture = false) { doc ->
        DeckStructureEdits.insertBeat(doc, slideId, atBeat, specimens)
    }
    if (ok) {
        store.document.slides.firstOrNull { it.id == slideId }?.let { s ->
            selectBeatHeader(slideId, atBeat.coerceIn(0, s.beats.lastIndex.coerceAtLeast(0)))
        }
    }
    return ok
}

internal fun DocumentTimelineController.deleteBeatImpl(slideId: String, beatIndex: Int): Boolean {
    val slide = store.document.slides.firstOrNull { it.id == slideId } ?: return false
    if (beatIndex !in 1..slide.beats.lastIndex) return false
    onBeforeBuildStepEdit?.invoke()
    val selected = (selection as? DocumentTimelineSelection.BeatHeader)?.takeIf { it.slideId == slideId }?.beatIndex
    val ok = applyDocumentMutation("Delete Build Step", useActiveGesture = false) { doc ->
        DeckStructureEdits.deleteBeat(doc, slideId, beatIndex, specimens)
    }
    if (ok && selected != null) {
        // The steps after the deleted one move down, and the last step has no next one to take its place.
        val last = store.document.slides.firstOrNull { it.id == slideId }?.beats?.lastIndex ?: 0
        val next = (if (selected > beatIndex) selected - 1 else selected).coerceIn(0, last.coerceAtLeast(0))
        if (selection != DocumentTimelineSelection.BeatHeader(slideId, next)) selectBeatHeader(slideId, next)
    }
    return ok
}

/**
 * Saves text typed for an animation while its index is still right, before an edit that moves the
 * animations of [nodeId]. A field keeps its focus, and so its unsaved text, when the author clicks in
 * another window. Returns the index of the animation at [buildIndex] now: the saved text can be a
 * property, which can add a Change. `null` when the animation is gone or cannot be told apart, so that
 * the edit does not change another one.
 */
internal fun DocumentTimelineController.saveTypingBeforeBuildEdit(slideId: String, nodeId: String, buildIndex: Int): Int? =
    saveTypingBeforeBuildEdits(listOf(BuildPlace(slideId, nodeId, buildIndex))).single()?.index

/** The animation at [index] in the list of the element [nodeId]. */
internal data class BuildPlace(val slideId: String, val nodeId: String, val index: Int)

/** [saveTypingBeforeBuildEdit] for several animations: where each of [places] is now. */
internal fun DocumentTimelineController.saveTypingBeforeBuildEdits(places: List<BuildPlace>): List<BuildPlace?> {
    fun buildsNow() = places.map { DocumentTimelineMutationSupport.findNodeOnSlide(store.document, it.slideId, it.nodeId)?.builds.orEmpty() }
    val before = buildsNow()
    onBeforeBuildStepEdit?.invoke()
    val after = buildsNow()
    return places.mapIndexed { i, place ->
        if (before[i].size == after[i].size) return@mapIndexed place
        indexAfterPropertyEdit(before[i], after[i], place.index)?.let { place.copy(index = it) }
    }
}

/**
 * Saves text typed elsewhere before a pointer drag on a bar of [trackId]: the store refuses that text
 * while a gesture is open. The text can be a timing of the bar, so the drag reads the timings it starts
 * from after this call. A track id holds the index of its animation. So `false`, for a drag that must
 * not start, when the saved text moved that index, for the bar or for another selected one.
 */
internal fun DocumentTimelineController.saveTypingBeforeBarDrag(trackId: String): Boolean {
    val ids = if (hasMultiRowSelection) (selectedTrackIds + trackId).distinct() else listOf(trackId)
    val places = ids.mapNotNull { id ->
        (snapshot.trackRefsByTrackId[id] as? DocumentTimelineTrackRef.SlideBuildTrack)?.let { BuildPlace(it.slideId, it.nodeId, it.buildIndex) }
    }
    val unmoved = saveTypingBeforeBuildEdits(places) == places
    refreshSnapshot()
    return unmoved
}

/**
 * The index in [after] of the build at [index] in [before], when a property edit added or removed Changes.
 * Such an edit can also rewrite a later Change, for example the end of its motion path, but it keeps the
 * order. So a build that has no match is the one of its kind and step between its matched neighbours. That is
 * certain only when there was one of them before, and there is one now.
 */
private fun indexAfterPropertyEdit(before: List<Build>, after: List<Build>, index: Int): Int? {
    val matches = matchBuilds(before, after)
    val match = matches.getOrNull(index) ?: return null
    if (match >= 0) return match
    val previous = (index - 1 downTo 0).firstOrNull { matches[it] >= 0 }
    val next = (index + 1..before.lastIndex).firstOrNull { matches[it] >= 0 }
    val build = before[index]
    fun Build.isAlike() = this::class == build::class && beat == build.beat
    if (((previous ?: -1) + 1 until (next ?: before.size)).count { before[it].isAlike() } != 1) return null
    val from = previous?.let { matches[it] } ?: -1
    val to = next?.let { matches[it] } ?: after.size
    return (from + 1 until to).singleOrNull { after[it].isAlike() }
}

/**
 * Deletes an animation. When it was the selected one, or nothing was selected, another animation of its
 * element is selected. Any other selection stays: the rows and the menus can delete an animation that
 * is not the one the author edits.
 */
internal fun DocumentTimelineController.deleteBuildImpl(slideId: String, nodeId: String, buildIndex: Int): Boolean {
    val selected = selectedTrackRef() as? DocumentTimelineTrackRef.SlideBuildTrack
    val deletesSelected =
        selected != null && selected.slideId == slideId && selected.nodeId == nodeId && selected.buildIndex == buildIndex
    val index = saveTypingBeforeBuildEdit(slideId, nodeId, buildIndex) ?: return false
    val ok = applyDocumentMutation("Delete animation", useActiveGesture = false) { doc ->
        DeckStructureEdits.deleteBuild(doc, slideId, nodeId, index)
    }
    if (ok && (deletesSelected || selection == DocumentTimelineSelection.None)) {
        val remaining = DocumentTimelineSelectionSupport
            .elementOwnTrackRefsForNode(snapshot, slideId, nodeId, currentPresentedBeatIndex)
            .firstOrNull()
        if (remaining != null) {
            selectTrack(remaining.first, picked = false)
        } else if (selection is DocumentTimelineSelection.Track) {
            clearTrackSelectionForBuildDelete()
        }
    }
    return ok
}

/**
 * Adds [build] to the element [nodeId] and selects it. Returns its index in the element's builds, which
 * is not the last one when the element animates on a later build step. `null` when nothing was added.
 */
internal fun DocumentTimelineController.addBuildImpl(
    slideId: String,
    nodeId: String,
    build: Build,
    insertBeatIfNeeded: Boolean,
): Int? {
    onBeforeBuildStepEdit?.invoke()
    var insertedIndex = -1
    val ok = applyDocumentMutation("Add animation", useActiveGesture = false) { doc ->
        var prepared = doc
        if (insertBeatIfNeeded) {
            val slide = prepared.slides.firstOrNull { it.id == slideId }
            if (slide != null) {
                while (build.beat >= prepared.slides.first { it.id == slideId }.beats.size) {
                    val nextBeat = prepared.slides.first { it.id == slideId }.beats.size
                    prepared = DeckStructureEdits.insertBeat(prepared, slideId, nextBeat, specimens)
                }
            }
        }
        val (updated, idx) = DeckStructureEdits.addBuildWithIndex(prepared, slideId, nodeId, build)
        insertedIndex = idx
        updated
    }
    if (!ok || insertedIndex < 0) return null
    selectSlideBuildTrackImpl(slideId, nodeId, insertedIndex, seekToBeatIfNeeded = build.beat)
    return insertedIndex
}

internal fun DocumentTimelineController.moveBuildImpl(
    slideId: String,
    nodeId: String,
    fromIndex: Int,
    toIndex: Int,
): Boolean {
    // Each on its own: the saved text can add a Change between the two.
    val places = saveTypingBeforeBuildEdits(listOf(fromIndex, toIndex).map { BuildPlace(slideId, nodeId, it) })
    val from = places[0]?.index ?: return false
    val to = places[1]?.index ?: return false
    val ok = applyDocumentMutation("Reorder animation", useActiveGesture = false) { doc ->
        DeckStructureEdits.moveBuild(doc, slideId, nodeId, from, to)
    }
    if (ok) selectSlideBuildTrackImpl(slideId, nodeId, to)
    return ok
}

/**
 * The index in [builds] of the build that plays just before the one at [index] on its step, or just after it
 * with [down]. `null` when there is none. Builds of other steps can be between the two: a property edit
 * adds its Change behind an Exit of a later step.
 */
internal fun neighbourOnStep(builds: List<Build>, index: Int, down: Boolean): Int? {
    val beat = builds.getOrNull(index)?.beat ?: return null
    val candidates = if (down) index + 1..builds.lastIndex else index - 1 downTo 0
    return candidates.firstOrNull { builds[it].beat == beat }
}

/**
 * Moves an animation one place up on its step, or [down], and selects it. It changes places with its
 * [neighbourOnStep]. A build of another step between the two keeps its place in the playback of its own
 * step: a `perBeat` build plays on later steps too, so it does not pass that build when the other one can.
 */
internal fun DocumentTimelineController.moveBuildOnStep(slideId: String, nodeId: String, buildIndex: Int, down: Boolean): Boolean {
    fun builds() = DocumentTimelineMutationSupport.findNodeOnSlide(store.document, slideId, nodeId)?.builds.orEmpty()
    val neighbour = neighbourOnStep(builds(), buildIndex, down) ?: return false
    // Each on its own: the saved text can add a Change between the two.
    val places = saveTypingBeforeBuildEdits(listOf(buildIndex, neighbour).map { BuildPlace(slideId, nodeId, it) })
    val picked = places[0]?.index ?: return false
    val other = places[1]?.index ?: return false
    val first = minOf(picked, other)
    val second = maxOf(picked, other)
    val now = builds()
    fun playsOnLaterSteps(index: Int) = (now.getOrNull(index) as? Build.Enter)?.perBeat == true
    val secondMoves = !playsOnLaterSteps(second) || playsOnLaterSteps(first)
    val ok = applyDocumentMutation("Reorder animation", useActiveGesture = false) { doc ->
        if (secondMoves) {
            DeckStructureEdits.moveBuild(doc, slideId, nodeId, second, first)
        } else {
            DeckStructureEdits.moveBuild(doc, slideId, nodeId, first, second)
        }
    }
    val landed = when {
        secondMoves -> if (down) first + 1 else first
        else -> if (down) second else second - 1
    }
    if (ok) selectSlideBuildTrackImpl(slideId, nodeId, landed)
    return ok
}

internal fun DocumentTimelineController.duplicateBuildImpl(
    slideId: String,
    nodeId: String,
    buildIndex: Int,
    targetBeat: Int?,
): Boolean {
    val index = saveTypingBeforeBuildEdit(slideId, nodeId, buildIndex) ?: return false
    var duplicatedIndex = -1
    val ok = applyDocumentMutation("Duplicate animation", useActiveGesture = false) { doc ->
        val (updated, idx) = DeckStructureEdits.duplicateBuildWithIndex(doc, slideId, nodeId, index, targetBeat)
        duplicatedIndex = idx
        updated
    }
    if (ok && duplicatedIndex >= 0) {
        selectSlideBuildTrackImpl(slideId, nodeId, duplicatedIndex, seekToBeatIfNeeded = targetBeat)
    }
    return ok
}

private fun DocumentTimelineController.selectSlideBuildTrackImpl(
    slideId: String,
    nodeId: String,
    buildIndex: Int,
    seekToBeatIfNeeded: Int? = null,
) {
    highlightedNodeId = nodeId
    val newRef = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .firstOrNull { it.slideId == slideId && it.nodeId == nodeId && it.buildIndex == buildIndex }
    if (newRef != null) {
        val blockId = snapshot.snapshot.tracks.firstOrNull { it.trackId == newRef.trackId }?.blocks?.firstOrNull()?.id
        selectTrack(newRef.trackId, blockId, picked = false)
        if (seekToBeatIfNeeded != null && onPlayheadChanged != null &&
            (currentPresentedSlideId != slideId || currentPresentedBeatIndex != seekToBeatIfNeeded)
        ) {
            snapshot.beatHeader(slideId, seekToBeatIfNeeded)?.let { seekToMs(it.startMs) }
        }
    }
}
