package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import dev.sebastiano.ciacola.ui.NumberFieldScrubs

/**
 * The one Esc and focus rule of the Story window (#513), as written in the `ciacola-ux` skill. Each
 * Esc press takes the first step that has something to do, and only that step:
 * 1. A focused text field or editor keeps Esc for itself (it reverts, cancels or leaves).
 * 2. Close the newest temporary surface: a popup or dialog (each handles Esc in its own window),
 *    the Deck Theme or Insights sheet, or the Issues dock while it has focus or when it opened after
 *    the open sheet. The surface below, or else the stage, gets the keyboard ([closeNewestTemporarySurface]).
 * 3. Cancel a gesture: a drag on the stage, in the timeline or in the inspector ([cancelGestureForEscape]).
 * 4. Clear the whole selection in one press: every selected element and timeline row ([clearWholeSelection]).
 * 5. Leave Present or Review for Edit, or close the Overview. Edit stops at step 4.
 *
 * [studioStageBindings] binds steps 2 to 5 as [dev.sebastiano.ciacola.ui.shortcut.StudioActions.Cancel],
 * and the shell's own key handler runs step 2 before any nearer binding, so a sheet closes before the
 * timeline clears its rows.
 */
internal object StudioEscapeChain

/** The side panels that take the keyboard when opened with the keyboard (see [togglePanelByKeyboard]). */
internal enum class StudioPanel { DeckTheme, Issues, Inspector }

/** Whether Esc step 2 has a temporary surface to close. */
internal val StudioWorkspaceController.hasTemporarySurfaceToClose: Boolean
    get() = isSheetOpen || (issuesDockOpen && issuesDockHasFocus)

private val StudioWorkspaceController.isSheetOpen: Boolean
    get() = themeSheetOpen || insightsSettingsOpen

/**
 * Esc step 2: closes the newest temporary surface. The Theme and Insights sheets replace each
 * other, so at most one is open, and a sheet closes wherever the focus is. The Issues dock is a
 * dock: on its own it closes only while it has focus, so Esc on the stage never closes it from
 * afar. When it opened after the open sheet, it is the newest surface and closes first.
 *
 * The keyboard then goes to the surface below, if one is still open, or else to the stage. So
 * each Esc closes one surface, newest first, and the Issues dock keeps the focus that lets Esc
 * close it next.
 */
internal fun StudioWorkspaceController.closeNewestTemporarySurface(): Boolean {
    val issuesIsNewest = issuesDockOpen && (!isSheetOpen || issuesDockOpenedOrder > sheetOpenedOrder)
    when {
        issuesIsNewest && (issuesDockHasFocus || isSheetOpen) -> closeIssuesDock()
        isSheetOpen -> {
            themeSheetOpen = false
            insightsSettingsOpen = false
        }
        else -> return false
    }
    when {
        issuesDockOpen -> pendingPanelFocus = StudioPanel.Issues
        themeSheetOpen -> pendingPanelFocus = StudioPanel.DeckTheme
        else -> {
            // The Insights sheet has no panel focus of its own, and closes on Esc from the stage.
            pendingPanelFocus = null
            restoreStageFocusSettled()
        }
    }
    return true
}

/** Closes the Issues dock, as `F8` does. */
private fun StudioWorkspaceController.closeIssuesDock() {
    issuesDockOpen = false
    issuesDockHasFocus = false
}

/** Whether Esc step 3 has a gesture to cancel: a drag anywhere, or the stage's drag preview. */
internal val StudioWorkspaceController.hasGestureToCancel: Boolean
    get() = NumberFieldScrubs.isScrubbing ||
        store.hasOpenTransaction ||
        timelineController.hasActiveGesture ||
        elementController.hasActiveTransaction ||
        themeController.hasActiveTransaction ||
        elementController.dragPreviewNodeId != null

/**
 * Esc step 3: cancels every active gesture and the stage's drag preview. A numeric field's label
 * scrub also stops, so the rest of its drag changes nothing ([cancelAnyActiveGestureImpl]).
 */
internal fun StudioWorkspaceController.cancelGestureForEscape() {
    elementController.cancelStageDragPreview()
    cancelAnyActiveGesture()
}

/** Whether Esc step 4 has a selection to clear: stage elements or timeline rows. */
internal val StudioWorkspaceController.hasSelectionToClear: Boolean
    get() = elementController.selectedNodeIds.isNotEmpty() || elementController.selectedNodeId != null

/** Esc step 4: clears every selected element and the timeline rows that follow them, in one press. */
internal fun StudioWorkspaceController.clearWholeSelection() {
    elementController.cancelStageDragPreview()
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
 * Gives the stage the keyboard now and again over the next frames, until it holds it: closing a
 * panel can move the stage in the layout, which drops the focus it was just given.
 */
internal fun StudioWorkspaceController.restoreStageFocusSettled() {
    onRestoreStageFocus?.invoke()
    stageFocusRequests++
}

/** Runs [restoreStageFocusSettled]'s later tries. Put it once in the Story window. */
@Composable
internal fun SettleStageFocus(workspace: StudioWorkspaceController) {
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
