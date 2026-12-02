package dev.sebastiano.ciacola.timeline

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
