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
 * Transport keys while the timeline holds keyboard focus (docked, detached, or inside a loop
 * sub-composition): `Space` / `K` play or pause, `J` / `L` step to the previous / next build step,
 * `Home` / `End` jump to the start / end, `=` / `-` zoom in / out, `0` fits the view, and
 * `Delete` / `Backspace` remove the selected build or beat (the same undoable removes as the context
 * menus). Zoom, fit and build stepping apply to the master timeline only.
 *
 * Runs in the bubble phase so focused controls (buttons, fields, curve handles) act first, and
 * yields to text input. Modifier chords are left to the menus and other handlers.
 */
internal fun handleTimelineTransportKey(
    controller: DocumentTimelineController,
    event: KeyEvent,
    textInputHasFocus: Boolean,
    zoomIn: () -> Unit,
    zoomOut: () -> Unit,
    fit: () -> Unit,
    allowDelete: Boolean = true,
): Boolean {
    if (event.type != KeyEventType.KeyDown || textInputHasFocus) return false
    if (event.isCtrlPressed || event.isMetaPressed || event.isAltPressed) return false
    val loop = controller.activeSubCompLoopRef()
    // `+` is Shift+`=` on many layouts, so Shift is allowed for zoom in only.
    if (event.isShiftPressed && event.key != Key.Equals && event.key != Key.Plus) return false
    when (event.key) {
        Key.Spacebar, Key.K -> controller.togglePlayback()
        Key.J, Key.L -> {
            if (loop != null) return false
            controller.stepBeat(if (event.key == Key.J) -1 else +1)
        }
        Key.MoveHome, Key.MoveEnd -> {
            val atStart = event.key == Key.MoveHome
            if (loop != null) {
                controller.scrubLoopSubComp(if (atStart) 0L else loop.effectivePeriodMs)
            } else {
                controller.seekToMs(if (atStart) 0 else controller.snapshot.snapshot.totalDurationMs)
            }
        }
        Key.Equals, Key.Plus, Key.NumPadAdd -> if (loop == null) zoomIn() else return false
        Key.Minus, Key.NumPadSubtract -> if (loop == null) zoomOut() else return false
        Key.Zero, Key.NumPad0 -> if (loop == null) fit() else return false
        Key.Delete, Key.Backspace -> return allowDelete && deleteSelectedBuildOrBeat(controller)
        else -> return false
    }
    return true
}

/**
 * Removes the selected build track or beat, like their context menus; `false` when nothing removable
 * is selected. Removing a build keeps its element selected (#170).
 */
private fun deleteSelectedBuildOrBeat(controller: DocumentTimelineController): Boolean {
    if (controller.store.isReadOnly) return false
    when (val selection = controller.selection) {
        is DocumentTimelineSelection.Track -> {
            val ref = controller.selectedTrackRef() as? DocumentTimelineTrackRef.SlideBuildTrack ?: return false
            controller.deleteBuild(ref.slideId, ref.nodeId, ref.buildIndex)
        }
        is DocumentTimelineSelection.BeatHeader -> return controller.deleteBeat(selection.slideId, selection.beatIndex)
        else -> return false
    }
    return true
}

/**
 * `Space` as play / pause on a focused track row: rows are focusable clickables, so a plain `Space`
 * would otherwise "click" the row again (`Enter` still selects it). Both key-down and key-up are consumed.
 */
internal fun handleTrackRowSpace(controller: DocumentTimelineController, event: KeyEvent, textInputHasFocus: Boolean): Boolean {
    if (event.key != Key.Spacebar || textInputHasFocus) return false
    if (event.isCtrlPressed || event.isMetaPressed || event.isAltPressed || event.isShiftPressed) return false
    if (event.type == KeyEventType.KeyDown) controller.togglePlayback()
    return true
}

/**
 * [handleTimelineTransportKey] for a timeline window root that holds focus itself, zooming about the
 * view's centre. The docked root also wraps the stage, so it never deletes: removing a build or beat
 * needs focus inside the timeline panel.
 */
internal fun handleRootTransportKey(
    controller: DocumentTimelineController,
    event: KeyEvent,
    textInputHasFocus: Boolean,
    surface: TimelineSurface,
): Boolean {
    val viewport = controller.viewport
    fun zoom(factor: Float) {
        viewport.markSurfaceActive(surface)
        viewport.zoomBy(factor = factor, anchorX = viewport.viewportWidthPx(surface) / 2f, surface = surface)
    }
    return handleTimelineTransportKey(
        controller = controller,
        event = event,
        textInputHasFocus = textInputHasFocus,
        zoomIn = { zoom(1.4f) },
        zoomOut = { zoom(0.7f) },
        fit = {
            viewport.markSurfaceActive(surface)
            controller.fitCurrentScope(surface)
        },
        allowDelete = false,
    )
}
