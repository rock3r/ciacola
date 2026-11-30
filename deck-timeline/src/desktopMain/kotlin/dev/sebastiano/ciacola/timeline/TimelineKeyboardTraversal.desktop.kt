package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/**
 * Keyboard track traversal: selects the row [delta] steps away from the selected track or loop
 * within [visibleTrackIds] (the rows the panel currently shows, in order). With nothing selected
 * it starts from the first (down) or last (up) row. Returns `false` when there is nowhere to go.
 * The panel reveals the new selection itself (it scrolls whenever the selection changes).
 */
internal fun DocumentTimelineController.selectAdjacentTrack(visibleTrackIds: List<String>, delta: Int): Boolean {
    if (visibleTrackIds.isEmpty() || delta == 0) return false
    val currentTrackId = when (val sel = selection) {
        is DocumentTimelineSelection.Track -> sel.trackId
        is DocumentTimelineSelection.Loop -> "doc:loop:${sel.loopId}"
        else -> null
    }
    val currentIndex = currentTrackId?.let(visibleTrackIds::indexOf) ?: -1
    val targetIndex = when {
        currentIndex < 0 -> if (delta > 0) 0 else visibleTrackIds.lastIndex
        else -> (currentIndex + delta).coerceIn(0, visibleTrackIds.lastIndex)
    }
    if (targetIndex == currentIndex) return false
    val targetId = visibleTrackIds[targetIndex]
    val ref = snapshot.trackRefsByTrackId[targetId]
    if (ref is DocumentTimelineTrackRef.LoopTrackBar) {
        selectLoop(ref.loopId)
    } else {
        selectTrack(targetId, snapshot.snapshot.tracks.firstOrNull { it.trackId == targetId }?.blocks?.firstOrNull()?.id)
    }
    return true
}

/**
 * Up/Down with keyboard focus in the timeline step the track selection through the rows the panel
 * shows. Unmodified arrows only; text fields keep their arrows. Left/Right are left to slide
 * navigation (beat stepping).
 */
internal fun handleTimelineTrackTraversalKey(
    controller: DocumentTimelineController,
    ev: KeyEvent,
    visibleRows: List<TimelineTrackRow>,
    textInputHasFocus: Boolean,
): Boolean {
    if (textInputHasFocus) return false
    if (ev.key != Key.DirectionUp && ev.key != Key.DirectionDown) return false
    if (ev.isCtrlPressed || ev.isMetaPressed || ev.isAltPressed || ev.isShiftPressed) return false
    // Consume the key-up too so the release never reaches slide navigation.
    if (ev.type != KeyEventType.KeyDown) return ev.type == KeyEventType.KeyUp
    controller.selectAdjacentTrack(visibleRows.map { it.trackId }, if (ev.key == Key.DirectionDown) 1 else -1)
    return true
}
