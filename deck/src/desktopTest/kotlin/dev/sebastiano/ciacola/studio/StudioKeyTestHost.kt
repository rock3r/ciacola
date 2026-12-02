@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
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
 * workspace's keymap, Studio's command bindings, the Escape chain and stage authoring bindings
 * ([studioStageBindings]), then any [extraBindings] (nearer, as the presenter's stage keys are).
 */
fun Modifier.studioKeyTestHost(
    workspace: StudioWorkspaceController,
    allowStageAuthoringShortcuts: Boolean = true,
    extraBindings: Modifier = Modifier,
): Modifier = this
    .shortcutTestHost(workspace.keymap)
    .studioCommandBindings(workspace)
    .studioStageBindings(workspace, allowStageAuthoringShortcuts)
    .then(extraBindings)

/** The keymap's primary modifier key on the host OS: `⌘` on macOS, `Ctrl` elsewhere. */
val PrimaryModifierKey: androidx.compose.ui.input.key.Key
    get() = if (org.jetbrains.skiko.hostOs.isMacOS) {
        androidx.compose.ui.input.key.Key.MetaLeft
    } else {
        androidx.compose.ui.input.key.Key.CtrlLeft
    }

/** [ComposeUiTest.setContent] under a shortcut host, like a window's content. */
@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.setKeymapContent(content: @Composable () -> Unit) {
    setContent { Box(Modifier.shortcutTestHost()) { content() } }
}
