@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyInputModifierNode
import androidx.compose.ui.input.key.type
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalFocusManager
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * Tab keys for a multi-line text field (Speaker Notes, the Ask Agent and review composers), as the
 * Studio focus rule asks (#513):
 * - `Tab` moves focus to the next control, as it does everywhere else. A multi-line field would
 *   otherwise type a tab character, and the keyboard could never leave it. `Shift+Tab` already
 *   moves back: a text field does not take it.
 * - [next], when given, is the control or focus group that `Tab` focuses. A field in a native popup
 *   window needs it: Jewel gives the popup the composition locals of the window under it, so
 *   `LocalFocusManager` there moves focus in that window, not in the popup. With [next], `Tab` never
 *   uses that focus manager, so focus stays inside the popup. A group gets focus at its first
 *   enabled control.
 * - [StudioActions.InsertTabCharacter] (`⌥Tab`, `Ctrl+Tab` on Linux and Windows) types a tab
 *   character in its place, for the rare note that needs one.
 *
 * Apply it to the field's own modifier, before its focus target.
 */
fun Modifier.multiLineTextFieldTabKeys(
    state: TextFieldState,
    enabled: Boolean = true,
    next: FocusRequester? = null,
): Modifier = this
    .then(MultiLineTabKeysElement(enabled, next))
    .shortcut(StudioActions.InsertTabCharacter, enabled = enabled) { state.insertTabCharacter() }

private data class MultiLineTabKeysElement(
    private val enabled: Boolean,
    private val next: FocusRequester?,
) : ModifierNodeElement<MultiLineTabKeysNode>() {
    override fun create() = MultiLineTabKeysNode(enabled, next)

    override fun update(node: MultiLineTabKeysNode) {
        node.enabled = enabled
        node.next = next
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "multiLineTextFieldTabKeys"
        properties["enabled"] = enabled
    }
}

/** Moves focus on a plain `Tab` before the field sees it; the focus manager is read when the key arrives. */
private class MultiLineTabKeysNode(
    var enabled: Boolean,
    var next: FocusRequester?,
) : Modifier.Node(), KeyInputModifierNode, CompositionLocalConsumerModifierNode {
    override fun onPreKeyEvent(event: KeyEvent): Boolean {
        val plainTab = event.key == Key.Tab && !event.isAltPressed && !event.isCtrlPressed &&
            !event.isMetaPressed && !event.isShiftPressed
        if (!enabled || !plainTab) return false
        if (event.type == KeyEventType.KeyDown) {
            // The default direction (Enter) also works on a focus group. Next does not: Compose
            // throws for it there, and Tab then went to the window under a popup (#513).
            val target = next
            if (target != null) target.requestFocus() else currentValueOf(LocalFocusManager).moveFocus(FocusDirection.Next)
        }
        return true
    }

    override fun onKeyEvent(event: KeyEvent): Boolean = false
}

/**
 * Keeps `\n` as the only line break in a multi-line text field. Some apps copy `\r` or `\r\n`, and a
 * paste puts them in the field as they are. The stage's text editor makes the same change to a paste.
 */
object LineFeedsOnly : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val typed = asCharSequence().toString()
        if ('\r' !in typed) return
        val caret = TextRange(typed.withLineFeeds(selection.start), typed.withLineFeeds(selection.end))
        // From the end, so the indices still to visit stay right.
        for (i in typed.indices.reversed()) {
            if (typed[i] == '\r') replace(i, i + 1, if (typed.getOrNull(i + 1) == '\n') "" else "\n")
        }
        selection = caret
    }

    /** Where [index] of this text is once each `\r\n` is one character. */
    private fun String.withLineFeeds(index: Int): Int =
        index - (0 until index).count { this[it] == '\r' && getOrNull(it + 1) == '\n' }
}

/** Replaces the selection of this field with one tab character and puts the caret after it. */
fun TextFieldState.insertTabCharacter() {
    edit {
        val start = selection.min
        replace(start, selection.max, "\t")
        selection = TextRange(start + 1)
    }
}
