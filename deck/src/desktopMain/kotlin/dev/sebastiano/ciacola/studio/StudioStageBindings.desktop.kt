@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.Key
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.StageArrangeMath
import dev.sebastiano.ciacola.ui.shortcut.StageNudge
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.holdKeyAfterUnseenPress
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.LocalJewelShortcutHost
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * The Story window's own Studio keys, as keymap bindings: the Escape chain and the stage authoring
 * keys. Studio's window-global commands are [studioCommandBindings].
 *
 * **Escape chain.** Each step binds [StudioActions.Cancel], enabled only while it has something to
 * cancel, and the nearest enabled binding wins. From the outermost (last resort) inwards:
 * - close the open Overview; else open it while presenting full screen, or leave in-window Present;
 * - cancel a stage drag preview, then clear the stage selection;
 * - close the Theme or Insights sheet;
 * - cancel an active gesture (a drag in the timeline, on the stage or in the inspector).
 *
 * Bindings applied after this one (the presenter's curtain and quick slide jump, an entered
 * keyboard specimen) are nearer, so they come first. While the Overview is open, only the first
 * step applies, and a focused text field keeps Esc.
 *
 * **Stage authoring** (with [allowStageAuthoringShortcuts]), mostly while the stage holds focus in
 * Edit mode: `Enter` edits the selected text, the arrows nudge the selection (by 10 with `Shift`
 * or `Alt`, by 25 with both), `⌘A` selects everything on the slide, cut, copy, paste, duplicate,
 * delete, bring forward and send backward, `⇧⌘A` adds an animation, and `Space` plays or pauses
 * the timeline. In Review mode, `C` and `⌘M` pin a comment at the selection. All of them yield to a
 * focused text field and an entered keyboard specimen.
 *
 * Apply this at the Story window's fallback focus target, before its `focusable()`.
 */
fun Modifier.studioStageBindings(
    workspace: StudioWorkspaceController,
    allowStageAuthoringShortcuts: Boolean = true,
): Modifier = composed {
    val element = workspace.elementController
    val overviewOpen = workspace.overview.isVisible || workspace.overviewOpen
    val textEditing = workspace.isTextEditingActive
    val captured = workspace.isKeyboardCapturedBySpecimen
    val escapeFree = !overviewOpen && !textEditing
    val sheetOpen = workspace.themeSheetOpen || workspace.insightsSettingsOpen
    val gestureActive = workspace.store.hasOpenTransaction ||
        workspace.timelineController.hasActiveGesture ||
        element.hasActiveTransaction ||
        workspace.themeController.hasActiveTransaction
    val picking = allowStageAuthoringShortcuts && workspace.isElementPickingEnabled
    val stageFocused = workspace.isStageFocusedProvider()
    val designTab = workspace.activeTab == StudioInspectorTab.Design
    val layersFocused = element.layersTreeHasFocus
    val authoring = allowStageAuthoringShortcuts && !textEditing && !captured
    // The stage itself holds the keyboard, with no Studio chrome (or, for most keys, sheet) in the way.
    val stageFocusKeys = authoring && !overviewOpen && !workspace.chromeHasFocus && stageFocused
    val stageKeys = stageFocusKeys && !sheetOpen
    val elementKeys = authoring && picking && !layersFocused
    val hasSelection = element.selectedNodeIds.isNotEmpty()
    val writable = !workspace.store.isReadOnly
    val arrangeKeys = elementKeys && stageFocused &&
        ((!overviewOpen && !sheetOpen && !workspace.chromeHasFocus) || designTab)

    // Every step of the Escape chain acts once per press: the latch belongs to the key, so a held Esc
    // never walks on to the next step (a repeat after clearing the selection must not leave Present).
    fun Modifier.cancel(enabled: Boolean, block: () -> Unit): Modifier =
        shortcut(StudioActions.Cancel, enabled = enabled, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease, onInvoke = block)

    fun Modifier.arrange(action: JewelAction, enabled: Boolean, block: () -> Unit): Modifier =
        shortcut(action, enabled = arrangeKeys && enabled) {
            block()
            workspace.timelineController.refreshSnapshot()
        }

    // The Enter that starts an inline edit latches [StudioActions.EditText] until it is released,
    // and the editor popup, not this window, sees that release. When the edit ends any other way, that
    // stale latch is cleared, or it would swallow the next Enter. When it ends with Enter
    // (swallowNextEnterKeyUp), this window never saw that press either, and the editor hands focus
    // back to the stage, which resets the shortcut host: so its repeats are held back here
    // (holdEnter) until release. The editor's own Enter guard has no use once it is closed.
    val shortcutHost = LocalJewelShortcutHost.current
    val inlineEditing = element.inlineEditingNodeId != null
    var wasInlineEditing by remember { mutableStateOf(false) }
    var holdEnter by remember { mutableStateOf(false) }
    LaunchedEffect(inlineEditing) {
        if (wasInlineEditing && !inlineEditing) {
            if (element.swallowNextEnterKeyUp) holdEnter = true else shortcutHost?.reset()
            element.swallowNextEnterKeyUp = false
        }
        wasInlineEditing = inlineEditing
    }
    // Closing the Overview hands focus back to the stage, which resets the shortcut host and drops
    // this press's latch: hold its repeats back here instead, so they cannot reopen it.
    var holdEscape by remember { mutableStateOf(false) }

    val overview = workspace.overview
    var bindings = this
        // The end of the Escape chain, and the Overview's own Esc: it closes the open Overview (unless
        // its quick jump field is open, which keeps Esc), opens it while presenting full screen, and
        // otherwise leaves Present. Once per press: a held Esc must not toggle the Overview again, nor
        // close it after closing the quick jump field (the Overview holds that press until release).
        .shortcut(
            StudioActions.Cancel,
            enabled = !textEditing && !overview.isQuickJumpOpen && !overview.escapePressHeld &&
                (overview.isVisible || workspace.isFullscreenPresenting || workspace.mode == StudioMode.Present),
            repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        ) {
            when {
                overview.isVisible -> {
                    // Give the keyboard back to the stage first: the Overview holds focus, and if it
                    // were removed while focused, focus would leave the window's shortcut root. Either
                    // way the focus move resets the host and drops this press's latch (holdEscape).
                    holdEscape = true
                    workspace.onRestoreStageFocus?.invoke()
                    overview.close()
                }
                workspace.isFullscreenPresenting -> overview.open()
                else -> workspace.switchMode(StudioMode.Edit)
            }
        }
        .cancel(
            enabled = escapeFree && picking && designTab && !layersFocused && element.dragPreviewNodeId != null,
            block = element::cancelStageDragPreview,
        )
        .cancel(enabled = escapeFree && picking && hasSelection) { element.selectNode(null) }
        .cancel(enabled = escapeFree && sheetOpen) {
            workspace.themeSheetOpen = false
            workspace.insightsSettingsOpen = false
        }
        .cancel(enabled = escapeFree && gestureActive) { workspace.cancelAnyActiveGesture() }
        // Edit mode: Space on the stage plays or pauses the timeline (while its tracks are open)
        // instead of advancing the slide.
        .shortcut(
            StudioActions.PlayPause,
            enabled = stageFocusKeys && workspace.mode == StudioMode.Edit && !workspace.isFullscreenPresenting,
        ) {
            if (workspace.isTimelineTracksOpen) workspace.timelineController.togglePlayback()
        }
        // Once per press: the editor popup takes the keyboard, and a held Enter must not commit or reopen it.
        .shortcut(
            StudioActions.EditText,
            enabled = stageKeys && picking && !workspace.inlineEditBlockedProvider() &&
                element.canStartInlineEditForSelection(),
            repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        ) {
            // The editor popup swallows this press's repeats and release.
            if (element.startInlineEditForSelection()) element.swallowNextEnterKeyUp = true
        }
        .arrange(StudioActions.DeleteElements, hasSelection) { DocumentElementArrangeOps.deleteSelectedNodes(element) }
        .arrange(StudioActions.CutElements, hasSelection) { DocumentElementArrangeOps.cutSelectedNodes(element) }
        .arrange(StudioActions.CopyElements, hasSelection) { DocumentElementArrangeOps.copySelectedNodes(element) }
        .arrange(StudioActions.PasteElements, writable) { DocumentElementArrangeOps.pasteNodes(element) }
        .arrange(StudioActions.DuplicateElements, hasSelection) { DocumentElementArrangeOps.duplicateSelectedNodes(element) }
        .arrange(StudioActions.BringElementsForward, hasSelection) {
            DocumentElementArrangeOps.bringSelectedNodesForward(element)
        }
        .arrange(StudioActions.SendElementsBackward, hasSelection) {
            DocumentElementArrangeOps.sendSelectedNodesBackward(element)
        }
        .arrange(StudioActions.AddAnimation, writable && element.selectedNodeId != null) {
            workspace.openAddAnimationForNode(element.selectedNodeId)
        }
        .shortcut(StudioActions.SelectAllElements, enabled = elementKeys && designTab) { element.selectAllOnCurrentSlide() }
        // Review mode: pin a comment at the stage selection.
        .shortcut(
            StudioActions.PinReviewComment,
            enabled = authoring && workspace.mode == StudioMode.Review && !workspace.isFullscreenPresenting &&
                !overviewOpen && !sheetOpen && !workspace.chromeHasFocus && !workspace.isTextInputActiveProvider() &&
                workspace.onPinReviewComment != null,
        ) { workspace.onPinReviewComment?.invoke() }
    bindings = bindings
        .holdKeyAfterUnseenPress(EscapeStroke, holding = holdEscape) { holdEscape = false }
        .holdKeyAfterUnseenPress(EnterStroke, holding = holdEnter) { holdEnter = false }
        .holdKeyAfterUnseenPress(NumPadEnterStroke, holding = holdEnter) { holdEnter = false }
    // Arrow nudges move document content, so they only apply while the stage itself holds the
    // keyboard: arrows pressed after clicking the timeline belong to the timeline.
    val nudgeKeys = elementKeys && designTab && stageFocused && element.canNudgeSelection()
    for (nudge in StudioActions.Nudges) {
        bindings = bindings.shortcut(nudge.action, enabled = nudgeKeys) {
            val step = nudge.stepInStageUnits()
            element.nudgeSelectedNodes(nudge.direction.dx * step, nudge.direction.dy * step)
        }
    }
    bindings
}

private val EscapeStroke = JewelKeySequence(JewelKeyStroke(Key.Escape))
private val EnterStroke = JewelKeySequence(JewelKeyStroke(Key.Enter))
private val NumPadEnterStroke = JewelKeySequence(JewelKeyStroke(Key.NumPadEnter))

private fun StageNudge.stepInStageUnits(): Double = when (size) {
    StageNudge.Size.Small -> StageArrangeMath.nudgeStep(isAltPressed = false, isShiftPressed = false)
    StageNudge.Size.Medium -> StageArrangeMath.nudgeStep(isAltPressed = false, isShiftPressed = true)
    StageNudge.Size.Large -> StageArrangeMath.nudgeStep(isAltPressed = true, isShiftPressed = true)
}
