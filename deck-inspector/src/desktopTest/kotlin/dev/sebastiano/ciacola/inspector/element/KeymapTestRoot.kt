package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.Key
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
