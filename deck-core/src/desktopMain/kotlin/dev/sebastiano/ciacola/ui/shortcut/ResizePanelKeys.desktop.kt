package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import org.jetbrains.jewel.foundation.shortcut.JewelActionDefinition
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * The default bindings of the Resize Panel keys (#200). They are IntelliJ's Resize Tool Window keys:
 * `⌃⌥` and an arrow on macOS, `Ctrl+Alt+Shift` and an arrow on Linux and Windows. `Home` and `End` with
 * the same modifiers make the panel as small or as large as its splitter allows.
 */
internal fun resizePanelDefinitions(isMac: Boolean): List<JewelActionDefinition> {
    fun chord(key: Key) = JewelKeySequence(JewelKeyStroke(key = key, ctrl = true, alt = true, shift = !isMac))
    return listOf(
        JewelActionDefinition(StudioActions.ResizePanelLeft, listOf(chord(Key.DirectionLeft))),
        JewelActionDefinition(StudioActions.ResizePanelRight, listOf(chord(Key.DirectionRight))),
        JewelActionDefinition(StudioActions.ResizePanelUp, listOf(chord(Key.DirectionUp))),
        JewelActionDefinition(StudioActions.ResizePanelDown, listOf(chord(Key.DirectionDown))),
        JewelActionDefinition(StudioActions.ResizePanelToMinimum, listOf(chord(Key.MoveHome))),
        JewelActionDefinition(StudioActions.ResizePanelToMaximum, listOf(chord(Key.MoveEnd))),
    )
}

/**
 * Binds the Resize Panel keys for a panel. Put it on the panel's root, so the keys work wherever the
 * focus is inside the panel. A `null` callback leaves that key unbound here, so an outer panel can
 * still take it. [enabled] is off while presenting.
 */
fun Modifier.resizePanelKeys(
    enabled: Boolean = true,
    onLeft: (() -> Unit)? = null,
    onRight: (() -> Unit)? = null,
    onUp: (() -> Unit)? = null,
    onDown: (() -> Unit)? = null,
    onMinimum: (() -> Unit)? = null,
    onMaximum: (() -> Unit)? = null,
): Modifier = this
    .shortcut(StudioActions.ResizePanelLeft, enabled = enabled && onLeft != null) { onLeft?.invoke() }
    .shortcut(StudioActions.ResizePanelRight, enabled = enabled && onRight != null) { onRight?.invoke() }
    .shortcut(StudioActions.ResizePanelUp, enabled = enabled && onUp != null) { onUp?.invoke() }
    .shortcut(StudioActions.ResizePanelDown, enabled = enabled && onDown != null) { onDown?.invoke() }
    .shortcut(StudioActions.ResizePanelToMinimum, enabled = enabled && onMinimum != null) { onMinimum?.invoke() }
    .shortcut(StudioActions.ResizePanelToMaximum, enabled = enabled && onMaximum != null) { onMaximum?.invoke() }
