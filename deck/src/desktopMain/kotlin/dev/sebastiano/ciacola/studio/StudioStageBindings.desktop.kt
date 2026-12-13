@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.DocumentMarkOps
import dev.sebastiano.ciacola.inspector.element.StageArrangeMath
import dev.sebastiano.ciacola.timeline.playheadKeyBindings
import dev.sebastiano.ciacola.ui.shortcut.PlayheadKeyFocus
import dev.sebastiano.ciacola.ui.shortcut.StageNudge
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioCommandGate
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * The Story window's own Studio keys, as keymap bindings: the Escape chain and the stage authoring
 * keys. Studio's window-global commands are [studioCommandBindings].
 *
 * **Escape chain** ([StudioEscapeChain], the rule in the `ciacola-ux` skill). Each step binds
 * [StudioActions.Cancel], enabled only while it has something to do, and the nearest enabled binding
 * wins. From the outermost (last resort) inwards:
 * - close the open Overview; else open it while presenting full screen, or leave Present or Review
 *   for Edit;
 * - clear the whole selection, every element and timeline row, in one press;
 * - cancel an active gesture (a drag in the timeline, on the stage or in the inspector);
 * - close the newest temporary surface (the Theme or Insights sheet, or the focused Issues dock).
 *
 * Bindings applied after this one (the presenter's curtain and quick slide jump, an entered
 * keyboard specimen) are nearer, so they come first. While the Overview is open, only the first
 * step applies, and a focused text field keeps Esc.
 *
 * **Stage authoring** (with [allowStageAuthoringShortcuts]), mostly while the stage holds focus in
 * Edit mode: `Enter` edits the selected text, the arrows nudge the selection on either inspector tab
 * (by 10 with `Shift` or `Alt`, by 25 with both), `⌘A` selects everything on the slide, cut, copy, paste, duplicate,
 * delete, bring forward, send backward, bring to front and send to back, and `⇧⌘A` adds an animation. In Review mode, `C` and `⇧⌘M` pin a comment at the selection. All of them yield to a
 * focused text field and an entered keyboard specimen.
 *
 * **Slide navigation** in Edit mode: `⌘↓` / `⌘↑` (`Ctrl+Down` / `Ctrl+Up`) go to the start of the
 * next or previous slide through [onStepSlide] ([stepSlides]). They are off while presenting, in
 * the Overview, while a text field or the inline text editor has focus, and in a captured specimen.
 *
 * **Playhead keys** in Edit mode ([playheadKeyBindings]): the arrows, `Space`, `J` / `K` / `L` and
 * `Home` / `End` move the playhead from anywhere in the window that [PlayheadKeyScope] allows.
 * `Space` and `K` play and pause whether the timeline tracks are open or collapsed.
 *
 * Apply this at the Story window's fallback focus target, before its `focusable()`.
 */
fun Modifier.studioStageBindings(
    workspace: StudioWorkspaceController,
    allowStageAuthoringShortcuts: Boolean = true,
    onStepSlide: ((delta: Int) -> Unit)? = null,
): Modifier = composed {
    val element = workspace.elementController
    val overviewOpen = workspace.overview.isVisible || workspace.overviewOpen
    val textEditing = workspace.isTextEditingActive
    val captured = workspace.isKeyboardCapturedBySpecimen
    val escapeFree = !overviewOpen && !textEditing
    val sheetOpen = workspace.themeSheetOpen || workspace.insightsSettingsOpen
    val gestureActive = workspace.hasGestureToCancel
    val surfaceToClose = workspace.hasTemporarySurfaceToClose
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

    // Arrow nudges move document content, so they only apply while the stage itself holds the
    // keyboard: arrows pressed after clicking the timeline belong to the timeline. They do not depend
    // on the inspector tab, and they win over the playhead's arrows while something is selected.
    val nudgeKeys = elementKeys && stageFocused && element.canNudgeSelection()

    // Every step of the Escape chain acts once per press: the latch belongs to the key, so a held Esc
    // never walks on to the next step (a repeat after clearing the selection must not leave Present).
    fun Modifier.cancel(enabled: Boolean, block: () -> Unit): Modifier =
        shortcut(StudioActions.Cancel, enabled = enabled, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease, onInvoke = block)

    // Through the command gate: Edit ▸ Cut, Copy, Paste, Duplicate and Delete carry the same keys as
    // menu accelerators while these bindings are on (stageEditKeysLive), and one press runs once.
    fun Modifier.arrange(action: JewelAction, enabled: Boolean, block: () -> Unit): Modifier =
        shortcut(action, enabled = arrangeKeys && enabled) {
            workspace.runCommand(action, StudioCommandGate.Origin.Keyboard) {
                block()
                workspace.timelineController.refreshSnapshot()
            }
        }

    // A held Enter opens or commits an inline edit once: EditText here and the editor's commit are
    // once-until-release, and the editor is drawn inside the stage, under this window's shortcut root,
    // so the host latches that press until its release, across the focus moves into and out of the
    // editor. The editor's own Enter guard (swallowNextEnterKeyUp) has no use once it is closed.
    val inlineEditing = element.inlineEditingNodeId != null
    var wasInlineEditing by remember { mutableStateOf(false) }
    LaunchedEffect(inlineEditing) {
        if (wasInlineEditing && !inlineEditing) element.swallowNextEnterKeyUp = false
        wasInlineEditing = inlineEditing
    }

    // Edit mode only: presenting keeps its own navigation keys, and text fields keep ⌘↑ / ⌘↓.
    val slideKeys = authoring && !overviewOpen && workspace.isStudioOpen && workspace.mode == StudioMode.Edit &&
        !workspace.isFullscreenPresenting && !workspace.isTextInputActiveProvider() && onStepSlide != null
    fun stepSlide(delta: Int) = onStepSlide?.invoke(delta)

    val overview = workspace.overview
    var bindings = this
        // The end of the Escape chain, and the Overview's own Esc: it closes the open Overview (unless
        // its quick jump field is open, which keeps Esc), leaves Present (full screen or not), and
        // opens the Overview only in a full screen that is not Present. Once per press: a held Esc must not toggle the Overview again, nor
        // close it after closing the quick jump field (the Overview holds that press until release).
        .shortcut(
            StudioActions.Cancel,
            enabled = !textEditing && !overview.isQuickJumpOpen && !overview.escapePressHeld &&
                (
                    overview.isVisible || workspace.isFullscreenPresenting ||
                        workspace.mode == StudioMode.Present || workspace.mode == StudioMode.Review
                    ),
            repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        ) {
            when {
                overview.isVisible -> {
                    // Give the keyboard back to the stage first: the Overview holds focus, and if it
                    // were removed while focused, focus would leave the window's shortcut root. Moving
                    // focus during this dispatch keeps the press's latch, so its repeats stay held.
                    workspace.onRestoreStageFocus?.invoke()
                    overview.close()
                }
                workspace.mode == StudioMode.Present -> workspace.switchMode(StudioMode.Edit)
                workspace.isFullscreenPresenting -> overview.open()
                // Review leaves for Edit like Present does (#513).
                else -> workspace.switchMode(StudioMode.Edit)
            }
        }
        // Clear the whole selection in one press: the timeline rows follow the stage selection.
        .cancel(enabled = escapeFree && picking && workspace.hasSelectionToClear) { workspace.clearWholeSelection() }
        .cancel(enabled = escapeFree && gestureActive) { workspace.cancelGestureForEscape() }
        // The newest temporary surface closes first. The shell's key handler runs this step too, ahead
        // of bindings nearer to the focus than this one.
        .cancel(enabled = escapeFree && surfaceToClose) { workspace.closeNewestTemporarySurface() }
        // Edit mode: the playhead keys (arrows, Space, J / K / L, Home / End) work from the stage, the
        // timeline, the App Bar or nothing in particular, never from a text field, the inspector or a
        // side panel (PlayheadKeyScope). Space and K play or pause with the tracks open or collapsed.
        .playheadKeyBindings(
            controller = workspace.timelineController,
            focus = PlayheadKeyFocus(
                regions = workspace.focusRegions.focusedRegions,
                textInputFocused = textEditing || workspace.isTextInputActiveProvider(),
                stageSelectionNudges = nudgeKeys,
            ),
            enabled = authoring && !overviewOpen && workspace.mode == StudioMode.Edit && !workspace.isFullscreenPresenting,
        )
        // Once per press: the editor takes the keyboard, and a held Enter must not commit or reopen it.
        .shortcut(
            StudioActions.EditText,
            enabled = stageKeys && picking && !workspace.inlineEditBlockedProvider() &&
                element.canStartInlineEditForSelection(),
            repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        ) {
            // The editor swallows this press's repeats until its release.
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
        .arrange(StudioActions.BringElementsToFront, hasSelection) {
            DocumentElementArrangeOps.bringSelectedNodesToFront(element)
        }
        .arrange(StudioActions.SendElementsToBack, hasSelection) {
            DocumentElementArrangeOps.sendSelectedNodesToBack(element)
        }
        .arrange(StudioActions.AddAnimation, writable && element.selectedNodeId != null) {
            workspace.openAddAnimationForNode(element.selectedNodeId)
        }
        .arrange(StudioActions.AddHighlight, writable && DocumentMarkOps.canAddMark(element)) {
            DocumentMarkOps.addMark(element, MarkStyles.HIGHLIGHTER)
        }
        .arrange(StudioActions.AddUnderline, writable && DocumentMarkOps.canAddMark(element)) {
            DocumentMarkOps.addMark(element, MarkStyles.UNDERLINE)
        }
        .shortcut(StudioActions.SelectAllElements, enabled = elementKeys && designTab) {
            workspace.runCommand(StudioActions.SelectAllElements, StudioCommandGate.Origin.Keyboard) {
                element.selectAllOnCurrentSlide()
            }
        }
        .shortcut(StudioActions.NextSlide, enabled = slideKeys) { stepSlide(+1) }
        .shortcut(StudioActions.PreviousSlide, enabled = slideKeys) { stepSlide(-1) }
        // Review mode: pin a comment at the stage selection.
        .shortcut(
            StudioActions.PinReviewComment,
            enabled = authoring && workspace.mode == StudioMode.Review && !workspace.isFullscreenPresenting &&
                !overviewOpen && !sheetOpen && !workspace.chromeHasFocus && !workspace.isTextInputActiveProvider() &&
                workspace.onPinReviewComment != null,
        ) { workspace.onPinReviewComment?.invoke() }
    for (nudge in StudioActions.Nudges) {
        bindings = bindings.shortcut(nudge.action, enabled = nudgeKeys) {
            val step = nudge.stepInStageUnits()
            element.nudgeSelectedNodes(nudge.direction.dx * step, nudge.direction.dy * step)
        }
    }
    bindings
}

/**
 * Whether the stage's element keys (cut, copy, paste, duplicate, delete, arrange and, on the Design
 * tab, select all) are on in the Story window right now: the stage holds the keyboard in Edit mode,
 * with no text field, captured specimen, Layers tree, Overview, sheet or Studio chrome in the way.
 * The same test as [studioStageBindings] makes for these keys; the Edit menu gives its items their
 * accelerators only while it holds, so the menu and the focused binding never take one key apart.
 */
fun StudioWorkspaceController.stageEditKeysLive(): Boolean {
    val element = elementController
    val overviewOpen = overview.isVisible || this.overviewOpen
    val sheetOpen = themeSheetOpen || insightsSettingsOpen
    val elementKeys = !isTextEditingActive && !isKeyboardCapturedBySpecimen && isElementPickingEnabled &&
        !element.layersTreeHasFocus
    return elementKeys && isStageFocusedProvider() &&
        ((!overviewOpen && !sheetOpen && !chromeHasFocus) || activeTab == StudioInspectorTab.Design)
}

/** Jumps [delta] slides from the slide on stage, to that slide's first build step. */
fun Animatic.stepSlides(delta: Int, scope: CoroutineScope) {
    // The slide on stage, not targetIndex: a scrub paused at the start of a cross-slide segment
    // shows this slide while targetIndex already names the next one.
    val shown = Storyboard.Index(presentedLocation().first, 0)
    val target = slideStepTarget(shown, delta, storyboard.scenes.size) ?: return
    if (target in storyboard.indices) scope.launch { jumpTo(target) }
}

/** The first build step of the slide [delta] slides away from [from], or `null` past either end. */
internal fun slideStepTarget(from: Storyboard.Index, delta: Int, sceneCount: Int): Storyboard.Index? {
    val scene = from.sceneIndex + delta
    return if (delta == 0 || scene !in 0 until sceneCount) null else Storyboard.Index(scene, 0)
}

private fun StageNudge.stepInStageUnits(): Double = when (size) {
    StageNudge.Size.Small -> StageArrangeMath.nudgeStep(isAltPressed = false, isShiftPressed = false)
    StageNudge.Size.Medium -> StageArrangeMath.nudgeStep(isAltPressed = false, isShiftPressed = true)
    StageNudge.Size.Large -> StageArrangeMath.nudgeStep(isAltPressed = true, isShiftPressed = true)
}
