package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.KeyboardShortcutsPanel
import dev.sebastiano.ciacola.ui.shortcut.StudioShortcutReference
import org.jetbrains.jewel.foundation.theme.JewelTheme

/** Help ▸ Keyboard Shortcuts…: a searchable reference of every Studio shortcut. `Esc` closes it. */
@Composable
internal fun StudioShortcutsDialog(workspace: StudioWorkspaceController) {
    if (!workspace.shortcutsDialogOpen) return
    val isDark = JewelTheme.isDark
    val rows = remember(workspace.keymap) { StudioShortcutReference.rows(workspace.keymap.isMac, workspace.keymap) }
    val close = { workspace.shortcutsDialogOpen = false }
    DialogWindow(
        onCloseRequest = close,
        state = rememberDialogState(width = 560.dp, height = 640.dp),
        title = "Keyboard Shortcuts",
        onPreviewKeyEvent = { event ->
            if (event.key == Key.Escape && event.type == KeyEventType.KeyDown) {
                close()
                true
            } else {
                false
            }
        },
    ) {
        CiacolaJewelTheme(isDark = isDark) {
            Box(Modifier.fillMaxSize().background(JewelTheme.globalColors.panelBackground)) {
                KeyboardShortcutsPanel(rows)
            }
        }
    }
}
