package dev.sebastiano.ciacola.timeline

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The extra rows of a multi-row timeline selection. [DocumentTimelineController.selection] stays
 * the primary row; this holder keeps every selected row and the `Shift`-click anchor. Any change
 * to the primary selection outside the operations in this file resets it.
 */
@Stable
internal class TimelineRowSelection {
    /** Every selected row (primary included) in timeline order when more than one is selected, else empty. */
    var rows: List<String> by mutableStateOf(emptyList())
        private set

    /** The row a `Shift`-click range starts from; `null` means the primary row. */
    var anchor: String? = null
        private set

    fun set(rows: List<String>, anchor: String) {
        this.rows = rows
        this.anchor = anchor
    }

    fun reset() {
        if (rows.isNotEmpty()) rows = emptyList()
        anchor = null
    }
}

/**
 * Every selected track or loop row, primary included: the multi-selection in timeline order, or
 * the single selected row, or nothing when no row (or a header) is selected. Loop rows use their
 * `doc:loop:<id>` row id.
 */
val DocumentTimelineController.selectedTrackIds: List<String>
    get() = rowSelection.rows.ifEmpty { listOfNotNull(primarySelectedRowId()) }

/** Whether more than one row is selected. */
val DocumentTimelineController.hasMultiRowSelection: Boolean
    get() = rowSelection.rows.size > 1

private fun DocumentTimelineController.primarySelectedRowId(): String? = when (val sel = selection) {
    is DocumentTimelineSelection.Track -> sel.trackId
    is DocumentTimelineSelection.Loop -> "doc:loop:${sel.loopId}"
    else -> null
}

/**
 * `⌘`-click (`Ctrl`-click on Linux and Windows): adds [trackId] to the row selection, or removes
 * it when it is already selected. [orderedRowIds] are the rows the panel shows, in order; the
 * selection keeps that order. Removing the last row clears the selection.
 *
 * [rowOf] maps a selected track to the row that shows it. In a merged row a later bar can be the
 * selected track; it counts as its row, so `⌘`-clicking that row deselects it. Adding a row keeps
 * the bars that are selected, and removing a row removes all of its selected bars.
 */
fun DocumentTimelineController.toggleTrackInSelection(
    trackId: String,
    orderedRowIds: List<String>,
    rowOf: (String) -> String? = { null },
) {
    val current = selectedTrackIds
    val remaining = current.filter { (rowOf(it) ?: it) != trackId }
    if (remaining.size < current.size) {
        if (remaining.isEmpty()) {
            clearSelection()
            return
        }
        val primary = primarySelectedRowId()?.takeIf { it in remaining } ?: remaining.last()
        applyRowSelection(primary, remaining, orderedRowIds, anchor = primary, rowOf)
    } else {
        applyRowSelection(trackId, current + trackId, orderedRowIds, anchor = trackId, rowOf)
    }
}

/**
 * `Shift`-click: selects every row of [orderedRowIds] from the anchor (the row last clicked
 * without `Shift`) to [trackId]. Without an anchor in [orderedRowIds] it selects [trackId] alone.
 * [rowOf] maps the anchor track to the row that shows it, as in [toggleTrackInSelection].
 */
fun DocumentTimelineController.selectTrackRange(
    trackId: String,
    orderedRowIds: List<String>,
    rowOf: (String) -> String? = { null },
) {
    val anchor = (rowSelection.anchor ?: primarySelectedRowId())
        ?.let { rowOf(it) ?: it }
        ?.takeIf { it in orderedRowIds }
    val to = orderedRowIds.indexOf(trackId)
    if (anchor == null || to < 0) {
        selectRow(trackId)
        return
    }
    val from = orderedRowIds.indexOf(anchor)
    val range = orderedRowIds.subList(minOf(from, to), maxOf(from, to) + 1)
    applyRowSelection(trackId, range, orderedRowIds, anchor = anchor)
}

/**
 * `⌘A` / `Ctrl+A`: selects every row in [rowIds] (the rows the panel shows on the presented
 * slide). Keeps the primary row when it is among them. Returns `false` when there is no row.
 */
fun DocumentTimelineController.selectAllTracks(rowIds: List<String>): Boolean {
    if (rowIds.isEmpty()) return false
    val primary = primarySelectedRowId()?.takeIf { it in rowIds } ?: rowIds.first()
    applyRowSelection(primary, rowIds, rowIds, anchor = rowIds.first())
    return true
}

/** Selects one track or loop row by its row id, as a plain click does. */
fun DocumentTimelineController.selectRow(trackId: String) {
    val ref = snapshot.trackRefsByTrackId[trackId]
    if (ref is DocumentTimelineTrackRef.LoopTrackBar) {
        selectLoop(ref.loopId)
    } else {
        selectTrack(trackId, snapshot.snapshot.tracks.firstOrNull { it.trackId == trackId }?.blocks?.firstOrNull()?.id)
    }
}

/** The references of every selected row, in [selectedTrackIds] order. */
fun DocumentTimelineController.selectedTrackRefs(): List<DocumentTimelineTrackRef> =
    selectedTrackIds.mapNotNull { snapshot.trackRefsByTrackId[it] }

/**
 * Keeps several selected rows in step with the stage. When the stage selection on [slideId] no
 * longer matches the elements of the selected rows (for example, the stage went from two
 * elements to one and kept the same primary), the rows collapse to the row of [primaryNodeId].
 * Only elements for which [isOnStage] is true take part in the comparison, so rows on other
 * slides do not collapse the selection. Returns whether the selection changed.
 */
fun DocumentTimelineController.reconcileRowsWithStageSelection(
    slideId: String,
    stageNodeIds: Set<String>,
    primaryNodeId: String?,
    isOnStage: (String) -> Boolean,
): Boolean {
    if (!hasMultiRowSelection) return false
    val rowNodeIds = selectedTrackRefs().mapNotNull { it.referencedNodeId() }.filter(isOnStage).toSet()
    if (rowNodeIds == stageNodeIds) return false
    selectTracksForNode(slideId, primaryNodeId)
    if (hasMultiRowSelection) clearNodeScopedSelection()
    return true
}

/** Selects [rows] in the order of [orderedRowIds]. A later bar of a merged row takes the place of its row ([rowOf]). */
private fun DocumentTimelineController.applyRowSelection(
    primary: String,
    rows: List<String>,
    orderedRowIds: List<String>,
    anchor: String,
    rowOf: (String) -> String? = { null },
) {
    val distinct = rows.distinct()
    if (distinct.size <= 1) {
        selectRow(primary)
        return
    }
    val order = orderedRowIds.withIndex().associate { (index, id) -> id to index }
    val ordered = distinct.sortedBy { order[it] ?: order[rowOf(it)] ?: Int.MAX_VALUE }
    pendingAddAnimationMenuRequest = false
    suppressAutoFrameFromScrub = false
    val ref = snapshot.trackRefsByTrackId[primary]
    selection = if (ref is DocumentTimelineTrackRef.LoopTrackBar) {
        DocumentTimelineSelection.Loop(ref.loopId)
    } else {
        DocumentTimelineSelection.Track(primary, snapshot.snapshot.tracks.firstOrNull { it.trackId == primary }?.blocks?.firstOrNull()?.id)
    }
    rowSelection.set(ordered, anchor)
    expandedTextTrackId = null
    selectedFragmentAddress = null
    val primaryNode = ref?.referencedNodeId()
    highlightedNodeId = primaryNode
    revealRequestNonce++
    val nodeIds = ordered.mapNotNull { snapshot.trackRefsByTrackId[it]?.referencedNodeId() }.distinct()
    val multi = onSelectedNodesChanged
    if (multi != null) multi(primaryNode, nodeIds) else onSelectedNodeChanged?.invoke(primaryNode)
}
