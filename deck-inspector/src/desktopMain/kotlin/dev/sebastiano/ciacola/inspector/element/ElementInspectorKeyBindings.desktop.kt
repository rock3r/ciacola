@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.Modifier
import dev.sebastiano.ciacola.ui.shortcut.StageNudge
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * `Esc` ([StudioActions.Cancel]) for the element inspector: one step of [cancelInnermost]. Enabled only
 * while there is something to cancel, so otherwise the next binding of the Escape chain gets the key.
 * It acts once per press, like every step of that chain, so a held Esc never walks on to the next step.
 */
internal fun Modifier.elementCancelBinding(
    controller: DocumentElementInspectorController,
    enabled: Boolean = true,
    hasSomethingToCancel: Boolean = controller.hasSomethingToCancel(),
): Modifier =
    shortcut(
        StudioActions.Cancel,
        enabled = enabled && hasSomethingToCancel,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
    ) { controller.cancelInnermost() }

/**
 * Ends the innermost thing in progress, one per call: saves an open inline text edit (only the
 * editor's own Esc or Cancel discards it), else cancels a gesture or a marquee, else a stage drag preview, else
 * clears the selection. Returns `false` when there was nothing to end.
 */
internal fun DocumentElementInspectorController.cancelInnermost(): Boolean {
    if (inlineEditingNodeId != null) {
        saveInlineTextEdit()
        return true
    }
    if (cancelGesture() || StageMarquees.cancel()) return true
    if (dragPreviewNodeId != null) {
        cancelStageDragPreview()
        return true
    }
    if (selectedNodeId != null) {
        selectNode(null)
        return true
    }
    return false
}

/**
 * Whether `Esc` has a gesture, an inline edit, a drag, a marquee or a selection to end. It reads every snapshot
 * input before it combines them: the root derives this flag, and a derived state that stops at a
 * plain field keeps no subscription and never updates again (#229).
 */
internal fun DocumentElementInspectorController.hasSomethingToCancel(): Boolean {
    val openTransaction = hasActiveTransaction
    val inlineEditing = inlineEditingNodeId != null
    val dragPreview = dragPreviewNodeId != null
    val marquee = StageMarquees.isDragging
    val selected = selectedNodeId != null
    return openTransaction || inlineEditing || dragPreview || marquee || selected
}

/**
 * The element inspector pane's keys: [elementCancelBinding] and `⌘A` / `Ctrl+A` to select everything
 * on the slide (not while a text field has focus). Arrow nudges belong to the stage alone (#324).
 */
internal fun Modifier.elementInspectorPaneBindings(
    controller: DocumentElementInspectorController,
    hasSomethingToCancel: Boolean = controller.hasSomethingToCancel(),
): Modifier = this
    .elementCancelBinding(controller, hasSomethingToCancel = hasSomethingToCancel)
    .shortcut(
        StudioActions.SelectAllElements,
        enabled = !controller.textInputHasFocus && controller.inlineEditingNodeId == null,
    ) { controller.selectAllOnCurrentSlide() }

/**
 * The stage authoring keys of a [DocumentStageDirectEditOverlay] that owns them, as keymap bindings:
 * `Enter` edits the selected text, the arrows nudge the selection (by 10 with `Shift` or `Alt`, by 25
 * with both), `⌘A` selects everything on the slide, cut, copy, paste, duplicate, delete, bring forward,
 * send backward, bring to front and send to back (while [stageFocused]), `⇧⌘A` adds an animation, the text
 * toolbar keys ([stageTextToolbarBindings]), undo and redo, and `Esc`.
 *
 * [enabled] is `false` while a text field or a keyboard specimen holds the keyboard. Studio's Story
 * window binds the same keys with its own state (`studioStageBindings`), so its overlay does not own them.
 */
internal fun Modifier.elementStageBindings(
    controller: DocumentElementInspectorController,
    enabled: Boolean,
    stageFocused: Boolean,
    allowInlineEnter: Boolean,
): Modifier {
    val typing = controller.textInputHasFocus || controller.inlineEditingNodeId != null
    val free = enabled && !typing
    val arrange = free && stageFocused
    val hasSelection = controller.selectedNodeIds.isNotEmpty()
    // Derived: a Timeline bar drag edits the slide and opens a transaction on every move, and its first
    // move marks a saved deck unsaved (see StageChromeReads).
    val reads = controller.stageChromeReads
    val writable = !reads.isReadOnly.value

    fun Modifier.arrange(action: JewelAction, enabledFor: Boolean, block: () -> Unit): Modifier =
        shortcut(action, enabled = arrange && enabledFor, onInvoke = block)

    var bindings = this
        .elementCancelBinding(controller, enabled, reads.hasSomethingToCancel.value)
        .shortcut(StudioActions.SelectAllElements, enabled = free) { controller.selectAllOnCurrentSlide() }
        // Once per press: a held Enter must not commit the editor it opens, nor reopen it after a commit.
        .shortcut(
            StudioActions.EditText,
            enabled = free && allowInlineEnter && (reads.canStartInlineEdit.value || StageTextToolbarKeys.canExplainReadOnly(controller)),
            repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        ) {
            // A read-only deck does not edit: Enter shows why, on the text.
            if (!controller.startInlineEditForSelection()) StageTextToolbarKeys.explainReadOnly(controller)
        }
        .arrange(StudioActions.DeleteElements, hasSelection) { DocumentElementArrangeOps.deleteSelectedNodes(controller) }
        .arrange(StudioActions.CutElements, hasSelection) { DocumentElementArrangeOps.cutSelectedNodes(controller) }
        .arrange(StudioActions.CopyElements, hasSelection) { DocumentElementArrangeOps.copySelectedNodes(controller) }
        .arrange(StudioActions.PasteElements, writable) { DocumentElementArrangeOps.pasteNodes(controller) }
        .arrange(StudioActions.DuplicateElements, hasSelection) { DocumentElementArrangeOps.duplicateSelectedNodes(controller) }
        .arrange(StudioActions.BringElementsForward, hasSelection) {
            DocumentElementArrangeOps.bringSelectedNodesForward(controller)
        }
        .arrange(StudioActions.SendElementsBackward, hasSelection) {
            DocumentElementArrangeOps.sendSelectedNodesBackward(controller)
        }
        .arrange(StudioActions.BringElementsToFront, hasSelection) {
            DocumentElementArrangeOps.bringSelectedNodesToFront(controller)
        }
        .arrange(StudioActions.SendElementsToBack, hasSelection) {
            DocumentElementArrangeOps.sendSelectedNodesToBack(controller)
        }
        .arrange(
            StudioActions.AddAnimation,
            writable && controller.selectedNodeId != null &&
                DocumentElementArrangeOps.hostCallbacksFor(controller)?.onAddAnimation != null,
        ) {
            val id = controller.selectedNodeId
            if (id != null) DocumentElementArrangeOps.hostCallbacksFor(controller)?.onAddAnimation?.invoke(id)
        }
        .stageTextToolbarBindings(controller, enabled = free)
        .shortcut(StudioActions.Undo, enabled = free) { controller.performUndo() }
        .shortcut(StudioActions.Redo, enabled = free) { controller.performRedo() }
    val nudges = free && reads.canNudge.value
    for (nudge in StudioActions.Nudges) {
        bindings = bindings.shortcut(nudge.action, enabled = nudges) {
            val step = when (nudge.size) {
                StageNudge.Size.Small -> StageArrangeMath.nudgeStep(isAltPressed = false, isShiftPressed = false)
                StageNudge.Size.Medium -> StageArrangeMath.nudgeStep(isAltPressed = false, isShiftPressed = true)
                StageNudge.Size.Large -> StageArrangeMath.nudgeStep(isAltPressed = true, isShiftPressed = true)
            }
            controller.nudgeSelectedNodes(nudge.direction.dx * step, nudge.direction.dy * step)
        }
    }
    return bindings
}
