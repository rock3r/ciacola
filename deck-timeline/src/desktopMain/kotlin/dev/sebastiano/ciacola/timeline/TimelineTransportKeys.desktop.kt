@file:OptIn(ExperimentalJewelApi::class, ExperimentalComposeUiApi::class)

package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.node.currentValueOf
import dev.sebastiano.ciacola.ui.shortcut.ObservedShortcut
import dev.sebastiano.ciacola.ui.shortcut.PlayheadKeyFocus
import dev.sebastiano.ciacola.ui.shortcut.PlayheadKeyScope
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.observedShortcuts
import dev.sebastiano.ciacola.ui.shortcut.showsPopupWindow
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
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
 * control keeps `Space`, and with [blockOuterSpace] the window's own `Space` ([playheadKeyBindings])
 * does not take it either. Bindings take part only while their subtree has focus: apply this before the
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
    blockOuterSpace: Boolean = true,
): Modifier = observedShortcuts(
    TransportBindings,
    TimelineTransportKeys(controller, keysEnabled, spaceEnabled, zoomIn, zoomOut, fit, allowDelete, blockOuterSpace),
)

/**
 * The inputs of [timelineTransportBindings]. The bindings read the open loop and the selection
 * themselves, in their nodes, so an edit or a save does not recompose the Timeline panel (#229).
 */
private data class TimelineTransportKeys(
    val controller: DocumentTimelineController,
    val keysEnabled: Boolean,
    val spaceEnabled: Boolean,
    val zoomIn: () -> Unit,
    val zoomOut: () -> Unit,
    val fit: () -> Unit,
    val allowDelete: Boolean,
    val blockOuterSpace: Boolean,
) {
    val master: Boolean get() = keysEnabled && controller.activeSubCompLoopRef() == null
}

private val TransportBindings: List<ObservedShortcut<TimelineTransportKeys>> = listOf(
    // Play and pause act once per press; the steps and the zoom repeat while their key is held.
    ObservedShortcut(
        StudioActions.TimelinePlayPause,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.keysEnabled },
    ) { it.controller.togglePlayback() },
    // A focused control keeps Space: the disabled binding also hides the window's Space behind it.
    ObservedShortcut(
        StudioActions.PlayPause,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        blocksOuterBindings = { it.blockOuterSpace },
        enabled = { it.keysEnabled && it.spaceEnabled },
    ) { it.controller.togglePlayback() },
    ObservedShortcut(StudioActions.TimelinePreviousStep, enabled = { it.master }) { it.controller.stepBeat(-1) },
    ObservedShortcut(StudioActions.TimelineNextStep, enabled = { it.master }) { it.controller.stepBeat(+1) },
    ObservedShortcut(StudioActions.TimelineGoToStart, enabled = { it.keysEnabled }) {
        it.controller.goToTimelineEdge(atStart = true)
    },
    ObservedShortcut(StudioActions.TimelineGoToEnd, enabled = { it.keysEnabled }) {
        it.controller.goToTimelineEdge(atStart = false)
    },
    ObservedShortcut(StudioActions.TimelineZoomIn, enabled = { it.master }) { it.zoomIn() },
    ObservedShortcut(StudioActions.TimelineZoomOut, enabled = { it.master }) { it.zoomOut() },
    ObservedShortcut(StudioActions.TimelineFit, enabled = { it.master }) { it.fit() },
    // An open loop's timeline does not show the selected animation or Build Step. Once per press: after a
    // Build Step goes, the one that takes its place is selected.
    ObservedShortcut(
        StudioActions.TimelineDelete,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.master && it.allowDelete && canDeleteSelectedBuildOrBeat(it.controller) },
    ) { deleteSelectedBuildOrBeat(it.controller) },
)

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
        viewport.animated(surface) { zoomBy(factor = factor, anchorX = viewportWidthPx(surface) / 2f, surface = surface) }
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
        // The root wraps the stage and the panels: when one of them has focus, this binding is off
        // and the window's playhead binding decides.
        blockOuterSpace = false,
    )
}

/** Moves the playhead to the start or the end of the timeline, or of the open loop sub-composition. Playback stops there. */
internal fun DocumentTimelineController.goToTimelineEdge(atStart: Boolean) {
    val openLoop = activeSubCompLoopRef()
    if (openLoop != null) {
        isPlaying = false
        scrubLoopSubComp(if (atStart) 0L else openLoop.effectivePeriodMs)
    } else {
        seekToMs(if (atStart) 0 else snapshot.snapshot.totalDurationMs)
    }
}

/**
 * A window's playhead keys ([PlayheadKeyScope.Actions]), applied once at the window's focus root:
 * `←` / `→` and `J` / `L` step the playhead one build step, `Space` and `K` play or pause, and
 * `Home` / `End` go to the start and the end. Each one is on where [PlayheadKeyScope.allows] it for
 * [focus], and while [enabled] (the window is in Edit mode, with no Overview open).
 *
 * Surfaces with their own binding for one of these keys (the timeline panel, a track row) are
 * nearer, so theirs wins while they have focus. The steps stay with the master timeline: inside an
 * open loop sub-composition they are off. `Space` and `K` play and pause whether the timeline tracks
 * are open or collapsed, and never fall through to slide stepping.
 */
fun Modifier.playheadKeyBindings(
    controller: DocumentTimelineController,
    focus: PlayheadKeyFocus,
    enabled: Boolean,
): Modifier = playheadKeyBindings(FixedPlayheadKeys(controller, focus, enabled))

/**
 * [playheadKeyBindings] for a window whose focus and enablement come from state: each binding reads
 * [PlayheadKeySource.focus] and [PlayheadKeySource.enabled] in its node, so a change updates the
 * binding without recomposing the window. [source] should compare by value, so a recomposition with
 * an equal source keeps the nodes as they are.
 */
fun Modifier.playheadKeyBindings(source: PlayheadKeySource): Modifier = observedShortcuts(PlayheadBindings, source)

/** Where the playhead keys of [playheadKeyBindings] act, and whether they are on. */
interface PlayheadKeySource {
    /** The timeline the keys move. */
    val controller: DocumentTimelineController

    /** Where the keyboard is now. Read from Compose state. */
    fun focus(): PlayheadKeyFocus

    /** Whether the keys are on now (the window is in Edit mode, with no Overview open). */
    fun enabled(): Boolean
}

private data class FixedPlayheadKeys(
    override val controller: DocumentTimelineController,
    private val focus: PlayheadKeyFocus,
    private val enabled: Boolean,
) : PlayheadKeySource {
    override fun focus(): PlayheadKeyFocus = focus

    override fun enabled(): Boolean = enabled
}

private fun playheadBinding(
    action: JewelAction,
    needsMaster: Boolean = false,
    repeatPolicy: ShortcutRepeatPolicy = ShortcutRepeatPolicy.RepeatWhileHeld,
    run: (DocumentTimelineController) -> Unit,
) = ObservedShortcut<PlayheadKeySource>(
    action,
    repeatPolicy = repeatPolicy,
    enabled = { source ->
        source.enabled() && PlayheadKeyScope.allows(action, source.focus()) &&
            (!needsMaster || source.controller.activeSubCompLoopRef() == null)
    },
) { source ->
    // A native popup does not always take the keyboard as it opens, so its keys can still
    // arrive here. Then the binding takes the key and does nothing: neither the playhead nor
    // the stage's own slide stepping moves under an open menu.
    val window = currentValueOf(LocalAwtWindow)
    val now = source.focus().copy(popupOpen = window?.showsPopupWindow() == true)
    if (PlayheadKeyScope.allows(action, now)) run(source.controller)
}

private val PlayheadBindings: List<ObservedShortcut<PlayheadKeySource>> = listOf(
    playheadBinding(StudioActions.PlayheadPreviousStep, needsMaster = true) { it.stepBeat(-1) },
    playheadBinding(StudioActions.PlayheadNextStep, needsMaster = true) { it.stepBeat(+1) },
    playheadBinding(StudioActions.TimelinePreviousStep, needsMaster = true) { it.stepBeat(-1) },
    playheadBinding(StudioActions.TimelineNextStep, needsMaster = true) { it.stepBeat(+1) },
    playheadBinding(StudioActions.TimelineGoToStart) { it.goToTimelineEdge(atStart = true) },
    playheadBinding(StudioActions.TimelineGoToEnd) { it.goToTimelineEdge(atStart = false) },
    playheadBinding(StudioActions.PlayPause, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { it.togglePlayback() },
    playheadBinding(StudioActions.TimelinePlayPause, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { it.togglePlayback() },
)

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
 * A timeline window root's keys: the transport keys while the root itself holds focus (during
 * playback, or after the clicked control goes away, it is the timeline's focus target), and Animation
 * Painter's copy and paste of builds and the timeline's [timelineCancelBinding] anywhere below it, the
 * stage included when docked. [keysEnabled] is `false` while authoring is off or a text field has focus.
 * [previewPlaysOnce] comes from [rememberPlayOncePreviewPlaying]: a preview can play with nothing
 * selected in the timeline, for example after Undo removed the animation it plays.
 */
internal fun Modifier.timelineRootCommandBindings(
    controller: DocumentTimelineController,
    keysEnabled: Boolean,
    rootIsFocused: Boolean,
    surface: TimelineSurface,
    previewPlaysOnce: Boolean = false,
): Modifier = this
    .timelineCancelBinding(controller, keysEnabled, previewPlaysOnce)
    .shortcut(StudioActions.TimelineCopyBuilds, enabled = keysEnabled) { controller.copyBuildsOfInspectedNode() }
    .shortcut(StudioActions.TimelinePasteBuilds, enabled = keysEnabled) { controller.pasteBuildsOntoInspectedNode() }
    .timelineRootTransportBindings(controller, keysEnabled = keysEnabled && rootIsFocused, surface = surface)

/**
 * `Esc` ([StudioActions.Cancel]) in the timeline: one step of [cancelInnermost]. Enabled only while
 * there is something to cancel, so otherwise the next binding of the Escape chain gets the key. It
 * acts once per press, like every step of that chain, so a held Esc never walks on to the next step.
 * [keysEnabled] is `false` while a text field has focus (the field cancels its own edit).
 * [previewPlaysOnce] comes from [rememberPlayOncePreviewPlaying].
 */
internal fun Modifier.timelineCancelBinding(
    controller: DocumentTimelineController,
    keysEnabled: Boolean,
    previewPlaysOnce: Boolean = false,
): Modifier =
    shortcut(
        StudioActions.Cancel,
        enabled = keysEnabled && (
            controller.hasActiveGesture ||
                previewPlaysOnce ||
                controller.activeSubCompLoopId != null ||
                controller.selection != DocumentTimelineSelection.None
            ),
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
    ) { controller.cancelInnermost() }

/**
 * Ends the innermost thing in progress, one per call: cancels a drag, else stops a play-once stage
 * preview (before anything is deselected), else leaves an open loop, else clears the timeline
 * selection. Returns `false` when there was nothing to end.
 */
internal fun DocumentTimelineController.cancelInnermost(): Boolean {
    if (cancelActiveGesture()) return true
    if (stopPlayOncePreview()) return true
    if (activeSubCompLoopId != null) {
        exitLoopSubComp()
        return true
    }
    if (selection != DocumentTimelineSelection.None) {
        clearSelection()
        return true
    }
    return false
}

/** `⌘Z` / `⇧⌘Z` undo and redo through [DocumentTimelineController.performUndo] and [DocumentTimelineController.performRedo]. */
internal fun Modifier.timelineUndoBindings(controller: DocumentTimelineController, keysEnabled: Boolean): Modifier = this
    .shortcut(StudioActions.Undo, enabled = keysEnabled) { controller.performUndo() }
    .shortcut(StudioActions.Redo, enabled = keysEnabled) { controller.performRedo() }
