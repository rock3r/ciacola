package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.Key
import dev.sebastiano.ciacola.inspector.sync.LocalSyncDialogsDrawInline
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import org.jetbrains.skiko.hostOs

/**
 * A window's shortcut host for a test scene, as a modifier on its root: the inspector's keymap
 * bindings (`⌘⏎` / `Ctrl+Enter` saves an edit) dispatch only below one.
 */
fun Modifier.keymapTestRoot(): Modifier = composed { this.then(rememberStudioShortcutHost().resolverRootModifier) }

/** The keymap's primary modifier key on the host OS: `⌘` on macOS, `Ctrl` elsewhere. */
val PrimaryModifierKey: Key
    get() = if (hostOs.isMacOS) Key.MetaLeft else Key.CtrlLeft

/**
 * [ComposeUiTest.setContent] under a shortcut host, like a window's content. The sync dialogs draw
 * inline, because a test reads only the nodes of its own window.
 */
@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.setKeymapContent(content: @Composable () -> Unit) {
    setContent {
        CompositionLocalProvider(LocalSyncDialogsDrawInline provides true) {
            Box(Modifier.keymapTestRoot()) { content() }
        }
    }
}
