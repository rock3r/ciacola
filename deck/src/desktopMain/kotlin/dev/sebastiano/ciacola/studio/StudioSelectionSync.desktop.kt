package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.presentedStageIndex
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.timeline.clearMotionPathPointSelection
import dev.sebastiano.ciacola.timeline.hasMotionPathPointSelection
import dev.sebastiano.ciacola.timeline.hasSelectedMotionPathPoint
import dev.sebastiano.ciacola.timeline.reconcileRowsWithStageSelection
import kotlinx.coroutines.launch

/**
 * Maps [DeckDocumentStore.sync] onto the plain-language App Bar save indicator. A file that did not
 * load (broken, or a newer format) has nothing saved, so it reads [StudioSaveState.NotLoaded] whatever
 * the sync state says. [sync] is the state of the deck with its `.ciacola` document, if it has one.
 */
fun studioSaveStateFor(store: DeckDocumentStore, sync: SyncState = store.sync): StudioSaveState = when (store.load) {
    is DeckLoadState.Invalid, is DeckLoadState.ReadOnlyNewerFormat -> StudioSaveState.NotLoaded
    DeckLoadState.Loaded, DeckLoadState.Loading -> saveStateForSync(store, sync)
}

private fun saveStateForSync(store: DeckDocumentStore, sync: SyncState): StudioSaveState = when (sync) {
    is SyncState.ReadOnly -> StudioSaveState.ReadOnly
    is SyncState.Conflict -> StudioSaveState.Conflict
    is SyncState.WriteFailed -> StudioSaveState.Failed
    is SyncState.ExternalInvalid -> StudioSaveState.Invalid
    SyncState.Dirty -> StudioSaveState.Saving
    SyncState.Saved -> if (store.isDirty) StudioSaveState.Saving else StudioSaveState.Saved
}

/** Node id targeted by a timeline track, when the track animates a single stage node. */
internal fun DocumentTimelineTrackRef.targetNodeId(): Pair<String, String>? = when (this) {
    is DocumentTimelineTrackRef.SlideBuildTrack -> slideId to nodeId
    is DocumentTimelineTrackRef.SpecimenTrackBar -> slideId to nodeId
    is DocumentTimelineTrackRef.LoopTrackBar -> slideId to nodeId
    else -> null
}

/**
 * Picks the timeline track that best represents [nodeId] on [slideId]: the build on the presented
 * beat first, then the node's earliest build, then any specimen/loop track for the node.
 */
internal fun findTrackIdForNode(
    trackRefs: Collection<DocumentTimelineTrackRef>,
    slideId: String,
    nodeId: String,
    beatIndex: Int,
): String? {
    val builds = trackRefs.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .filter { it.slideId == slideId && it.nodeId == nodeId }
    builds.firstOrNull { it.beatIndex == beatIndex }?.let { return it.trackId }
    builds.minByOrNull { it.beatIndex }?.let { return it.trackId }
    trackRefs.filterIsInstance<DocumentTimelineTrackRef.SpecimenTrackBar>()
        .firstOrNull { it.slideId == slideId && it.nodeId == nodeId }
        ?.let { return it.trackId }
    return trackRefs.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
        .firstOrNull { it.slideId == slideId && it.nodeId == nodeId }
        ?.trackId
}

/** Selects the timeline track for [nodeId] via [DocumentTimelineController.selectTracksForNode]. */
internal fun DocumentTimelineController.selectTrackForNode(slideId: String, nodeId: String, beatIndex: Int): Boolean {
    if (currentPresentedSlideId != slideId || currentPresentedBeatIndex != beatIndex) {
        updatePresentedLocation(slideId = slideId, sceneIndex = currentPresentedSceneIndex, beatIndex = beatIndex)
    }
    selectTracksForNode(slideId, nodeId)
    return snapshot.trackRefsByTrackId.values.any { it.targetNodeId() == (slideId to nodeId) }
}

private class SelectionSyncGuard {
    var applyingFromStage: Boolean = false
    var applyingFromTimeline: Boolean = false
}

/**
 * Bidirectional stage ⇄ timeline selection sync + `Go to Build N` beat navigation:
 * - selecting a node on the stage or in `Design` invokes [DocumentTimelineController.selectTracksForNode];
 * - selecting a node's track in the timeline invokes `elementController.selectNode(nodeId)`;
 * - a selected motion path point is dropped when the stage stops showing its path;
 * - clicking `Go to Build N` on a dimmed/not-present node jumps [animatic] to `(currentScene, beat)`.
 */
@Composable
internal fun StudioSelectionSyncEffect(
    workspace: StudioWorkspaceController,
    activeSlideId: String?,
    activeBeatIndex: Int,
    animatic: Animatic? = null,
) {
    val guard = remember(workspace) { SelectionSyncGuard() }
    val element = workspace.elementController
    val timeline = workspace.timelineController
    val latestSlideId by rememberUpdatedState(activeSlideId)
    val latestBeatIndex by rememberUpdatedState(activeBeatIndex)
    val latestAnimatic by rememberUpdatedState(animatic)
    val scope = rememberCoroutineScope()

    // The whole stage selection, so Animate can show every selected element, not only the primary (#177).
    LaunchedEffect(element, timeline) {
        snapshotFlow { element.editTargetIds() }.collect { ids ->
            timeline.stageSelectionIds = ids
            // The stage can change its selection without changing the primary element (Shift-click
            // on a selected element, for example), which skips onSelectionChanged. Several selected
            // rows must still follow it.
            val slideId = latestSlideId ?: element.activeSlideId.takeIf { it.isNotBlank() }
            val slide = element.activeSlide()
            if (slideId != null && slide != null && !guard.applyingFromTimeline) {
                guard.applyingFromStage = true
                try {
                    timeline.reconcileRowsWithStageSelection(
                        slideId = slideId,
                        stageNodeIds = ids.toSet(),
                        primaryNodeId = element.selectedNodeId,
                        isOnStage = { id -> DocumentThemeResolver.findNode(slide.nodes, id) != null },
                    )
                } finally {
                    guard.applyingFromStage = false
                }
            }
        }
    }

    // Otherwise the point would be selected again when the element is, and take Delete and the arrows
    // from it. A drag can hide a point for a moment, so an open gesture keeps it.
    LaunchedEffect(element, timeline) {
        snapshotFlow {
            timeline.hasMotionPathPointSelection && !timeline.hasActiveGesture &&
                !timeline.hasSelectedMotionPathPoint(element.selectedNodeIds)
        }.collect { lostItsPath -> if (lostItsPath) timeline.clearMotionPathPointSelection() }
    }

    DisposableEffect(element, timeline, guard) {
        element.onSelectionChanged = { nodeId ->
            if (!guard.applyingFromTimeline) {
                val slideId = latestSlideId ?: element.activeSlideId.takeIf { it.isNotBlank() }
                if (slideId != null) {
                    guard.applyingFromStage = true
                    try {
                        if (timeline.currentPresentedSlideId != slideId) {
                            timeline.updatePresentedLocation(
                                slideId = slideId,
                                sceneIndex = timeline.currentPresentedSceneIndex,
                                beatIndex = latestBeatIndex,
                            )
                        }
                        timeline.selectTracksForNode(slideId, nodeId)
                    } finally {
                        guard.applyingFromStage = false
                    }
                }
            }
        }

        timeline.onSelectedNodeChanged = { nodeId ->
            if (!guard.applyingFromStage) {
                val slide = element.activeSlide()
                val validOnSlide = nodeId == null ||
                    (slide != null && DocumentThemeResolver.findNode(slide.nodes, nodeId) != null)
                if (validOnSlide && element.selectedNodeId != nodeId) {
                    guard.applyingFromTimeline = true
                    try {
                        element.selectNode(nodeId)
                    } finally {
                        guard.applyingFromTimeline = false
                    }
                }
            }
        }

        // Several timeline rows (⌘-click, Shift-click, ⌘A) select their elements on stage together;
        // going back to one row drops the others even when the primary element stays the same. So does
        // picking one row while several elements are selected on stage.
        timeline.onSelectedNodesChanged = { primaryId, nodeIds ->
            if (!guard.applyingFromStage && nodeIds.isEmpty()) {
                // The timeline explicitly selected no element (a whole-slide transition row, for
                // example): clear the stage so Animate does not keep showing the old elements.
                if (element.selectedNodeIds.isNotEmpty() || element.selectedNodeId != null) {
                    guard.applyingFromTimeline = true
                    try {
                        element.selectNode(null)
                    } finally {
                        guard.applyingFromTimeline = false
                    }
                }
            } else if (!guard.applyingFromStage) {
                val slide = element.activeSlide()
                val onSlide = nodeIds.filter { id -> slide != null && DocumentThemeResolver.findNode(slide.nodes, id) != null }
                val primary = primaryId?.takeIf { it in onSlide } ?: onSlide.lastOrNull()
                val next = onSlide.toSet()
                if (next.isNotEmpty() && (element.selectedNodeIds != next || element.selectedNodeId != primary)) {
                    guard.applyingFromTimeline = true
                    try {
                        element.selectNodes(next, primary)
                    } finally {
                        guard.applyingFromTimeline = false
                    }
                } else if (next.isEmpty() && nodeIds.size == 1 && element.selectedNodeIds.size > 1) {
                    // One row of another slide: Animate must show that row, not the elements selected here.
                    guard.applyingFromTimeline = true
                    try {
                        element.selectNode(null)
                    } finally {
                        guard.applyingFromTimeline = false
                    }
                }
            }
        }

        element.onNavigateToBeat = { targetBeat ->
            val targetAnimatic = latestAnimatic
            if (targetAnimatic != null) {
                val currentScene = targetAnimatic.presentedStageIndex().sceneIndex
                val maxFrame = (targetAnimatic.storyboard.scenes.getOrNull(currentScene)?.frames?.lastIndex ?: 0)
                    .coerceAtLeast(0)
                val target = Storyboard.Index(
                    sceneIndex = currentScene,
                    frameIndex = targetBeat.coerceIn(0, maxFrame),
                )
                if (target in targetAnimatic.storyboard.indices) {
                    scope.launch { targetAnimatic.jumpTo(target) }
                }
            } else {
                val slideId = latestSlideId ?: element.activeSlideId
                if (slideId.isNotBlank()) {
                    element.selectLocation(slideId, targetBeat)
                }
            }
        }

        onDispose {
            if (element.onSelectionChanged != null) element.onSelectionChanged = null
            if (timeline.onSelectedNodeChanged != null) timeline.onSelectedNodeChanged = null
            if (timeline.onSelectedNodesChanged != null) timeline.onSelectedNodesChanged = null
            if (element.onNavigateToBeat != null) element.onNavigateToBeat = null
        }
    }
}
