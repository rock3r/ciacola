package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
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

    /** [rows] by their track id, for the lookups made while bars are laid out, drawn and hit. */
    val rowsById: Map<String, TimelineTrackRow> by lazy(LazyThreadSafetyMode.NONE) { rows.associateBy { it.trackId } }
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
            view = timelineRowView(row, refs, document, activeThemeName),
            noTracksNoteBefore = index == noTracksBeforeRow,
            groupHeaderScene = groupScene.takeIf { opensGroup },
            groupHeaderLabel = if (opensGroup) slideGroupLabels.getOrNull(groupScene!!) ?: timelineSlideGroupLabel(null, groupScene) else null,
            expandableBlocks = row.blocks.mapIndexedNotNull { barIndex, block ->
                refs[block.trackId]?.takeIf { isExpandableTextTrack(it) }?.let { TimelineExpandableBlock(barIndex, block.id, block.trackId) }
            },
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
 *
 * It holds no times. A bar drag moves the start of every later build on its slide, and an item that
 * held those times would recompose its row on every move. The rows read the times when they lay
 * out, draw or hit their bars, through [TimelineLiveRows].
 */
@Immutable
internal data class TimelineTrackListItem(
    val view: TimelineRowView,
    /** The "No tracks on this slide" note ([TimelinePanelModel.noTracksNote]) sits above this row. */
    val noTracksNoteBefore: Boolean,
    /** In the `All` scope, the slide whose group header opens with this row; otherwise `null`. */
    val groupHeaderScene: Int?,
    val groupHeaderLabel: String?,
    /** This row's text bars that can show per-word rows. */
    val expandableBlocks: List<TimelineExpandableBlock>,
) {
    val key: String get() = view.trackId

    /** Items of the same type have the same layout, so the list reuses their slots. */
    val contentType: String get() {
        val opensGroup = groupHeaderScene != null || noTracksNoteBefore
        val loop = view.loopId != null
        return when {
            opensGroup && loop -> "loop-row-opening-group"
            opensGroup -> "track-row-opening-group"
            loop -> "loop-row"
            else -> "track-row"
        }
    }
}

/**
 * What one track row shows that a re-plan does not move: its labels, the kind and colour of each
 * bar, and the marks it draws. The row gets it as a parameter and reads no plan or document state
 * in composition. Bar positions and sizes come from [TimelineLiveRows] in the layout phase, so a
 * bar drag that shifts later builds recomposes none of their rows.
 */
@Immutable
internal data class TimelineRowView(
    val trackId: String,
    /** The full description, for the tooltip. */
    val label: String,
    val name: String,
    val kind: String?,
    /** The row's own track and the track of each of its bars (see [memberTrackIds]). */
    val memberTrackIds: List<String>,
    /** The loop a loop row stands for; `null` for any other row. */
    val loopId: String?,
    /** The stage element the row animates, highlighted while the pointer is over it on the stage. */
    val nodeId: String?,
    /** A word of one of the row's builds is placed by hand (`stagger.manual`). */
    val hasManualDelay: Boolean,
    /** The row is taller: it shows a text morph's Exit, Move and Enter bars. */
    val hasPhaseLanes: Boolean,
    val bars: List<TimelineBarView>,
)

/** What one bar of a [TimelineRowView] shows that a re-plan does not move. */
@Immutable
internal data class TimelineBarView(
    /** The bar's [TimelineBlockBar.id]. */
    val id: String,
    val trackId: String,
    val sceneIndex: Int,
    val category: TrackCategory,
    val autoReverse: Boolean,
    /** The bar draws a dotted lead line from what it waits for ([TimelineBlockBar.leadAnchorMs]). */
    val hasLeadLine: Boolean,
    val isChained: Boolean,
    /** The bar is a text morph that shows its Exit, Move and Enter bars under it. */
    val isPhaseHost: Boolean,
    /** The bar shows a handle at its end that changes its length. */
    val isResizable: Boolean,
    /** A drag on the bar moves its start. */
    val isMovable: Boolean,
)

internal fun timelineRowView(
    row: TimelineTrackRow,
    refs: Map<String, DocumentTimelineTrackRef>,
    document: DeckDocument,
    themeName: String?,
): TimelineRowView {
    val memberIds = row.memberTrackIds()
    val ref = refs[row.trackId]
    val barViews = row.blocks.map { b ->
        TimelineBarView(
            id = b.id,
            trackId = b.trackId,
            sceneIndex = b.sceneIndex,
            category = b.category,
            autoReverse = b.autoReverse,
            hasLeadLine = b.leadAnchorMs != null,
            isChained = b.isChained,
            isPhaseHost = isTextMorphPhaseHost(refs[b.trackId]),
            isResizable = refs[b.trackId]?.takesOwnLength(document) == true,
            isMovable = refs[b.trackId]?.takesOwnStart(document, themeName) == true,
        )
    }
    return TimelineRowView(
        trackId = row.trackId,
        label = row.label,
        name = row.name,
        kind = row.kind,
        memberTrackIds = memberIds,
        loopId = (ref as? DocumentTimelineTrackRef.LoopTrackBar)?.loopId,
        nodeId = ref?.referencedNodeId(),
        hasManualDelay = memberIds.any { hasManualStaggerOverride(document, refs[it]) },
        hasPhaseLanes = barViews.any { it.isPhaseHost },
        // A row without a track of its own draws no bars.
        bars = if (ref != null) barViews else emptyList(),
    )
}

/**
 * The rows as last planned, with their times. The track rows read them when they lay out, draw or
 * hit their bars, never in composition, so a re-plan that only moves bars changes layout and draw.
 */
@Stable
internal class TimelineLiveRows(private val model: State<TimelinePanelModel>) {
    /** The rows the panel shows, in order: the range a `Shift`-click selects from. */
    val rows: List<TimelineTrackRow> get() = model.value.rows

    fun row(trackId: String): TimelineTrackRow? = model.value.rowsById[trackId]

    /** Bar [barIndex] of row [rowId], as long as it is still the bar [barId]. */
    fun bar(rowId: String, barIndex: Int, barId: String): TimelineBlockBar? {
        val blocks = row(rowId)?.blocks ?: return null
        return blocks.getOrNull(barIndex)?.takeIf { it.id == barId } ?: blocks.firstOrNull { it.id == barId }
    }
}

/** A text bar of a row, which can show per-word rows: bar [barIndex] of the row, the bar [barId] of track [trackId]. */
@Immutable
internal data class TimelineExpandableBlock(val barIndex: Int, val barId: String, val trackId: String)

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

/**
 * The part of a [TimelinePanelModel] that the panel root reads in composition: no times. A bar drag
 * re-plans the deck on every move and changes the rows' times and the deck's length, but leaves this
 * equal, so the root does not recompose. The root reads times in effects, event handlers, layout and
 * draw, through the model's state.
 */
@Immutable
internal data class TimelinePanelStructure(
    val slideCount: Int,
    val trackCount: Int,
    /** Per row, the slide it is listed under in the `All` scope. */
    val groupScenes: List<Int?>,
    val listItems: List<TimelineTrackListItem>,
    val rowKeys: List<String>,
    val noTracksNote: TimelineNoTracksNote?,
)

internal fun TimelinePanelModel.structure(): TimelinePanelStructure =
    TimelinePanelStructure(slideCount, trackCount, groupScenes, listItems, rowKeys, noTracksNote)

/** The [TimelinePanelStructure] of [model], as state that changes only when the structure changes. */
@Composable
internal fun rememberTimelinePanelStructure(model: State<TimelinePanelModel>): State<TimelinePanelStructure> =
    remember(model) { derivedStateOf(structuralEqualityPolicy()) { model.value.structure() } }

/** The [TimelinePanelModel] as state that changes only when what the panel shows changes. */
@Composable
internal fun rememberTimelinePanelModel(controller: DocumentTimelineController): State<TimelinePanelModel> =
    remember(controller) { derivedStateOf(structuralEqualityPolicy()) { controller.timelinePanelModel() } }
