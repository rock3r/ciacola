@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelAction
import org.jetbrains.jewel.foundation.shortcut.JewelShortcutHostState
import org.jetbrains.jewel.foundation.shortcut.ProvideJewelShortcutHost
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * Remembers the shortcut host of one window. Every key a window handles goes through it: keymap
 * bindings (`Modifier.shortcut`) and focused claims, resolved against [keymap].
 */
@Composable
fun rememberStudioShortcutHost(keymap: StudioKeymap = StudioKeymap.Default): JewelShortcutHostState =
    remember(keymap) { JewelShortcutHostState(keymap.registry) { keymap.keymap } }

/**
 * A window's content root for [host]: installs its resolver root, which dispatches the window's
 * keys, and provides the host to the content.
 *
 * The host is deliberately not passed to the window's own key hook. That hook also sees the keys
 * of Compose popups drawn in the window (such as the quick slide jump), and the
 * window's content keeps its focus while such a popup is open, so window-level dispatch would run
 * the content's bindings on keys meant for the popup. The resolver root only sees keys sent to the
 * window's content. Editors drawn inside the content itself, such as the stage's inline text
 * editor, are under the resolver root and must bind their own keys (see [saveEditShortcut]).
 *
 * Bindings take part only while their subtree has focus, so each window also needs a focused node.
 */
@Composable
fun StudioShortcutRoot(
    host: JewelShortcutHostState,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    ProvideJewelShortcutHost(host) {
        Box(modifier.fillMaxSize().then(host.resolverRootModifier)) { content() }
    }
}

/**
 * Gives a focused editor every key that a keymap action would take from an outer binding, except
 * the actions in [except]: a disabled binding of each action that blocks the outer ones.
 *
 * Like any binding, it must come before `focusable()` in the editor's modifier chain.
 */
fun Modifier.yieldShortcutsToEditor(
    keymap: StudioKeymap = StudioKeymap.Default,
    except: Set<JewelAction> = emptySet(),
): Modifier = keymap.definitions()
    .map { it.action }
    .filterNot { it in except }
    .fold(this) { modifier, action ->
        modifier.shortcut(action, enabled = false, blocksOuterBindings = true, onInvoke = NoOp)
    }

/**
 * Binds [StudioActions.SaveEdit] (`⌘⏎` / `Ctrl+Enter`) to [onSave] on a multi-line editor. While the
 * editor has focus its binding is the nearest one, so it takes the keys from the window's
 * [StudioActions.ClickerStart] binding. Plain Enter stays a new line.
 *
 * It fires once per press ([ShortcutRepeatPolicy.OnceUntilRelease]). Saving usually hands focus back to
 * the stage, so without the latch the repeats of a held `⌘⏎` would reach the clicker toggle there and
 * start presenting.
 *
 * Like any binding, it must come before `focusable()` in the editor's modifier chain.
 */
fun Modifier.saveEditShortcut(enabled: Boolean = true, onSave: () -> Unit): Modifier =
    shortcut(
        StudioActions.SaveEdit,
        enabled = enabled,
        repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
        onInvoke = onSave,
    )

private val NoOp: () -> Unit = {}
