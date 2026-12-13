@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioCommandGate
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * Studio's window-global commands as keymap bindings, for every window that serves them (the Story
 * window, the Presenter window, the detached timeline and the Issues window):
 * - Edit, Review and Present modes, as the View menu chords.
 * - A clicker's start button: `F5` / `Shift+F5`, or `⌘⏎` / `Ctrl+Enter` when its Next button is held.
 *   It toggles between Present and Edit and works even while a text field has focus, unless a
 *   focused editor binds `⌘⏎` to save.
 * - `F2` Presenter View, `F3` Review Inspect, `F4` Review Panel, `F9` / `F6` docked or detached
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
 * Bindings take part only while their subtree has focus: apply this at or above the window's
 * fallback focus target, before its `focusable()`.
 */
fun Modifier.studioCommandBindings(workspace: StudioWorkspaceController): Modifier = composed {
    val keysFree = !workspace.isTextEditingActive && !workspace.isKeyboardCapturedBySpecimen
    val editing = workspace.mode == StudioMode.Edit

    fun Modifier.command(
        action: JewelAction,
        enabled: Boolean = keysFree,
        repeatPolicy: ShortcutRepeatPolicy = ShortcutRepeatPolicy.RepeatWhileHeld,
        block: () -> Unit,
    ): Modifier =
        shortcut(action, enabled = enabled, repeatPolicy = repeatPolicy) {
            workspace.runCommand(action, StudioCommandGate.Origin.Keyboard, block)
        }

    var bindings = this
        .command(StudioActions.EditMode) { workspace.switchMode(StudioMode.Edit) }
        .command(StudioActions.ReviewMode) { workspace.switchMode(StudioMode.Review) }
        // The View menu's Present Mode accelerator: it only switches to Present, like the menu item.
        .command(StudioActions.PresentMode) { workspace.switchMode(StudioMode.Present) }
        // A clicker's start button (F5 / Shift+F5, or ⌘⏎ / Ctrl+Enter when Next is held) toggles
        // presenting, even while a text field has focus. An editor that saves with ⌘⏎ binds SaveEdit
        // (saveEditShortcut), the nearer binding, so it wins while the editor has focus. Entering
        // Present hands the keyboard to the stage.
        // Once per press: a held clicker button or key repeat must not flip between Present and Edit.
        .command(StudioActions.ClickerStart, enabled = true, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
            workspace.switchMode(if (workspace.mode == StudioMode.Present) StudioMode.Edit else StudioMode.Present)
        }
        .command(StudioActions.PresenterView) { workspace.onTogglePresenter?.invoke() }
        .command(StudioActions.ReviewInspect) { workspace.onToggleReviewInspect?.invoke() }
        .command(StudioActions.ReviewPanel) { workspace.onToggleReviewPanel?.invoke() }
        .command(StudioActions.Timeline, block = workspace::toggleStudioTimeline)
        .command(StudioActions.DetachedTimeline, block = workspace::toggleDetachedTimeline)
        // A panel opened from the keyboard takes focus, and closing the focused one returns it to the stage.
        .command(StudioActions.DeckTheme) { workspace.togglePanelByKeyboard(StudioPanel.DeckTheme, workspace::toggleDesignSystemEditor) }
        .command(StudioActions.Issues) { workspace.togglePanelByKeyboard(StudioPanel.Issues, workspace::toggleDeckLinter) }
        .command(StudioActions.Inspector) { workspace.togglePanelByKeyboard(StudioPanel.Inspector, workspace::toggleInspector) }
        .command(StudioActions.Overview, block = workspace::toggleOverview)
        .command(StudioActions.KeyboardShortcuts) { workspace.shortcutsDialogOpen = true }
        .command(StudioActions.AddBuildStep, enabled = keysFree && editing) { workspace.addBuildStep() }
        .command(StudioActions.AddTransition, enabled = keysFree && editing) { workspace.openAddTransition() }
        .command(StudioActions.InsertSlide, enabled = keysFree && editing) { workspace.insertSlideAfter() }
        .command(StudioActions.DuplicateSlide, enabled = keysFree && editing) { workspace.duplicateSlide() }
        .command(StudioActions.RenameSlide, enabled = keysFree && editing) { workspace.renameSlide() }
        .command(StudioActions.SkipSlide, enabled = keysFree && editing) { workspace.setSlideSkipped(true) }
        .command(StudioActions.MoveSlideUp, enabled = keysFree && editing) { workspace.moveSlide(-1) }
        .command(StudioActions.MoveSlideDown, enabled = keysFree && editing) { workspace.moveSlide(1) }
        // Deleting a slide is undoable, but a held key must not delete one slide after another.
        .command(StudioActions.DeleteSlide, enabled = keysFree && editing, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
            workspace.deleteSlide()
        }
        .command(StudioActions.AskAgent, enabled = keysFree && !workspace.isStageShownToAudience) { workspace.askAgentAbout() }
        .command(StudioActions.Undo) { workspace.undo() }
        .command(StudioActions.Redo) { workspace.redo() }
    StudioActions.SwitchToDeck.forEachIndexed { index, action ->
        bindings = bindings.command(action) { workspace.onSelectDeckByIndex?.invoke(index) }
    }
    bindings
}
