package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaDialogWindow
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import dev.sebastiano.ciacola.ui.shortcut.KeyboardShortcutsPanel
import dev.sebastiano.ciacola.ui.shortcut.StudioPopupShortcutRoot
import dev.sebastiano.ciacola.ui.shortcut.StudioShortcutReference
import dev.sebastiano.ciacola.ui.shortcut.escapeClearsQueryFirst

/**
 * Help ▸ Keyboard Shortcuts…: a searchable reference of every Studio shortcut. The first `Esc`
 * clears the search text, and `Esc` with no search text closes it (#513).
 *
 * It opens centred on the Story window and stays on its screen. Over a small Story window it
 * shrinks to fit inside it, down to [ShortcutsDialogMinimumSize].
 */
@Composable
internal fun StudioShortcutsDialog(workspace: StudioWorkspaceController) {
    if (!workspace.shortcutsDialogOpen) return
    val rows = remember(workspace.keymap) { StudioShortcutReference.rows(workspace.keymap.isMac, workspace.keymap) }
    val close = { workspace.shortcutsDialogOpen = false }
    val query = rememberTextFieldState()
    val escapeLatch = remember { EscapeHoldLatch() }
    CiacolaDialogWindow(
        title = "Keyboard Shortcuts",
        size = ShortcutsDialogSize,
        minimumSize = ShortcutsDialogMinimumSize,
        resizable = true,
        onCloseRequest = close,
        onPreviewKeyEvent = { event -> escapeClearsQueryFirst(event, query, escapeLatch, close) },
    ) {
        // A shortcut root of its own, so the list's arrow keys dispatch inside the dialog.
        StudioPopupShortcutRoot(modifier = Modifier.fillMaxSize(), keymap = workspace.keymap) {
            KeyboardShortcutsPanel(rows, queryState = query)
        }
    }
}

private val ShortcutsDialogSize = DpSize(560.dp, 640.dp)
internal val ShortcutsDialogMinimumSize = DpSize(400.dp, 320.dp)
