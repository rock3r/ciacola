@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import dev.sebastiano.ciacola.inspector.element.StageMarquees
import dev.sebastiano.ciacola.timeline.clearMotionPathPointSelection
import dev.sebastiano.ciacola.timeline.hasMotionPathPointSelection
import dev.sebastiano.ciacola.ui.NumberFieldScrubs
import dev.sebastiano.ciacola.ui.shortcut.ObservedShortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioFocusRegion
import dev.sebastiano.ciacola.ui.shortcut.observedShortcut
import kotlinx.coroutines.flow.collectLatest
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy

/**
 * The one Esc and focus rule of the Story window (#513), as written in the `ciacola-ux` skill. Each
 * Esc press takes the first step that has something to do, and only that step:
 * 1. A focused text field or editor keeps Esc for itself (it reverts, cancels or leaves).
 * 2. Close the newest temporary surface: a popup or dialog (each handles Esc in its own window,
 *    the Deck Theme and Insights settings dialogs included), or the Issues dock or the warm-up
 *    notice while it has focus.
 *    The stage then gets the keyboard ([closeNewestTemporarySurface]).
 * 3. Cancel a gesture: a drag on the stage, in the timeline or in the inspector ([cancelGestureForEscape]).
 * 4. Clear the whole selection in one press: every selected element and timeline row ([clearWholeSelection]).
 * 5. Leave Present or Review for Edit, or close the Overview. Edit stops at step 4.
 *
 * [studioStageBindings] binds steps 2 to 5 as [StudioActions.Cancel],
 * and [closeFocusedSurfaceOnEscape] binds step 2 again on the docked Issues tab, which sits inside the
 * timeline window: it must close before the timeline's own Esc clears the timeline selection.
 */
internal object StudioEscapeChain

/** The side panels that take the keyboard when opened with the keyboard (see [togglePanelByKeyboard]). */
internal enum class StudioPanel { DeckTheme, Issues, Inspector }

/**
 * Whether Esc step 2 has a temporary surface to close in the Story window: the Issues dock or the
 * presentation warm-up notice while it has focus. The Deck Theme and Insights settings dialogs are
 * modal windows that handle Esc in their own window, so the Story window never sees that Esc.
 */
internal val StudioWorkspaceController.hasTemporarySurfaceToClose: Boolean
    get() = (issuesDockOpen && issuesDockHasFocus) || warmUpNoticeHasFocus

/**
 * Esc step 2: closes the warm-up notice or the Issues dock, whichever has focus. Without focus each
 * stays open, so Esc on the stage never closes it from afar. The stage then gets the keyboard.
 */
internal fun StudioWorkspaceController.closeNewestTemporarySurface(): Boolean {
    if (!hasTemporarySurfaceToClose) return false
    if (warmUpNoticeHasFocus) {
        warmUpNoticeHasFocus = false
        dismissWarmUpNotice?.invoke()
    } else {
        closeIssuesDock()
    }
    pendingPanelFocus = null
    restoreStageFocusSettled()
    return true
}

private val CloseFocusedSurface = ObservedShortcut<StudioWorkspaceController>(
    StudioActions.Cancel,
    repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
    enabled = { it.hasTemporarySurfaceToClose && !it.isTextInputActiveProvider() },
) { it.closeNewestTemporarySurface() }

/** Binds Esc step 2 on a surface that is nested inside a panel with an Esc binding of its own. */
internal fun Modifier.closeFocusedSurfaceOnEscape(workspace: StudioWorkspaceController): Modifier =
    observedShortcut(CloseFocusedSurface, workspace)

/** Closes the Issues dock, as `F8` does. */
private fun StudioWorkspaceController.closeIssuesDock() {
    issuesDockOpen = false
    issuesDockHasFocus = false
}

/** Whether Esc step 3 has a gesture to cancel: a drag anywhere, the stage's drag preview or its marquee. */
internal val StudioWorkspaceController.hasGestureToCancel: Boolean
    get() = NumberFieldScrubs.isScrubbing ||
        StageMarquees.isDragging ||
        store.hasOpenTransaction ||
        timelineController.hasActiveGesture ||
        elementController.hasActiveTransaction ||
        themeController.hasActiveTransaction ||
        elementController.dragPreviewNodeId != null

/**
 * Esc step 3: cancels every active gesture, the stage's drag preview and its marquee. A numeric field's label
 * scrub also stops, so the rest of its drag changes nothing ([cancelAnyActiveGestureImpl]).
 */
internal fun StudioWorkspaceController.cancelGestureForEscape() {
    StageMarquees.cancel()
    elementController.cancelStageDragPreview()
    cancelAnyActiveGesture()
}

/** Whether Esc step 4 has a selection to clear: stage elements, timeline rows or a motion path point. */
internal val StudioWorkspaceController.hasSelectionToClear: Boolean
    get() = elementController.selectedNodeIds.isNotEmpty() || elementController.selectedNodeId != null ||
        timelineController.hasMotionPathPointSelection

/** Esc step 4: clears every selected element, the timeline rows that follow them and the path point, in one press. */
internal fun StudioWorkspaceController.clearWholeSelection() {
    elementController.cancelStageDragPreview()
    timelineController.clearMotionPathPointSelection()
    elementController.selectNode(null)
}

/**
 * Runs a panel's keyboard toggle ([toggle]) and keeps keyboard focus in step with it (#513): a panel
 * that opens takes focus as it appears ([rememberPanelFocusRequester]), and a toggle that closes it
 * gives the stage the keyboard, so the next Tab starts from the stage and never from a control that
 * went away. In Present the toggles show and hide side windows instead, which keep their own focus.
 */
internal fun StudioWorkspaceController.togglePanelByKeyboard(panel: StudioPanel, toggle: () -> Unit) {
    if (mode == StudioMode.Present) {
        toggle()
        return
    }
    val wasOpen = isPanelOpen(panel)
    toggle()
    val open = isPanelOpen(panel)
    when {
        open == wasOpen -> Unit
        // The Deck Theme dialog is a window of its own and takes the keyboard itself.
        open && panel == StudioPanel.DeckTheme -> Unit
        open -> pendingPanelFocus = panel
        else -> {
            pendingPanelFocus = null
            restoreStageFocusSettled()
        }
    }
}

private fun StudioWorkspaceController.isPanelOpen(panel: StudioPanel): Boolean = when (panel) {
    StudioPanel.DeckTheme -> themeSheetOpen
    StudioPanel.Issues -> issuesDockOpen
    StudioPanel.Inspector -> isInspectorVisible
}

/** A panel container's focus: its [requester] and whether focus is inside it now. */
internal class PanelFocus {
    val requester: FocusRequester = FocusRequester()
    var hasFocus: Boolean by mutableStateOf(false)
}

/**
 * The focus of a [panel]'s container (see [panelFocusContainer]): when the panel was opened with
 * the keyboard, or [always], its first control takes focus once the panel is laid out. It asks again
 * for a few frames if something else takes focus back while the window settles.
 */
@Composable
internal fun rememberPanelFocusRequester(
    workspace: StudioWorkspaceController,
    panel: StudioPanel,
    always: Boolean = false,
): PanelFocus {
    val focus = remember { PanelFocus() }
    var firstRun by remember { mutableStateOf(true) }
    val pending = workspace.pendingPanelFocus == panel
    // Runs as the panel appears, and again whenever the panel is asked for focus while it is open
    // (for example, when Esc closes a newer surface above it).
    LaunchedEffect(workspace, panel, pending) {
        val asked = pending || (always && firstRun)
        firstRun = false
        if (!asked) return@LaunchedEffect
        var settled = 0
        // Until focus has stayed in the panel for a few frames, or the tries run out.
        for (frame in 0 until PANEL_FOCUS_FRAMES) {
            withFrameNanos {}
            if (focus.hasFocus) {
                if (++settled >= PANEL_FOCUS_SETTLED_FRAMES) break
            } else {
                settled = 0
                runCatching { focus.requester.requestFocus() }
            }
        }
        if (workspace.pendingPanelFocus == panel) workspace.pendingPanelFocus = null
    }
    return focus
}

/** A panel's container: [focus] focuses its first control, and Tab walks inside it. */
internal fun Modifier.panelFocusContainer(focus: PanelFocus): Modifier =
    onFocusChanged { focus.hasFocus = it.hasFocus }.focusRequester(focus.requester).focusGroup()

/**
 * Whether something in the Story window other than the stage holds the keyboard and must keep it: a
 * text field, a popup, Studio chrome, a stage HUD, an authoring control or the Overview. The slide
 * surface around the stage and the window's focus fallbacks do not count: they show no focus, and
 * the stage's own keys do not work from them.
 */
internal val StudioWorkspaceController.isControlFocused: Boolean
    get() = isTextInputActiveProvider() || chromeHasFocus || isStageOverlayFocusedProvider() || overviewOpen ||
        timelineWindow?.focusOnAuthoringControl == true

/**
 * Closes the Keyboard Shortcuts dialog. The stage gets the keyboard, unless a control in the Story
 * window or an open settings dialog holds it: the Story window keeps its focus under a modal dialog.
 */
internal fun StudioWorkspaceController.closeShortcutsDialog() {
    if (!shortcutsDialogOpen) return
    shortcutsDialogOpen = false
    if (!themeSheetOpen && !insightsSettingsOpen && !isControlFocused) restoreStageFocusSettled()
}

/**
 * Gives the stage the keyboard now and again over the next frames, until it holds it: closing a
 * panel can move the stage in the layout, which drops the focus it was just given.
 */
internal fun StudioWorkspaceController.restoreStageFocusSettled() {
    onRestoreStageFocus?.invoke()
    stageFocusRequests++
}

/**
 * Whether the slide surface around the stage holds the keyboard in Edit mode. It takes it by itself each time it
 * appears, such as when a deck opens. The Story window then shows the stage as focused, but Paste, Select All and the
 * other stage keys do not work from there.
 */
private val StudioWorkspaceController.isKeyboardBesideStage: Boolean
    get() = isElementPickingEnabled && StudioFocusRegion.Stage in focusRegions.focusedRegions &&
        !isStageFocusedProvider() && !isControlFocused

/**
 * Runs [restoreStageFocusSettled]'s later tries, and gives the stage the keyboard when the slide surface around it
 * took it. Put it once in the Story window.
 */
@Composable
internal fun SettleStageFocus(workspace: StudioWorkspaceController) {
    LaunchedEffect(workspace) {
        snapshotFlow { workspace.isKeyboardBesideStage }.collectLatest { beside ->
            if (!beside) return@collectLatest
            // The control that a press opens or hits can still take the keyboard in this frame.
            withFrameNanos {}
            if (workspace.isKeyboardBesideStage) workspace.restoreStageFocusSettled()
        }
    }
    val requests = workspace.stageFocusRequests
    LaunchedEffect(requests) {
        if (requests == 0) return@LaunchedEffect
        repeat(STAGE_FOCUS_FRAMES) {
            withFrameNanos {}
            if (!workspace.isStageFocusedProvider()) workspace.onRestoreStageFocus?.invoke()
        }
    }
}

private const val PANEL_FOCUS_FRAMES = 12
private const val PANEL_FOCUS_SETTLED_FRAMES = 3
private const val STAGE_FOCUS_FRAMES = 4
