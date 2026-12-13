package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import dev.bnorm.storyboard.easel.isEnterKey
import dev.sebastiano.ciacola.ui.LocalStudioMotion
import dev.sebastiano.ciacola.ui.studioScrollToItem
import dev.sebastiano.ciacola.ui.RovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup

/**
 * A click on a track row, or `Enter` on the highlighted row of the track list: select the row (a loop
 * row selects its loop) and tell the host, which opens the Animate pane.
 */
internal fun DocumentTimelineController.activateTrackRow(row: TimelineTrackRow, ref: DocumentTimelineTrackRef?) {
    if (ref is DocumentTimelineTrackRef.LoopTrackBar) {
        selectLoop(ref.loopId)
    } else {
        selectTrack(row.trackId, row.blocks.firstOrNull()?.id)
    }
    onPointerSelection?.invoke()
}

/**
 * The row the selection shows, or -1. A row selects either its track or, for a loop row, its loop
 * ([activateTrackRow]), so both resolve here; `Up` and `Down` step on from that row.
 */
internal fun List<TimelineTrackRow>.indexOfSelectedRow(
    selection: DocumentTimelineSelection,
    refs: Map<String, DocumentTimelineTrackRef>,
): Int = when (selection) {
    is DocumentTimelineSelection.Track -> indexOfRowShowing(selection.trackId)
    is DocumentTimelineSelection.Loop ->
        indexOfFirst { (refs[it.trackId] as? DocumentTimelineTrackRef.LoopTrackBar)?.loopId == selection.loopId }
    else -> -1
}

/**
 * Makes the track list one Tab stop (#510). Its highlighted row follows the selection: the list's own
 * `Up` / `Down` bindings ([StudioActions.TimelineNextTrack]) select the next row and move the highlight
 * with it, and `Enter` does what a click on the highlighted row does. The other keys a focused row had
 * stay with the keymap: `Space` plays and pauses ([trackRowSpaceBinding]), and `Left`, `Right`, `Home`
 * and `End` move the playhead. Apply it after those bindings, so they come first in the chain.
 */
internal fun Modifier.trackListFocusGroup(
    controller: DocumentTimelineController,
    roving: RovingFocusState,
    rows: List<TimelineTrackRow>,
    refs: Map<String, DocumentTimelineTrackRef>,
    /** The keys of [rows], worked out once per change of the rows. */
    rowKeys: List<String> = rows.map { it.trackId },
): Modifier = this
    .trackRowSpaceBinding(controller)
    .rovingFocusGroup(
        state = roving,
        count = rows.size,
        name = "Tracks",
        columns = 1,
        startIndex = { rows.indexOfSelectedRow(controller.selection, refs).takeIf { it >= 0 } ?: roving.current },
        leavesKey = { event -> !event.key.isEnterKey() },
        // The rows change under the focused list when the playhead moves to another slide: keep the
        // highlight on the same track, or clamp it when that track is gone.
        itemKeys = rowKeys,
        itemLabel = { rows.getOrNull(it)?.name.orEmpty() },
    ) { index, _ ->
        val row = rows.getOrNull(index) ?: return@rovingFocusGroup
        controller.activateTrackRow(row, refs[row.trackId])
    }

/**
 * Scrolls the highlighted row fully into view while the track list holds focus: when Tab brings focus
 * back after the list was scrolled away, and on each arrow move. Focus belongs to the list, not to the
 * row, so Compose does not bring the row into view by itself.
 */
@Composable
internal fun RevealRovingTrackRow(roving: RovingFocusState, listState: LazyListState) {
    val motion = LocalStudioMotion.current
    LaunchedEffect(roving.current, roving.hasFocus) {
        if (!roving.hasFocus) return@LaunchedEffect
        val index = roving.current
        val info = listState.layoutInfo
        if (index !in 0 until info.totalItemsCount) return@LaunchedEffect
        val item = info.visibleItemsInfo.firstOrNull { it.index == index }
        val fullyVisible = item != null &&
            item.offset >= info.viewportStartOffset && item.offset + item.size <= info.viewportEndOffset
        if (!fullyVisible) listState.studioScrollToItem(index, motion)
    }
}
