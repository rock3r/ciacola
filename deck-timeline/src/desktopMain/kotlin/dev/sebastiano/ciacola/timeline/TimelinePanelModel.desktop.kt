package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import dev.sebastiano.ciacola.document.DeckDocument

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
    /** The track list's items, one per row in [rows] order, worked out once per change (#235). */
    val listItems: List<TimelineTrackListItem>,
    /** The keys of [rows], for the track list's single Tab stop. */
    val rowKeys: List<String>,
    /** The `All` scope's "No tracks on this slide" note, when it is shown. */
    val noTracksNote: TimelineNoTracksNote?,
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
    val groupScenes = rows.map { timelineRowGroupScene(it, refs[it.trackId]) }
    val noTracksMessage = if (activeHasOwnRows) "No matching tracks on this slide" else timelineNoTracksMessage(docSnapshot, sceneIndex)
    val slideGroupLabels = document.slides.filterNot { it.skipped }
        .mapIndexed { index, slide -> timelineSlideGroupLabel(slide, index, specimens) }
    val allScope = trackFilterMode == TimelineTrackFilterMode.AllSlides
    // In the `All` scope, the note sits where the active slide's rows would be: above the first row
    // of a later slide, or at the end. It is shown only when the active slide lists no rows.
    val noTracksBeforeRow = when {
        !allScope || rows.isEmpty() || groupScenes.any { it == sceneIndex } -> -1
        else -> groupScenes.indexOfFirst { it != null && it > sceneIndex }.let { if (it < 0) rows.size else it }
    }
    val listItems = rows.mapIndexed { index, row ->
        val groupScene = groupScenes[index]
        val opensGroup = allScope && groupScene != null && (index == 0 || groupScenes[index - 1] != groupScene)
        TimelineTrackListItem(
            row = row,
            ref = refs[row.trackId],
            noTracksNoteBefore = index == noTracksBeforeRow,
            groupHeaderScene = groupScene.takeIf { opensGroup },
            groupHeaderLabel = if (opensGroup) slideGroupLabels.getOrNull(groupScene!!) ?: timelineSlideGroupLabel(null, groupScene) else null,
            expandableBlocks = row.blocks.mapNotNull { block ->
                refs[block.trackId]?.takeIf { isExpandableTextTrack(it) }?.let { TimelineExpandableBlock(block, it) }
            },
            facts = timelineRowFacts(row, refs, document),
        )
    }
    return TimelinePanelModel(
        totalDurationMs = docSnapshot.snapshot.totalDurationMs,
        slideCount = docSnapshot.snapshot.slides.size,
        trackCount = docSnapshot.snapshot.tracks.size,
        rows = rows,
        groupScenes = groupScenes,
        activeHasOwnRows = activeHasOwnRows,
        boundaryGuides = buildTimelineGuides(buildHeaderBandEntries(docSnapshot)),
        noTracksMessage = noTracksMessage,
        slideGroupLabels = slideGroupLabels,
        trackRefsByTrackId = refs,
        listItems = listItems,
        rowKeys = rows.map { it.trackId },
        noTracksNote = if (noTracksBeforeRow < 0) null else TimelineNoTracksNote(
            label = slideGroupLabels.getOrNull(sceneIndex) ?: timelineSlideGroupLabel(null, sceneIndex),
            sceneIndex = sceneIndex,
            message = noTracksMessage,
            offersClearSearch = activeHasOwnRows,
            atEnd = noTracksBeforeRow == rows.size,
        ),
    )
}

/**
 * One row of the track list, with everything its item shows worked out in advance: the list's
 * `items` block only reads it, so it filters and allocates nothing per row (#235).
 */
@Immutable
internal data class TimelineTrackListItem(
    val row: TimelineTrackRow,
    val ref: DocumentTimelineTrackRef?,
    /** The "No tracks on this slide" note ([TimelinePanelModel.noTracksNote]) sits above this row. */
    val noTracksNoteBefore: Boolean,
    /** In the `All` scope, the slide whose group header opens with this row; otherwise `null`. */
    val groupHeaderScene: Int?,
    val groupHeaderLabel: String?,
    /** This row's text bars that can show per-word rows. */
    val expandableBlocks: List<TimelineExpandableBlock>,
    /** What the row's own content reads from the plan and the document. */
    val facts: TimelineRowFacts,
) {
    val key: String get() = row.trackId

    /** Items of the same type have the same layout, so the list reuses their slots. */
    val contentType: String get() {
        val opensGroup = groupHeaderScene != null || noTracksNoteBefore
        val loop = ref is DocumentTimelineTrackRef.LoopTrackBar
        return when {
            opensGroup && loop -> "loop-row-opening-group"
            opensGroup -> "track-row-opening-group"
            loop -> "loop-row"
            else -> "track-row"
        }
    }
}

/**
 * What one track row reads from the plan and the document, worked out with the panel model. The row
 * gets it as a parameter and reads no plan or document state of its own. So a bar drag, which
 * re-plans on every move, recomposes only the rows whose facts or bars change.
 */
@Immutable
internal data class TimelineRowFacts(
    /** The track of each of the row's bars, and of each element track merged into it. */
    val refs: Map<String, DocumentTimelineTrackRef?>,
    /** A word of one of the row's builds is placed by hand (`stagger.manual`). */
    val hasManualDelay: Boolean,
)

internal fun timelineRowFacts(
    row: TimelineTrackRow,
    refs: Map<String, DocumentTimelineTrackRef>,
    document: DeckDocument,
): TimelineRowFacts {
    val memberIds = row.memberTrackIds()
    val rowRefs = (memberIds + row.blocks.map { it.trackId }).distinct().associateWith { refs[it] }
    return TimelineRowFacts(rowRefs, memberIds.any { hasManualStaggerOverride(document, rowRefs[it]) })
}

/** A text bar of a row and its track, which can show per-word rows. */
@Immutable
internal data class TimelineExpandableBlock(val block: TimelineBlockBar, val ref: DocumentTimelineTrackRef)

/** The `All` scope's note for an active slide that lists no rows of its own. */
@Immutable
internal data class TimelineNoTracksNote(
    val label: String,
    val sceneIndex: Int,
    val message: String,
    /** The slide has rows, but the search hides them: the note offers to clear the search. */
    val offersClearSearch: Boolean,
    /** No later slide lists rows either: the note closes the list. */
    val atEnd: Boolean,
)

/** The [TimelinePanelModel] as state that changes only when what the panel shows changes. */
@Composable
internal fun rememberTimelinePanelModel(controller: DocumentTimelineController): State<TimelinePanelModel> =
    remember(controller) { derivedStateOf(structuralEqualityPolicy()) { controller.timelinePanelModel() } }
