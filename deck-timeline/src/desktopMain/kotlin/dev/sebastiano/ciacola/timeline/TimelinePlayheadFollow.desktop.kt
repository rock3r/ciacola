package dev.sebastiano.ciacola.timeline

/**
 * True while the timeline plays and the user has scrolled or zoomed by hand since Play. Slide
 * auto-framing reads it too, so a slide change during playback does not undo the user's view.
 */
internal val DocumentTimelineController.isPlaybackFollowOptedOut: Boolean
    get() = isPlaying && viewport.userNavigationCount != followStartUserNavigationCount
