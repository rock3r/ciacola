@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.ui.Modifier
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.platform.InspectorInfo
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentMarkOps
import dev.sebastiano.ciacola.inspector.element.StageArrangeMath
import dev.sebastiano.ciacola.inspector.element.StageTextToolbarKeys
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.PlayheadKeySource
import dev.sebastiano.ciacola.timeline.deleteSelectedMotionPathPoint
import dev.sebastiano.ciacola.timeline.hasSelectedMotionPathPoint
import dev.sebastiano.ciacola.timeline.nudgeSelectedMotionPathPoint
import dev.sebastiano.ciacola.timeline.playheadKeyBindings
import dev.sebastiano.ciacola.ui.shortcut.ObservedShortcut
import dev.sebastiano.ciacola.ui.shortcut.PlayheadKeyFocus
import dev.sebastiano.ciacola.ui.shortcut.StageNudge
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioCommandGate
import dev.sebastiano.ciacola.ui.shortcut.observedShortcuts
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy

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
 * (by 10 with `Shift` or `Alt`, by 25 with both; a selected motion path point instead of the element),
 * `Delete` removes a selected motion path point instead of the element, `⌘A` selects everything on the slide, cut, copy, paste, duplicate,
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
 * Each binding is a node that reads the workspace itself, so a state change updates the binding
 * without recomposing the Story window. Apply this at the Story window's fallback focus target,
 * before its `focusable()`.
 */
fun Modifier.studioStageBindings(
    workspace: StudioWorkspaceController,
    allowStageAuthoringShortcuts: Boolean = true,
    onStepSlide: ((delta: Int) -> Unit)? = null,
): Modifier {
    val keys = StageKeys(workspace, allowStageAuthoringShortcuts, onStepSlide)
    return this
        .then(InlineEditEnterGuardElement(workspace))
        .observedShortcuts(EscapeChain, keys)
        // Edit mode: the playhead keys (arrows, Space, J / K / L, Home / End) work from the stage, the
        // timeline, the App Bar or nothing in particular, never from a text field, the inspector or a
        // side panel (PlayheadKeyScope). Space and K play or pause with the tracks open or collapsed.
        .playheadKeyBindings(keys)
        .observedShortcuts(AuthoringBindings, keys)
}

/**
 * The inputs of [studioStageBindings], and the state its bindings read. Each binding reads what it
 * needs from the workspace in its own node, so a state change updates only the bindings that read
 * it, and never recomposes the Story window. Equal inputs keep the nodes as they are.
 */
private data class StageKeys(
    val workspace: StudioWorkspaceController,
    val allowStageAuthoringShortcuts: Boolean,
    val onStepSlide: ((delta: Int) -> Unit)?,
) : PlayheadKeySource {
    val element: DocumentElementInspectorController get() = workspace.elementController
    val overviewOpen: Boolean get() = workspace.overview.isVisible || workspace.overviewOpen
    val textEditing: Boolean get() = workspace.isTextEditingActive
    val escapeFree: Boolean get() = !overviewOpen && !textEditing
    val sheetOpen: Boolean get() = workspace.themeSheetOpen || workspace.insightsSettingsOpen
    val picking: Boolean get() = allowStageAuthoringShortcuts && workspace.isElementPickingEnabled
    val stageFocused: Boolean get() = workspace.isStageFocusedProvider()
    val authoring: Boolean
        get() = allowStageAuthoringShortcuts && !textEditing && !workspace.isKeyboardCapturedBySpecimen

    // The stage itself holds the keyboard, with no Studio chrome (or, for most keys, sheet) in the way.
    val stageKeys: Boolean
        get() = authoring && !overviewOpen && !workspace.chromeHasFocus && stageFocused && !sheetOpen
    val elementKeys: Boolean get() = authoring && picking && !element.layersTreeHasFocus
    val arrangeKeys: Boolean
        get() = elementKeys && stageFocused &&
            ((!overviewOpen && !sheetOpen && !workspace.chromeHasFocus) || workspace.activeTab == StudioInspectorTab.Design)

    // A selected motion path point takes Delete and the arrows from the element (#375): the keys go
    // to the most specific selection.
    val pathPointSelected: Boolean
        get() = workspace.timelineController.hasSelectedMotionPathPoint(element.selectedNodeIds)

    // Arrow nudges move document content, so they only apply while the stage itself holds the
    // keyboard: arrows pressed after clicking the timeline belong to the timeline. They do not depend
    // on the inspector tab, and they win over the playhead's arrows while something is selected.
    val nudgeKeys: Boolean get() = elementKeys && stageFocused && (element.canNudgeSelection() || pathPointSelected)

    // Edit mode only: presenting keeps its own navigation keys, and text fields keep ⌘↑ / ⌘↓.
    val slideKeys: Boolean
        get() = authoring && !overviewOpen && workspace.isStudioOpen && workspace.mode == StudioMode.Edit &&
            !workspace.isFullscreenPresenting && !workspace.isTextInputActiveProvider() && onStepSlide != null

    override val controller: DocumentTimelineController get() = workspace.timelineController

    override fun focus(): PlayheadKeyFocus = PlayheadKeyFocus(
        regions = workspace.focusRegions.focusedRegions,
        textInputFocused = textEditing || workspace.isTextInputActiveProvider(),
        stageSelectionNudges = nudgeKeys,
    )

    override fun enabled(): Boolean =
        authoring && !overviewOpen && workspace.mode == StudioMode.Edit && !workspace.isFullscreenPresenting
}

// Every step of the Escape chain acts once per press: the latch belongs to the key, so a held Esc
// never walks on to the next step (a repeat after clearing the selection must not leave Present).
private fun cancel(enabled: (StageKeys) -> Boolean, block: (StudioWorkspaceController) -> Unit) =
    ObservedShortcut<StageKeys>(
        StudioActions.Cancel,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = enabled,
    ) { block(it.workspace) }

private val EscapeChain: List<ObservedShortcut<StageKeys>> = listOf(
    // The end of the Escape chain, and the Overview's own Esc: it closes the open Overview (unless
    // its quick jump field is open, which keeps Esc), leaves Present (full screen or not), and
    // opens the Overview only in a full screen that is not Present. Once per press: a held Esc must not toggle the Overview again, nor
    // close it after closing the quick jump field (the Overview holds that press until release).
    cancel(
        enabled = { keys ->
            val workspace = keys.workspace
            val overview = workspace.overview
            !keys.textEditing && !overview.isQuickJumpOpen && !overview.escapePressHeld &&
                (
                    overview.isVisible || workspace.isFullscreenPresenting ||
                        workspace.mode == StudioMode.Present || workspace.mode == StudioMode.Review
                    )
        },
    ) { workspace ->
        val overview = workspace.overview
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
    },
    // Clear the whole selection in one press: the timeline rows follow the stage selection.
    cancel(enabled = { it.escapeFree && it.picking && it.workspace.hasSelectionToClear }) { it.clearWholeSelection() },
    cancel(enabled = { it.escapeFree && it.workspace.hasGestureToCancel }) { it.cancelGestureForEscape() },
    // The newest temporary surface closes first. The docked Issues tab binds this step itself too
    // (closeFocusedSurfaceOnEscape), nearer to the focus than the timeline's own Esc.
    cancel(enabled = { it.escapeFree && it.workspace.hasTemporarySurfaceToClose }) { it.closeNewestTemporarySurface() },
)

// Through the command gate: Edit ▸ Cut, Copy, Paste, Duplicate and Delete carry the same keys as
// menu accelerators while these bindings are on (stageEditKeysLive), and one press runs once.
private fun arrange(
    action: JewelAction,
    enabled: (StageKeys) -> Boolean,
    block: (DocumentElementInspectorController, StudioWorkspaceController) -> Unit,
) = ObservedShortcut<StageKeys>(action, enabled = { it.arrangeKeys && enabled(it) }) { keys ->
    val workspace = keys.workspace
    workspace.runCommand(action, StudioCommandGate.Origin.Keyboard) {
        block(keys.element, workspace)
        workspace.timelineController.refreshSnapshot()
    }
}

private val StageKeys.hasSelection: Boolean get() = element.selectedNodeIds.isNotEmpty()
private val StageKeys.writable: Boolean get() = !workspace.store.isReadOnly

private val AuthoringBindings: List<ObservedShortcut<StageKeys>> = listOf(
    // Once per press: the editor takes the keyboard, and a held Enter must not commit or reopen it.
    ObservedShortcut(
        StudioActions.EditText,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = {
            it.stageKeys && it.picking && !it.workspace.inlineEditBlockedProvider() &&
                (it.element.canStartInlineEditForSelection() || StageTextToolbarKeys.canExplainReadOnly(it.element))
        },
    ) {
        // The editor swallows this press's repeats until its release. A read-only deck shows why it does not edit.
        if (it.element.startInlineEditForSelection()) it.element.swallowNextEnterKeyUp = true else StageTextToolbarKeys.explainReadOnly(it.element)
    },
    arrange(StudioActions.DeleteElements, { it.hasSelection && !it.pathPointSelected }) { e, _ ->
        DocumentElementArrangeOps.deleteSelectedNodes(e)
    },
    arrange(StudioActions.DeletePathPoint, { it.writable && it.pathPointSelected }) { e, workspace ->
        workspace.timelineController.deleteSelectedMotionPathPoint(e.selectedNodeIds)
    },
    arrange(StudioActions.CutElements, { it.hasSelection }) { e, _ -> DocumentElementArrangeOps.cutSelectedNodes(e) },
    arrange(StudioActions.CopyElements, { it.hasSelection }) { e, _ -> DocumentElementArrangeOps.copySelectedNodes(e) },
    arrange(StudioActions.PasteElements, { it.writable }) { e, _ -> DocumentElementArrangeOps.pasteNodes(e) },
    arrange(StudioActions.DuplicateElements, { it.hasSelection }) { e, _ ->
        DocumentElementArrangeOps.duplicateSelectedNodes(e)
    },
    arrange(StudioActions.BringElementsForward, { it.hasSelection }) { e, _ ->
        DocumentElementArrangeOps.bringSelectedNodesForward(e)
    },
    arrange(StudioActions.SendElementsBackward, { it.hasSelection }) { e, _ ->
        DocumentElementArrangeOps.sendSelectedNodesBackward(e)
    },
    arrange(StudioActions.BringElementsToFront, { it.hasSelection }) { e, _ ->
        DocumentElementArrangeOps.bringSelectedNodesToFront(e)
    },
    arrange(StudioActions.SendElementsToBack, { it.hasSelection }) { e, _ ->
        DocumentElementArrangeOps.sendSelectedNodesToBack(e)
    },
    arrange(StudioActions.AddAnimation, { it.writable && it.element.selectedNodeId != null }) { e, workspace ->
        workspace.openAddAnimationForNode(e.selectedNodeId)
    },
    arrange(StudioActions.AddHighlight, { it.writable && DocumentMarkOps.canAddMark(it.element) }) { e, _ ->
        DocumentMarkOps.addMark(e, MarkStyles.HIGHLIGHTER)
    },
    arrange(StudioActions.AddUnderline, { it.writable && DocumentMarkOps.canAddMark(it.element) }) { e, _ ->
        DocumentMarkOps.addMark(e, MarkStyles.UNDERLINE)
    },
    ObservedShortcut(
        StudioActions.SelectAllElements,
        enabled = { it.elementKeys && it.workspace.activeTab == StudioInspectorTab.Design },
    ) { keys ->
        keys.workspace.runCommand(StudioActions.SelectAllElements, StudioCommandGate.Origin.Keyboard) {
            keys.element.selectAllOnCurrentSlide()
        }
    },
    // The floating text toolbar: ⌥F10 moves the keyboard into it, and ⌘B, ⌘I and ⌘U format the whole
    // text of the one selected text element. The in-place editor binds the same keys for its session.
    ObservedShortcut(
        StudioActions.FocusTextToolbar,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.elementKeys && it.stageFocused && StageTextToolbarKeys.canFocusToolbar(it.element) },
    ) { StageTextToolbarKeys.focusToolbar(it.element) },
) + StageTextToolbarKeys.toggleActions.map { (action, toggle) ->
    ObservedShortcut<StageKeys>(
        action,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        enabled = { it.arrangeKeys && StageTextToolbarKeys.canFormatSelection(it.element) },
    ) { StageTextToolbarKeys.toggleOnSelection(it.element, toggle) }
} + listOf(
    ObservedShortcut(StudioActions.NextSlide, enabled = { it.slideKeys }) { it.onStepSlide?.invoke(+1) },
    ObservedShortcut(StudioActions.PreviousSlide, enabled = { it.slideKeys }) { it.onStepSlide?.invoke(-1) },
    // Review mode: pin a comment at the stage selection.
    ObservedShortcut(
        StudioActions.PinReviewComment,
        enabled = {
            val workspace = it.workspace
            it.authoring && workspace.mode == StudioMode.Review && !workspace.isFullscreenPresenting &&
                !it.overviewOpen && !it.sheetOpen && !workspace.chromeHasFocus && !workspace.isTextInputActiveProvider() &&
                workspace.onPinReviewComment != null
        },
    ) { it.workspace.onPinReviewComment?.invoke() },
) + StudioActions.Nudges.map { nudge ->
    ObservedShortcut<StageKeys>(nudge.action, enabled = { it.nudgeKeys }) {
        val step = nudge.stepInStageUnits()
        val dx = nudge.direction.dx * step
        val dy = nudge.direction.dy * step
        if (it.pathPointSelected) {
            if (it.writable) it.workspace.timelineController.nudgeSelectedMotionPathPoint(it.element.selectedNodeIds, dx, dy)
        } else {
            it.element.nudgeSelectedNodes(dx, dy)
        }
    }
}

/**
 * Ends the inline editor's Enter guard when the editor closes. A held Enter opens or commits an
 * inline edit once: EditText here and the editor's commit are once-until-release, and the editor is
 * drawn inside the stage, under this window's shortcut root, so the host latches that press until
 * its release, across the focus moves into and out of the editor. The editor's own Enter guard
 * (swallowNextEnterKeyUp) has no use once it is closed.
 */
private data class InlineEditEnterGuardElement(private val workspace: StudioWorkspaceController) :
    ModifierNodeElement<InlineEditEnterGuardNode>() {
    override fun create() = InlineEditEnterGuardNode(workspace)

    override fun update(node: InlineEditEnterGuardNode) {
        node.workspace = workspace
        node.refresh()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "inlineEditEnterGuard"
    }
}

private class InlineEditEnterGuardNode(var workspace: StudioWorkspaceController) :
    Modifier.Node(),
    ObserverModifierNode {
    private var wasInlineEditing = false

    override val shouldAutoInvalidate: Boolean get() = false

    override fun onAttach() = refresh()

    override fun onObservedReadsChanged() = refresh()

    fun refresh() {
        if (!isAttached) return
        var element: DocumentElementInspectorController? = null
        var inlineEditing = false
        observeReads {
            element = workspace.elementController
            inlineEditing = element?.inlineEditingNodeId != null
        }
        if (wasInlineEditing && !inlineEditing) element?.swallowNextEnterKeyUp = false
        wasInlineEditing = inlineEditing
    }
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
