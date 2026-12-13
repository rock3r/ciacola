package dev.sebastiano.ciacola.timeline

/**
 * Removes timeline selections that no longer exist in the document, for example after Undo or Redo
 * removed an animation. Rows whose track or loop is gone leave the selection; the primary row moves
 * to the last remaining row. A Build Step header whose step is gone, or a transition header whose
 * slides are gone, is cleared.
 *
 * It never changes the stage selection: the stage prunes its own selection. Call it after
 * [DocumentTimelineController.refreshSnapshot], so the snapshot matches the document.
 *
 * Returns whether the selection changed.
 */
fun DocumentTimelineController.pruneMissingSelection(): Boolean {
    val knownRows = snapshot.trackRefsByTrackId.keys + snapshot.snapshot.tracks.map { it.trackId }
    val morph = selectedMorphPhase
    if (morph != null && morph.first !in knownRows) selectedMorphPhase = null
    val slides = store.document.slides
    return when (val sel = selection) {
        DocumentTimelineSelection.None -> false
        is DocumentTimelineSelection.BeatHeader -> {
            val slide = slides.firstOrNull { it.id == sel.slideId }
            if (slide != null && sel.beatIndex in 0..slide.beats.lastIndex.coerceAtLeast(0)) false else dropSelectionQuietly()
        }
        is DocumentTimelineSelection.TransitionHeader -> {
            val bothExist = slides.any { it.id == sel.fromSlideId } && slides.any { it.id == sel.toSlideId }
            if (bothExist) false else dropSelectionQuietly()
        }
        is DocumentTimelineSelection.Track, is DocumentTimelineSelection.Loop -> pruneRows(knownRows)
    }
}

private fun DocumentTimelineController.pruneRows(knownRows: Set<String>): Boolean {
    val rows = selectedTrackIds
    val surviving = rows.filter { it in knownRows }
    if (surviving.size == rows.size) return false
    if (surviving.isEmpty()) return dropSelectionQuietly()
    val current = selection
    val currentPrimary = when (current) {
        is DocumentTimelineSelection.Track -> current.trackId
        is DocumentTimelineSelection.Loop -> "doc:loop:${current.loopId}"
        else -> null
    }
    val primary = currentPrimary?.takeIf { it in surviving } ?: surviving.last()
    val anchor = rowSelection.anchor?.takeIf { it in surviving } ?: primary
    selection = if (primary == currentPrimary) {
        current
    } else {
        val ref = snapshot.trackRefsByTrackId[primary]
        if (ref is DocumentTimelineTrackRef.LoopTrackBar) {
            DocumentTimelineSelection.Loop(ref.loopId)
        } else {
            val firstBlock = snapshot.snapshot.tracks.firstOrNull { it.trackId == primary }?.blocks?.firstOrNull()?.id
            DocumentTimelineSelection.Track(primary, firstBlock)
        }
    }
    if (surviving.size > 1) rowSelection.set(surviving, anchor)
    if (expandedTextTrackId != null && expandedTextTrackId !in knownRows) {
        expandedTextTrackId = null
        selectedFragmentAddress = null
    }
    return true
}

private fun DocumentTimelineController.dropSelectionQuietly(): Boolean {
    selection = DocumentTimelineSelection.None
    expandedTextTrackId = null
    selectedFragmentAddress = null
    return true
}
