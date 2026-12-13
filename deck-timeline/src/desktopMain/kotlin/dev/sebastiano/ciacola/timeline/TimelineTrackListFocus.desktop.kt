package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import dev.bnorm.storyboard.easel.isEnterKey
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
): Modifier = this
    .trackRowSpaceBinding(controller)
    .rovingFocusGroup(
        state = roving,
        count = rows.size,
        name = "Tracks",
        columns = 1,
        startIndex = {
            val selected = (controller.selection as? DocumentTimelineSelection.Track)?.trackId
            selected?.let(rows::indexOfRowShowing)?.takeIf { it >= 0 } ?: roving.current
        },
        leavesKey = { event -> !event.key.isEnterKey() },
        // The rows change under the focused list when the playhead moves to another slide: keep the
        // highlight on the same track, or clamp it when that track is gone.
        itemKeys = rows.map { it.trackId },
        itemLabel = { rows.getOrNull(it)?.name.orEmpty() },
    ) { index, _ ->
        val row = rows.getOrNull(index) ?: return@rovingFocusGroup
        controller.activateTrackRow(row, refs[row.trackId])
    }
