package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SnapshotMutationPolicy
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.canDuplicateOnStep

/*
 * What the Animate inspector shows, worked out from the controller in derived states. Each value
 * here leaves out the times a bar drag changes, so a drag recomposes no section; see
 * AnimateInspectorStability.desktop.kt.
 */

/** What the Animate tab shows for the current selection. */
@Immutable
internal sealed interface AnimateInspectorTarget {
    /** Several timeline rows. */
    data class Tracks(val refs: List<DocumentTimelineTrackRef>) : AnimateInspectorTarget

    /** Several elements selected on stage. */
    data class Elements(val nodeIds: List<String>) : AnimateInspectorTarget

    /** One element's animations, with [activeTrackRef] as the selected one when there is one. */
    data class Element(
        val slideId: String,
        val nodeId: String,
        val activeTrackRef: DocumentTimelineTrackRef?,
        val site: AnimateInspectorSite,
    ) : AnimateInspectorTarget

    /** One track without an element of its own on a slide (a transition track, or a track that names no node). */
    data class Track(val ref: DocumentTimelineTrackRef, val dropsAddRequest: Boolean, val site: AnimateInspectorSite) : AnimateInspectorTarget

    /** A loop, with the animations of its element. */
    data class Loop(val ref: DocumentTimelineTrackRef.LoopTrackBar, val site: AnimateInspectorSite) : AnimateInspectorTarget

    /** A build step or a transition header. */
    data class Header(val selection: DocumentTimelineSelection) : AnimateInspectorTarget

    /** The slide's animations, when nothing is selected. */
    data object Overview : AnimateInspectorTarget

    /** A selection whose track no longer exists. */
    data object Nothing : AnimateInspectorTarget
}

/**
 * Which selection led to an [AnimateInspectorTarget]. The Animate tab keys its content by it, so a
 * change of selection kind disposes the sections and their state (an open popup, a running font
 * download) even when the same element stays in the pane, as separate call sites did before.
 */
internal enum class AnimateInspectorSite { StageNode, StageHighlight, SelectedTrack, SelectedSpecimen, SelectedLoop, SelectedLoopTrack }

/** Treats two targets as the same while only the times of the selected builds or transition bars differ. */
internal object AnimateInspectorTargetPolicy : SnapshotMutationPolicy<AnimateInspectorTarget> {
    override fun equivalent(a: AnimateInspectorTarget, b: AnimateInspectorTarget): Boolean = when {
        a == b -> true
        a is AnimateInspectorTarget.Element && b is AnimateInspectorTarget.Element ->
            a.copy(activeTrackRef = b.activeTrackRef) == b && sameIgnoringBuildTimes(a.activeTrackRef, b.activeTrackRef)
        a is AnimateInspectorTarget.Track && b is AnimateInspectorTarget.Track ->
            a.copy(ref = b.ref) == b && sameIgnoringBuildTimes(a.ref, b.ref)
        // A drag on several selected bars moves all of them, and often the later builds too.
        a is AnimateInspectorTarget.Tracks && b is AnimateInspectorTarget.Tracks -> sameIgnoringBuildTimes(a.refs, b.refs)
        else -> false
    }
}

/** What the Animate tab shows now. It reads the selection, the stage selection and the plan. */
internal fun animateInspectorTarget(controller: DocumentTimelineController): AnimateInspectorTarget {
    // Several timeline rows win over several stage elements: the rows are the more specific choice,
    // and selecting them also selects their elements on stage.
    if (controller.hasMultiRowSelection) {
        val refs = controller.selectedTrackRefs()
        if (refs.size > 1) return AnimateInspectorTarget.Tracks(refs)
    }
    multiElementSelection(controller)?.let { return AnimateInspectorTarget.Elements(it) }
    return when (val sel = controller.selection) {
        DocumentTimelineSelection.None -> {
            // A node selected on stage with no specific track: that node's own animations (never a transition track).
            val nodeRef = stageNodeTrackRef(controller)
            val highlightedId = controller.highlightedNodeId
            val slideId = controller.currentPresentedSlideId
            when {
                nodeRef != null -> {
                    val refSlideId = (nodeRef as? DocumentTimelineTrackRef.SlideBuildTrack)?.slideId
                        ?: (nodeRef as? DocumentTimelineTrackRef.SpecimenTrackBar)?.slideId
                        ?: slideId
                    val refNodeId = nodeRef.referencedNodeId()
                    if (refSlideId != null && refNodeId != null) {
                        AnimateInspectorTarget.Element(refSlideId, refNodeId, nodeRef, AnimateInspectorSite.StageNode)
                    } else {
                        AnimateInspectorTarget.Track(nodeRef, dropsAddRequest = false, AnimateInspectorSite.StageNode)
                    }
                }
                highlightedId != null && slideId != null ->
                    AnimateInspectorTarget.Element(slideId, highlightedId, null, AnimateInspectorSite.StageHighlight)
                else -> AnimateInspectorTarget.Overview
            }
        }
        is DocumentTimelineSelection.BeatHeader,
        is DocumentTimelineSelection.TransitionHeader,
        -> AnimateInspectorTarget.Header(sel)
        is DocumentTimelineSelection.Loop -> {
            (controller.snapshot.trackRefsByTrackId["doc:loop:${sel.loopId}"] as? DocumentTimelineTrackRef.LoopTrackBar)
                ?.let { AnimateInspectorTarget.Loop(it, AnimateInspectorSite.SelectedLoop) }
                ?: AnimateInspectorTarget.Nothing
        }
        is DocumentTimelineSelection.Track -> when (val ref = controller.snapshot.trackRefsByTrackId[sel.trackId]) {
            null -> AnimateInspectorTarget.Nothing
            is DocumentTimelineTrackRef.SlideBuildTrack ->
                AnimateInspectorTarget.Element(ref.slideId, ref.nodeId, ref, AnimateInspectorSite.SelectedTrack)
            is DocumentTimelineTrackRef.SpecimenTrackBar ->
                AnimateInspectorTarget.Element(ref.slideId, ref.nodeId, ref, AnimateInspectorSite.SelectedSpecimen)
            is DocumentTimelineTrackRef.TransitionTrackBar ->
                AnimateInspectorTarget.Track(ref, dropsAddRequest = true, AnimateInspectorSite.SelectedTrack)
            is DocumentTimelineTrackRef.LoopTrackBar -> AnimateInspectorTarget.Loop(ref, AnimateInspectorSite.SelectedLoopTrack)
        }
    }
}

/** The selection header's title and caption for an element. */
@Immutable
internal data class AnimateHeaderFacts(val title: String, val caption: String?)

internal fun animateHeaderFacts(controller: DocumentTimelineController, slideId: String, nodeId: String): AnimateHeaderFacts =
    AnimateHeaderFacts(stageNodeName(controller, slideId, nodeId), stageNodeSubtitle(controller, slideId, nodeId))

/** One row of the Animations list: its label, its track and the actions it allows. */
@Immutable
internal data class AnimationRowFacts(
    val label: String,
    val trackId: String?,
    val autoReverse: Boolean,
    val canMoveUp: Boolean,
    val canMoveDown: Boolean,
    val canDuplicate: Boolean,
)

/** The link under an element's animations to the transition it also moves in. */
@Immutable
internal data class TransitionLinkFacts(val text: String, val fromSlideId: String, val toSlideId: String)

/** What the Animations section shows for one element. */
@Immutable
internal data class ElementAnimationsFacts(
    val hasNode: Boolean,
    val nodeKind: NodeKind?,
    val beatCount: Int,
    val hasText: Boolean,
    val rows: List<AnimationRowFacts>,
    val transitionLink: TransitionLinkFacts?,
)

internal fun elementAnimationsFacts(controller: DocumentTimelineController, slideId: String, nodeId: String): ElementAnimationsFacts {
    val doc = controller.store.document
    val slide = doc.slides.firstOrNull { it.id == slideId }
    val node = DocumentTimelineMutationSupport.findNodeOnSlide(doc, slideId, nodeId)
    val builds = node?.builds.orEmpty()
    val tracks = HashMap<Int, DocumentTimelineTrackRef.SlideBuildTrack>()
    for (ref in controller.snapshot.trackRefsByTrackId.values) {
        if (ref is DocumentTimelineTrackRef.SlideBuildTrack && ref.slideId == slideId && ref.nodeId == nodeId) {
            tracks.putIfAbsent(ref.buildIndex, ref)
        }
    }
    val rows = builds.mapIndexed { idx, build ->
        val track = tracks[idx]
        AnimationRowFacts(
            label = animationRowLabel(builds, idx, track?.trackPlan?.durationMs),
            trackId = track?.trackId,
            autoReverse = (build as? Build.Emphasis)?.autoReverse == true,
            canMoveUp = neighbourOnStep(builds, idx, down = false) != null,
            canMoveDown = neighbourOnStep(builds, idx, down = true) != null,
            canDuplicate = build.canDuplicateOnStep,
        )
    }
    val outgoing = DocumentTimelineSelectionSupport.outgoingTransitionForNode(controller.snapshot, slideId, nodeId)
    return ElementAnimationsFacts(
        hasNode = node != null,
        nodeKind = node?.kind,
        beatCount = slide?.beats?.size ?: 1,
        hasText = node?.text != null,
        rows = rows,
        transitionLink = outgoing?.let {
            TransitionLinkFacts(
                text = "Also moves in Slide ${it.fromSceneIndex + 1} → ${it.toSceneIndex + 1} · " +
                    TimelineDisplayNames.transitionTypeName(it.transitionSpec.type),
                fromSlideId = it.fromSlideId,
                toSlideId = it.toSlideId,
            )
        },
    )
}

/** What the selected track's sections show beside the track ref itself. */
@Immutable
internal data class SelectedTrackFacts(
    val nodeName: String,
    val header: AnimateHeaderFacts,
    val isManualNode: Boolean,
    val unmatched: DocumentTimelineTrackRef.TransitionTrackBar?,
    val sharedPhaseNote: String?,
    val showsFragments: Boolean,
    val takesOwnStart: Boolean,
    val takesOwnLength: Boolean,
)

internal fun selectedTrackFacts(controller: DocumentTimelineController, ref: DocumentTimelineTrackRef, nodeId: String): SelectedTrackFacts {
    val doc = controller.store.document
    val row = controller.snapshot.snapshot.tracks.firstOrNull { it.trackId == ref.trackId }
    val nodeName = row?.label ?: TimelineDisplayNames.humanizeId(nodeId)
    val trackSlideId = when (ref) {
        is DocumentTimelineTrackRef.SlideBuildTrack -> ref.slideId
        is DocumentTimelineTrackRef.SpecimenTrackBar -> ref.slideId
        is DocumentTimelineTrackRef.TransitionTrackBar -> ref.fromSlideId
        is DocumentTimelineTrackRef.LoopTrackBar -> null
    }
    val header = AnimateHeaderFacts(
        title = trackSlideId?.let { stageNodeName(controller, it, nodeId) } ?: nodeName,
        caption = trackSlideId?.let { stageNodeSubtitle(controller, it, nodeId) } ?: row?.blocks?.firstOrNull()?.label,
    )
    val sharedPhaseNote = (ref as? DocumentTimelineTrackRef.TransitionTrackBar)?.let { transition ->
        val sharedPhase = DocumentTimelineMutationSupport.phaseForTransitionKind(transition.trackPlan.kind) ?: return@let null
        // A bar with a length of its own does not follow the shared one.
        fun shares(bar: DocumentTimelineTrackRef.TransitionTrackBar) = !bar.hasOwnLength(doc, controller.activeThemeName)
        if (!shares(transition)) return@let null
        val sharedCount = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
            .count { other ->
                other.fromSlideId == transition.fromSlideId && other.toSlideId == transition.toSlideId &&
                    DocumentTimelineMutationSupport.phaseForTransitionKind(other.trackPlan.kind) == sharedPhase &&
                    shares(other)
            }
        // "Shared by 1 element" is not sharing: the note appears only with others (#174).
        if (sharedCount > 1) "${sharedPhase.name} duration is shared by $sharedCount elements" else null
    }
    return SelectedTrackFacts(
        nodeName = nodeName,
        header = header,
        isManualNode = hasManualStaggerOverride(doc, ref),
        unmatched = ref.magicMoveUnmatchedElement(doc),
        sharedPhaseNote = sharedPhaseNote,
        showsFragments = controller.fragmentSlotsFor(ref).isNotEmpty() || controller.currentTextMorphSpec(ref) != null,
        takesOwnStart = ref.takesOwnStart(doc, controller.activeThemeName),
        takesOwnLength = ref.takesOwnLength(doc),
    )
}
