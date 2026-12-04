@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.composed
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * Transport keys while the timeline holds keyboard focus (docked, detached, or inside a loop
 * sub-composition), as keymap bindings: `Space` / `K` play or pause, `J` / `L` step to the previous /
 * next build step, `Home` / `End` jump to the start / end, `=` / `-` zoom in / out, `0` fits the view,
 * and `Delete` / `Backspace` remove the selected build or beat (the same undoable removes as the
 * context menus). Zoom, fit and build stepping apply to the master timeline only.
 *
 * [keysEnabled] is `false` while a text field has focus, so the field keeps its keys. [spaceEnabled]
 * is whether the surface itself (not one of its buttons, checkboxes or menus) holds focus: a focused
 * control keeps `Space`. Bindings take part only while their subtree has focus: apply this before the
 * surface's `focusable()`.
 */
internal fun Modifier.timelineTransportBindings(
    controller: DocumentTimelineController,
    keysEnabled: Boolean,
    spaceEnabled: Boolean,
    zoomIn: () -> Unit,
    zoomOut: () -> Unit,
    fit: () -> Unit,
    allowDelete: Boolean = true,
): Modifier = composed {
    val loop = controller.activeSubCompLoopRef()
    val master = keysEnabled && loop == null
    fun goTo(atStart: Boolean) {
        val openLoop = controller.activeSubCompLoopRef()
        if (openLoop != null) {
            controller.scrubLoopSubComp(if (atStart) 0L else openLoop.effectivePeriodMs)
        } else {
            controller.seekToMs(if (atStart) 0 else controller.snapshot.snapshot.totalDurationMs)
        }
    }
    this
        .shortcut(StudioActions.TimelinePlayPause, enabled = keysEnabled) { controller.togglePlayback() }
        // A focused control keeps Space: the disabled binding also hides the stage's Space behind it.
        .shortcut(
            StudioActions.PlayPause,
            enabled = keysEnabled && spaceEnabled,
            blocksOuterBindings = true,
        ) { controller.togglePlayback() }
        .shortcut(StudioActions.TimelinePreviousStep, enabled = master) { controller.stepBeat(-1) }
        .shortcut(StudioActions.TimelineNextStep, enabled = master) { controller.stepBeat(+1) }
        .shortcut(StudioActions.TimelineGoToStart, enabled = keysEnabled) { goTo(atStart = true) }
        .shortcut(StudioActions.TimelineGoToEnd, enabled = keysEnabled) { goTo(atStart = false) }
        .shortcut(StudioActions.TimelineZoomIn, enabled = master, onInvoke = zoomIn)
        .shortcut(StudioActions.TimelineZoomOut, enabled = master, onInvoke = zoomOut)
        .shortcut(StudioActions.TimelineFit, enabled = master, onInvoke = fit)
        .shortcut(
            StudioActions.TimelineDelete,
            enabled = keysEnabled && allowDelete && canDeleteSelectedBuildOrBeat(controller),
        ) { deleteSelectedBuildOrBeat(controller) }
}

/** Whether the selection is a build track or beat that [deleteSelectedBuildOrBeat] can remove. */
private fun canDeleteSelectedBuildOrBeat(controller: DocumentTimelineController): Boolean {
    if (controller.store.isReadOnly) return false
    if (controller.hasMultiRowSelection) return controller.selectedBuildTracks().isNotEmpty()
    return when (controller.selection) {
        is DocumentTimelineSelection.Track ->
            controller.selectedTrackRef() is DocumentTimelineTrackRef.SlideBuildTrack
        is DocumentTimelineSelection.BeatHeader -> true
        else -> false
    }
}

/**
 * Removes the selected build track or beat, like their context menus; `false` when nothing removable
 * is selected. Removing a build keeps its element selected (#170). With several rows selected it
 * removes every selected animation in one undo step.
 */
private fun deleteSelectedBuildOrBeat(controller: DocumentTimelineController): Boolean {
    if (controller.store.isReadOnly) return false
    if (controller.hasMultiRowSelection) return controller.deleteSelectedBuilds()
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
 * [timelineTransportBindings] for a timeline window root that holds focus itself, zooming about the
 * view's centre. The docked root also wraps the stage, so it never deletes: removing a build or beat
 * needs focus inside the timeline panel. [keysEnabled] should include whether the root itself is
 * focused, so the stage and the panel keep their own keys.
 */
internal fun Modifier.timelineRootTransportBindings(
    controller: DocumentTimelineController,
    keysEnabled: Boolean,
    surface: TimelineSurface,
): Modifier {
    val viewport = controller.viewport
    fun zoom(factor: Float) {
        viewport.markSurfaceActive(surface)
        viewport.zoomBy(factor = factor, anchorX = viewport.viewportWidthPx(surface) / 2f, surface = surface)
    }
    return timelineTransportBindings(
        controller = controller,
        keysEnabled = keysEnabled,
        spaceEnabled = true,
        zoomIn = { zoom(1.4f) },
        zoomOut = { zoom(0.7f) },
        fit = {
            viewport.markSurfaceActive(surface)
            controller.fitCurrentScope(surface)
        },
        allowDelete = false,
    )
}

/**
 * Timeline commands that work anywhere in the timeline panel: Animation Painter's copy and paste of
 * the inspected element's builds (`⇧⌘C` / `⇧⌘V`, not while a text field has focus) and focusing the
 * track filter (`⌘F` / `Ctrl+F`, also from a text field).
 */
internal fun Modifier.timelinePanelCommandBindings(
    controller: DocumentTimelineController,
    textInputHasFocus: Boolean,
    onFindTrack: () -> Unit,
): Modifier = this
    .shortcut(StudioActions.TimelineCopyBuilds, enabled = !textInputHasFocus) { controller.copyBuildsOfInspectedNode() }
    .shortcut(StudioActions.TimelinePasteBuilds, enabled = !textInputHasFocus) { controller.pasteBuildsOntoInspectedNode() }
    .shortcut(StudioActions.TimelineFindTrack, onInvoke = onFindTrack)

/**
 * `Space` as play / pause on a focused track row: rows are focusable clickables, so a plain `Space`
 * would otherwise "click" the row again (`Enter` still selects it). Apply it before the row's clickable.
 */
internal fun Modifier.trackRowSpaceBinding(controller: DocumentTimelineController): Modifier =
    shortcut(StudioActions.PlayPause) { controller.togglePlayback() }

/**
 * A timeline window root's keys: the transport keys while the root itself holds focus (during
 * playback, or after the clicked control goes away, it is the timeline's focus target), and Animation
 * Painter's copy and paste of builds and the timeline's [timelineCancelBinding] anywhere below it, the
 * stage included when docked. [keysEnabled] is `false` while authoring is off or a text field has focus.
 */
internal fun Modifier.timelineRootCommandBindings(
    controller: DocumentTimelineController,
    keysEnabled: Boolean,
    rootIsFocused: Boolean,
    surface: TimelineSurface,
): Modifier = this
    .timelineCancelBinding(controller, keysEnabled)
    .shortcut(StudioActions.TimelineCopyBuilds, enabled = keysEnabled) { controller.copyBuildsOfInspectedNode() }
    .shortcut(StudioActions.TimelinePasteBuilds, enabled = keysEnabled) { controller.pasteBuildsOntoInspectedNode() }
    .timelineRootTransportBindings(controller, keysEnabled = keysEnabled && rootIsFocused, surface = surface)

/**
 * `Esc` ([StudioActions.Cancel]) in the timeline: cancels a drag, then leaves an open loop, then
 * clears the timeline selection. Enabled only while there is one of those to cancel, so otherwise
 * the next binding of the Escape chain gets the key. [keysEnabled] is `false` while a text field has
 * focus (the field cancels its own edit).
 */
internal fun Modifier.timelineCancelBinding(controller: DocumentTimelineController, keysEnabled: Boolean): Modifier =
    shortcut(
        StudioActions.Cancel,
        enabled = keysEnabled && (
            controller.hasActiveGesture ||
                controller.activeSubCompLoopId != null ||
                controller.selection != DocumentTimelineSelection.None
            ),
    ) { controller.handleShortcut(Key.Escape) }

/** `⌘Z` / `⇧⌘Z` undo and redo through [DocumentTimelineController.performUndo] and [DocumentTimelineController.performRedo]. */
internal fun Modifier.timelineUndoBindings(controller: DocumentTimelineController, keysEnabled: Boolean): Modifier = this
    .shortcut(StudioActions.Undo, enabled = keysEnabled) { controller.performUndo() }
    .shortcut(StudioActions.Redo, enabled = keysEnabled) { controller.performRedo() }
