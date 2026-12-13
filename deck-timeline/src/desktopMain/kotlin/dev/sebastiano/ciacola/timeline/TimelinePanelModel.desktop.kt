package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy

/**
 * What the Timeline panel root shows, derived from the plan, the document and the track filter.
 *
 * The root reads this model instead of the store and the plan (#229). Every edit re-plans the
 * deck, but an edit that changes no row, label or time (an element's colour, say) leaves the model
 * equal, so the root and its rows do not recompose.
 */
@Immutable
internal data class TimelinePanelModel(
    val totalDurationMs: Int,
    val slideCount: Int,
    val trackCount: Int,
    /** The rows shown, one per element and slide. */
    val rows: List<TimelineTrackRow>,
    /** Per row, the slide it is listed under in the `All` scope. */
    val groupScenes: List<Int?>,
    /** Whether the active slide has rows before the search filter. */
    val activeHasOwnRows: Boolean,
    val boundaryGuides: TimelineGuides,
    val noTracksMessage: String,
    /** `Slide 3 · Title` for each presented slide, by scene index. */
    val slideGroupLabels: List<String>,
    val trackRefsByTrackId: Map<String, DocumentTimelineTrackRef>,
) {
    fun slideGroupLabel(sceneIndex: Int): String =
        slideGroupLabels.getOrNull(sceneIndex) ?: timelineSlideGroupLabel(null, sceneIndex)
}

internal fun DocumentTimelineController.timelinePanelModel(): TimelinePanelModel {
    val docSnapshot = snapshot
    val document = store.document
    val sceneIndex = currentPresentedSceneIndex
    val refs = docSnapshot.trackRefsByTrackId
    val rows = groupTrackRowsByElement(
        rows = filterTracksForScope(docSnapshot, trackFilterMode, sceneIndex, trackSearchQuery),
        refs = refs,
    ) { ref -> timelineElementName(document, specimens, ref) }
    val activeHasOwnRows = docSnapshot.snapshot.tracks.any { timelineRowGroupScene(it, refs[it.trackId]) == sceneIndex }
    return TimelinePanelModel(
        totalDurationMs = docSnapshot.snapshot.totalDurationMs,
        slideCount = docSnapshot.snapshot.slides.size,
        trackCount = docSnapshot.snapshot.tracks.size,
        rows = rows,
        groupScenes = rows.map { timelineRowGroupScene(it, refs[it.trackId]) },
        activeHasOwnRows = activeHasOwnRows,
        boundaryGuides = buildTimelineGuides(buildHeaderBandEntries(docSnapshot)),
        noTracksMessage = if (activeHasOwnRows) "No matching tracks on this slide" else timelineNoTracksMessage(docSnapshot, sceneIndex),
        slideGroupLabels = document.slides.filterNot { it.skipped }
            .mapIndexed { index, slide -> timelineSlideGroupLabel(slide, index, specimens) },
        trackRefsByTrackId = refs,
    )
}

/** The [TimelinePanelModel] as state that changes only when what the panel shows changes. */
@Composable
internal fun rememberTimelinePanelModel(controller: DocumentTimelineController): State<TimelinePanelModel> =
    remember(controller) { derivedStateOf(structuralEqualityPolicy()) { controller.timelinePanelModel() } }
