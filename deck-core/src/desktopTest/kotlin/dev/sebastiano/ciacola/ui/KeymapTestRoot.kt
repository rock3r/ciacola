package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost

/** A window's shortcut host for a test scene: claims and keymap bindings dispatch only below one. */
fun Modifier.keymapTestRoot(): Modifier = composed { this.then(rememberStudioShortcutHost().resolverRootModifier) }

/** [ComposeUiTest.setContent] under a shortcut host, like a window's content. */
@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.setKeymapContent(content: @Composable () -> Unit) {
    setContent { Box(Modifier.keymapTestRoot()) { content() } }
}
