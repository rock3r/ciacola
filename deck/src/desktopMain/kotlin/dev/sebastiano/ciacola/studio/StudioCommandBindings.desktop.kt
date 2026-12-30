@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.ui.Modifier
import dev.sebastiano.ciacola.ui.shortcut.ObservedShortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioCommandGate
import dev.sebastiano.ciacola.ui.shortcut.observedShortcut
import dev.sebastiano.ciacola.ui.shortcut.observedShortcuts
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy

/**
 * Studio's window-global commands as keymap bindings, for every window that serves them (the Story
 * window, the Presenter window, the detached timeline and the Issues window):
 * - Edit, Review and Present modes, as the View menu chords.
 * - A clicker's start button: `F5` / `Shift+F5`, or `⌘⏎` / `Ctrl+Enter` when its Next button is held.
 *   It toggles between Present and Edit and works even while a text field has focus, unless a
 *   focused editor binds `⌘⏎` to save.
 * - `F2` Presenter View, `F3` Switch Between Review and Edit, `F4` Review Panel, `F9` / `F6` docked or detached
 *   timeline, `F7` Deck Theme, `F8` Issues (each also on an `⌥⌘` chord on macOS), `⌥⌘I` / `Ctrl+Alt+I`
 *   Inspector, the Overview, Keyboard Shortcuts, Add Build Step, Add Transition and the slide
 *   operations (Edit mode only),
 *   `⌥⌘M` / `Ctrl+Alt+M` Ask Agent and switching to deck 1–9.
 * - Undo and Redo of the document.
 *
 * Every command but the clicker's start button yields to a focused text field and to an entered `"interactive":
 * "keyboard"` specimen: its binding is disabled, so the key reaches the field (`⌘Z` undoes the
 * typing, not the document). Each command runs through [StudioWorkspaceController.runCommand], so a
 * menu-bar accelerator that sees the same press does not run it twice.
 *
 * Each binding is a node that reads the workspace itself, so a mode or focus change updates the
 * binding without recomposing the window that applies it.
 *
 * Bindings take part only while their subtree has focus: apply this at or above the window's
 * fallback focus target, before its `focusable()`.
 */
fun Modifier.studioCommandBindings(workspace: StudioWorkspaceController): Modifier =
    observedShortcuts(CommandBindings, workspace)

/**
 * Studio's keys in the Presenter window: every command of [studioCommandBindings], and `Esc`, a
 * clicker's stop key, to leave Present. The dashboard's own `Esc` bindings are nearer, so a curtain
 * or the quick slide jump closes first. Once per press: a held Esc that closed one of them must not
 * go on to stop presenting.
 */
fun Modifier.presenterWindowCommandBindings(workspace: StudioWorkspaceController): Modifier =
    studioCommandBindings(workspace).observedShortcut(StopPresenting, workspace)

private val StopPresenting = ObservedShortcut<StudioWorkspaceController>(
    StudioActions.Cancel,
    repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
    enabled = { it.mode == StudioMode.Present && !it.isTextEditingActive },
) { it.switchMode(StudioMode.Edit) }

private val StudioWorkspaceController.keysFree: Boolean
    get() = !isTextEditingActive && !isKeyboardCapturedBySpecimen

private val StudioWorkspaceController.editing: Boolean
    get() = mode == StudioMode.Edit

private fun command(
    action: JewelAction,
    enabled: (StudioWorkspaceController) -> Boolean = { it.keysFree },
    repeatPolicy: ShortcutRepeatPolicy = ShortcutRepeatPolicy.RepeatWhileHeld,
    block: (StudioWorkspaceController) -> Unit,
) = ObservedShortcut<StudioWorkspaceController>(
    action,
    repeatPolicy = repeatPolicy,
    // A deck with nothing to show frees the keys of commands that need a slide (StudioNoUsableDeck.allows).
    enabled = { workspace: StudioWorkspaceController -> enabled(workspace) && workspace.noUsableDeck.allows(action) },
) { workspace ->
    workspace.runCommand(action, StudioCommandGate.Origin.Keyboard) { block(workspace) }
}

/**
 * A command that turns something on or off. It runs once per press: a held key must not flip it on
 * every repeat, and leave it in a random state.
 */
private fun toggle(action: JewelAction, block: (StudioWorkspaceController) -> Unit) =
    command(action, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease, block = block)

/**
 * A [toggle] that opens a window which has a binding for the same key, or goes back to one. The new
 * window has a shortcut host of its own, which would take the next repeat for a new press.
 */
private fun windowToggle(action: JewelAction, block: (StudioWorkspaceController) -> Unit) = toggle(action) {
    it.keyPresses.spendCurrentPress()
    block(it)
}

/** Slide operations: Edit mode only. */
private fun slideCommand(
    action: JewelAction,
    repeatPolicy: ShortcutRepeatPolicy = ShortcutRepeatPolicy.RepeatWhileHeld,
    block: (StudioWorkspaceController) -> Unit,
) = command(action, enabled = { it.keysFree && it.editing }, repeatPolicy = repeatPolicy, block = block)

private val CommandBindings: List<ObservedShortcut<StudioWorkspaceController>> = listOf(
    command(StudioActions.EditMode) { it.switchMode(StudioMode.Edit) },
    command(StudioActions.ReviewMode) { it.switchMode(StudioMode.Review) },
    // The View menu's Present Mode accelerator: it only switches to Present, like the menu item.
    command(StudioActions.PresentMode) { it.switchMode(StudioMode.Present) },
    // A clicker's start button (F5 / Shift+F5, or ⌘⏎ / Ctrl+Enter when Next is held) toggles
    // presenting, even while a text field has focus. An editor that saves with ⌘⏎ binds SaveEdit
    // (saveEditShortcut), the nearer binding, so it wins while the editor has focus. Entering
    // Present hands the keyboard to the stage.
    // Once per press: a held clicker button or key repeat must not flip between Present and Edit.
    command(StudioActions.ClickerStart, enabled = { true }, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
        it.switchMode(if (it.mode == StudioMode.Present) StudioMode.Edit else StudioMode.Present)
    },
    windowToggle(StudioActions.PresenterView) { it.onTogglePresenter?.invoke() },
    // Review opens the Review panel's window, and Edit closes it.
    windowToggle(StudioActions.SwitchReviewEdit) { it.onToggleReviewInspect?.invoke() },
    toggle(StudioActions.ReviewPanel) { it.reviewPanelToggle?.invoke() },
    // Both keys also work in the detached timeline's window, which they open or close.
    windowToggle(StudioActions.Timeline) { it.toggleStudioTimeline() },
    windowToggle(StudioActions.DetachedTimeline) { it.toggleDetachedTimeline() },
    // A panel opened from the keyboard takes focus, and closing the focused one returns it to the stage.
    // The Deck Theme dialog closes with its own key, and so does the Issues window of Present.
    windowToggle(StudioActions.DeckTheme) { it.togglePanelByKeyboard(StudioPanel.DeckTheme, it::toggleDesignSystemEditor) },
    windowToggle(StudioActions.Issues) { it.togglePanelByKeyboard(StudioPanel.Issues, it::toggleDeckLinter) },
    toggle(StudioActions.Inspector) { it.togglePanelByKeyboard(StudioPanel.Inspector, it::toggleInspector) },
    toggle(StudioActions.Overview) { it.toggleOverview() },
    command(StudioActions.KeyboardShortcuts) { it.shortcutsDialogOpen = true },
    slideCommand(StudioActions.AddBuildStep, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { it.addBuildStep() },
    slideCommand(StudioActions.AddTransition) { it.openAddTransition() },
    slideCommand(StudioActions.InsertSlide) { it.insertSlideAfter() },
    slideCommand(StudioActions.DuplicateSlide) { it.runSlideOperation(StudioActions.DuplicateSlide) },
    slideCommand(StudioActions.RenameSlide) { it.renameSlide() },
    // Skipping shows the next slide, so a held key must not skip one slide after another.
    slideCommand(StudioActions.SkipSlide, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { it.runSlideOperation(StudioActions.SkipSlide) },
    slideCommand(StudioActions.MoveSlideUp) { it.runSlideOperation(StudioActions.MoveSlideUp) },
    slideCommand(StudioActions.MoveSlideDown) { it.runSlideOperation(StudioActions.MoveSlideDown) },
    // Deleting a slide is undoable, but a held key must not delete one slide after another.
    slideCommand(StudioActions.DeleteSlide, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { it.runSlideOperation(StudioActions.DeleteSlide) },
    command(StudioActions.AskAgent, enabled = { it.keysFree && !it.isStageShownToAudience }) { it.askAgentAbout() },
    command(StudioActions.Undo) { it.undo() },
    command(StudioActions.Redo) { it.redo() },
) + StudioActions.SwitchToDeck.mapIndexed { index, action ->
    command(action) { it.onSelectDeckByIndex?.invoke(index) }
}

/**
 * The commands that run once per key press, however long the key is held. Fullscreen has no key binding:
 * only the menu bar takes its key.
 */
internal val OncePerPressCommands: Set<JewelAction> = (CommandBindings + AuthoringBindings)
    .filter { it.repeatPolicy == ShortcutRepeatPolicy.OnceUntilRelease }
    .mapTo(mutableSetOf(StudioActions.Fullscreen)) { it.action }
