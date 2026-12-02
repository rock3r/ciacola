@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelShortcutHostState

/**
 * A window's shortcut host for tests: its resolver root, so `performKeyInput` drives real keymap
 * dispatch, over [keymap]. Put bindings after it in the chain or in its content.
 */
fun Modifier.shortcutTestHost(keymap: StudioKeymap = StudioKeymap.Default): Modifier = composed {
    val host = remember(keymap) { JewelShortcutHostState(keymap.registry) { keymap.keymap } }
    then(host.resolverRootModifier)
}

/**
 * The Story window's keys for tests, as production wires them: a shortcut host over the
 * workspace's keymap, Studio's command bindings, any [extraBindings], and the stage's remaining
 * hand-written keys (`handleStudioPreviewKey`: the Escape chain and the authoring keys).
 */
fun Modifier.studioKeyTestHost(
    workspace: StudioWorkspaceController,
    allowStageAuthoringShortcuts: Boolean = true,
    extraBindings: Modifier = Modifier,
): Modifier = this
    .shortcutTestHost(workspace.keymap)
    .studioCommandBindings(workspace)
    .then(extraBindings)
    .onPreviewKeyEvent { workspace.handleStudioPreviewKey(it, allowStageAuthoringShortcuts) }

/** The keymap's primary modifier key on the host OS: `⌘` on macOS, `Ctrl` elsewhere. */
val PrimaryModifierKey: androidx.compose.ui.input.key.Key
    get() = if (org.jetbrains.skiko.hostOs.isMacOS) {
        androidx.compose.ui.input.key.Key.MetaLeft
    } else {
        androidx.compose.ui.input.key.Key.CtrlLeft
    }
