@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.MenuBarScope
import androidx.compose.ui.window.MenuScope
import dev.sebastiano.ciacola.core.logging.CiacolaLogging
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioCommandGate
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction

/** App-level commands the File and View menus need beyond [StudioWorkspaceController]. */
class StudioMenuActions(
    val onOpenDeck: () -> Unit,
    val onExportPdf: () -> Unit,
    val onExportVideo: () -> Unit,
    val isExporting: Boolean,
    val reducedMotion: Boolean,
    val onToggleReducedMotion: () -> Unit,
    val ambientLoopsPaused: Boolean,
    val onToggleAmbientLoopsPaused: () -> Unit,
    /** Opens Quick Jump (the App Bar breadcrumb's action); `null` leaves the breadcrumb as plain text. */
    val onOpenQuickJump: (() -> Unit)? = null,
)

/**
 * Studio's File, Edit and View menus. Labels and accelerators come from
 * [StudioWorkspaceController.keymap], so every accelerator uses the host OS's primary modifier.
 */
@Composable
fun MenuBarScope.StudioMenus(workspace: StudioWorkspaceController, actions: StudioMenuActions) {
    Menu("File") {
        CommandItem(workspace, StudioActions.OpenDeck, onClick = actions.onOpenDeck)
        Separator()
        CommandItem(workspace, StudioActions.ExportPdf, enabled = !actions.isExporting, onClick = actions.onExportPdf)
        CommandItem(workspace, StudioActions.ExportVideo, enabled = !actions.isExporting, onClick = actions.onExportVideo)
    }
    Menu("Edit") {
        // A focused text field owns its own undo stack, so document undo/redo steps aside entirely:
        // no accelerator a native menu bar could consume before the field sees the key. A captured
        // keyboard specimen likewise keeps every key, so the accelerators go away while it holds
        // capture, but an explicit menu click still undoes the document.
        val textEditing = workspace.isTextEditingActive
        val withShortcut = !textEditing && !workspace.isKeyboardCapturedBySpecimen
        CommandItem(
            workspace,
            StudioActions.Undo,
            enabled = workspace.store.canUndo && !textEditing,
            withShortcut = withShortcut,
            onClick = { workspace.undo() },
        )
        CommandItem(
            workspace,
            StudioActions.Redo,
            enabled = workspace.store.canRedo && !textEditing,
            withShortcut = withShortcut,
            onClick = { workspace.redo() },
        )
        Separator()
        CommandItem(
            workspace,
            StudioActions.AddBuildStep,
            enabled = workspace.mode == StudioMode.Edit && !workspace.store.isReadOnly,
            withShortcut = withShortcut,
            onClick = { workspace.addBuildStep() },
        )
        CommandItem(
            workspace,
            StudioActions.AskAgent,
            enabled = !workspace.isAudiencePresenting,
            withShortcut = withShortcut,
            onClick = { workspace.askAgentAbout() },
        )
    }
    Menu("Slide") {
        val enabled = workspace.canEditSlides && !workspace.isTextEditingActive
        StudioActions.SlideOperations.forEach { CommandItem(workspace, it, enabled, !workspace.isTextEditingActive) { workspace.runSlideOperation(it) } }
        val skipped = workspace.skippedSlideMenuItems()
        Menu("Skipped Slides", enabled = enabled && skipped.isNotEmpty()) { skipped.forEach { (label, unskip) -> Item(label, onClick = unskip) } }
    }
    Menu("View") {
        // Like the window's key handler, View accelerators yield while a text field or a captured
        // keyboard specimen owns the keyboard (a native menu bar would otherwise take keys such as
        // F7 first). The items stay clickable.
        val withShortcut = !workspace.isTextEditingActive && !workspace.isKeyboardCapturedBySpecimen
        StudioMode.entries.forEachIndexed { index, mode ->
            val action = StudioActions.Modes[index]
            RadioButtonItem(
                text = action.title,
                selected = workspace.mode == mode,
                shortcut = if (withShortcut) workspace.keymap.keyShortcut(action) else null,
                onClick = { workspace.runCommand(action, StudioCommandGate.Origin.Menu) { workspace.switchMode(mode) } },
            )
        }
        Separator()
        ToggleItem(
            workspace,
            StudioActions.Timeline,
            workspace.isTimelineTracksOpen,
            withShortcut,
            workspace::toggleStudioTimeline,
        )
        ToggleItem(
            workspace,
            StudioActions.Inspector,
            workspace.isInspectorVisible,
            withShortcut,
            workspace::toggleInspector,
        )
        ToggleItem(
            workspace,
            StudioActions.DeckTheme,
            workspace.themeSheetOpen,
            withShortcut,
            workspace::toggleDesignSystemEditor,
        )
        ToggleItem(workspace, StudioActions.Issues, workspace.issuesDockOpen, withShortcut, workspace::toggleDeckLinter)
        ToggleItem(workspace, StudioActions.Overview, workspace.overviewOpen, withShortcut, workspace::toggleOverview)
        Separator()
        ToggleItem(
            workspace,
            StudioActions.ReducedMotion,
            actions.reducedMotion,
            withShortcut,
            actions.onToggleReducedMotion,
        )
        ToggleItem(
            workspace,
            StudioActions.PauseAmbientLoops,
            actions.ambientLoopsPaused,
            withShortcut,
            actions.onToggleAmbientLoopsPaused,
        )
    }
    Menu("Help") {
        CommandItem(
            workspace,
            StudioActions.KeyboardShortcuts,
            withShortcut = !workspace.isTextEditingActive && !workspace.isKeyboardCapturedBySpecimen,
            onClick = { workspace.shortcutsDialogOpen = true },
        )
        Separator()
        CommandItem(workspace, StudioActions.ShowLogFile, onClick = { CiacolaLogging.revealLogFile() })
    }
}

@Composable
private fun MenuScope.CommandItem(
    workspace: StudioWorkspaceController,
    action: JewelAction,
    enabled: Boolean = true,
    withShortcut: Boolean = true,
    onClick: () -> Unit,
) {
    Item(
        text = action.title,
        enabled = enabled,
        shortcut = if (withShortcut) workspace.keymap.keyShortcut(action) else null,
        onClick = { workspace.runCommand(action, StudioCommandGate.Origin.Menu, onClick) },
    )
}

@Composable
private fun MenuScope.ToggleItem(
    workspace: StudioWorkspaceController,
    action: JewelAction,
    checked: Boolean,
    withShortcut: Boolean,
    onToggle: () -> Unit,
) {
    CheckboxItem(
        text = action.title,
        checked = checked,
        shortcut = if (withShortcut) workspace.keymap.keyShortcut(action) else null,
        onCheckedChange = { workspace.runCommand(action, StudioCommandGate.Origin.Menu, onToggle) },
    )
}
