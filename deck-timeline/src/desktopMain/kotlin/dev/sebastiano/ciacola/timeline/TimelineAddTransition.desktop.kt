package dev.sebastiano.ciacola.timeline

/** The transition from [fromSlideId] to the slide that plays after it, or `null` on the last slide. */
fun DocumentTimelineController.transitionAfter(fromSlideId: String): DocumentTransitionHeaderInfo? =
    snapshot.transitionHeaders.firstOrNull { it.fromSlideId == fromSlideId }

/**
 * Add Transition: selects the transition from [fromSlideId] to the next slide and moves the playhead
 * to its start, as a click on its marker in the slide band does, then asks that transition's Type
 * picker to open ([consumeTransitionPickerRequest]). Returns `false` when no slide follows.
 */
fun DocumentTimelineController.requestAddTransition(fromSlideId: String): Boolean {
    val info = transitionAfter(fromSlideId) ?: return false
    // As the marker click: a 0 ms seam stays on the outgoing slide.
    val seekMs = if (info.segmentMs > 0) info.startMs else (info.startMs - 1).coerceAtLeast(0)
    seekToMs(seekMs, allowCrossSlide = true)
    selectTransitionHeader(info.fromSlideId, info.toSlideId)
    transitionPickerRequest = info.fromSlideId to info.toSlideId
    return true
}

/** Whether Add Transition asked the picker of [fromSlideId] → [toSlideId] to open; clears the request if so. */
internal fun DocumentTimelineController.consumeTransitionPickerRequest(fromSlideId: String, toSlideId: String): Boolean {
    if (transitionPickerRequest != (fromSlideId to toSlideId)) return false
    transitionPickerRequest = null
    return true
}
