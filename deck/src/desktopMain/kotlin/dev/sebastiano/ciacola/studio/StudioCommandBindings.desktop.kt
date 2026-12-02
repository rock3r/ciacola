@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioCommandGate
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * Studio's window-global commands as keymap bindings, for every window that serves them (the Story
 * window, the Presenter window, the detached timeline and the Issues window):
 * - Edit, Review and Present modes. Present also takes `F5` / `Shift+F5`, what a clicker's start
 *   button sends: it toggles between Present and Edit, and works even while a text field has focus.
 *   `⌘⏎` / `Ctrl+Enter` (a held clicker Next button) toggles it too, unless a focused editor binds it to save.
 * - `F2` Presenter View, `F3` Review Inspect, `F9` / `F6` docked or detached timeline, `F7` Deck
 *   Theme, `F8` Issues, the Overview, Keyboard Shortcuts, Add Build Step (Edit mode only) and
 *   switching to deck 1–9.
 * - Undo and Redo of the document.
 *
 * Every command but Present yields to a focused text field and to an entered `"interactive":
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

    fun Modifier.command(action: JewelAction, enabled: Boolean = keysFree, block: () -> Unit): Modifier =
        shortcut(action, enabled = enabled) {
            workspace.runCommand(action, StudioCommandGate.Origin.Keyboard, block)
        }

    var bindings = this
        .command(StudioActions.EditMode) { workspace.switchMode(StudioMode.Edit) }
        .command(StudioActions.ReviewMode) { workspace.switchMode(StudioMode.Review) }
        .command(StudioActions.PresentMode, enabled = true) {
            // Entering Present hands the keyboard to the stage.
            workspace.switchMode(if (workspace.mode == StudioMode.Present) StudioMode.Edit else StudioMode.Present)
        }
        // A held clicker button sends ⌘⏎ / Ctrl+Enter. An editor that saves with the same keys binds
        // SaveEdit (saveEditShortcut), the nearer binding, so it wins while the editor has focus.
        .command(StudioActions.ClickerStart, enabled = true) {
            workspace.switchMode(if (workspace.mode == StudioMode.Present) StudioMode.Edit else StudioMode.Present)
        }
        .command(StudioActions.PresenterView) { workspace.onTogglePresenter?.invoke() }
        .command(StudioActions.ReviewInspect) { workspace.onToggleReviewInspect?.invoke() }
        .command(StudioActions.Timeline, block = workspace::toggleStudioTimeline)
        .command(StudioActions.DetachedTimeline, block = workspace::toggleDetachedTimeline)
        .command(StudioActions.DeckTheme, block = workspace::toggleDesignSystemEditor)
        .command(StudioActions.Issues, block = workspace::toggleDeckLinter)
        .command(StudioActions.Overview, block = workspace::toggleOverview)
        .command(StudioActions.KeyboardShortcuts) { workspace.shortcutsDialogOpen = true }
        .command(StudioActions.AddBuildStep, enabled = keysFree && editing) { workspace.addBuildStep() }
        .command(StudioActions.Undo) { workspace.undo() }
        .command(StudioActions.Redo) { workspace.redo() }
    StudioActions.SwitchToDeck.forEachIndexed { index, action ->
        bindings = bindings.command(action) { workspace.onSelectDeckByIndex?.invoke(index) }
    }
    bindings
}
