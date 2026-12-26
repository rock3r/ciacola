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
 *   character in its place, for the rare note that needs one. [onInsertTab] types it. The default edits
 *   [state] directly, which runs no [InputTransformation], so a field that records its edits in one
 *   must pass its own.
 *
 * Apply it to the field's own modifier, before its focus target.
 */
fun Modifier.multiLineTextFieldTabKeys(
    state: TextFieldState,
    enabled: Boolean = true,
    next: FocusRequester? = null,
    onInsertTab: () -> Unit = { state.insertTabCharacter() },
): Modifier = this
    .then(MultiLineTabKeysElement(enabled, next))
    .shortcut(StudioActions.InsertTabCharacter, enabled = enabled, onInvoke = onInsertTab)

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

// `\r\n` and `\r`, the vertical tab PowerPoint and Word copy for a soft line break, and Unicode's line and
// paragraph separators, which Keynote and Pages copy. Builds and magic text split lines only at `\n`.
private val OtherLineBreaks = Regex("\r\n|[\r\u000B\u2028\u2029]")
private val CarriageReturns = Regex("\r\n?")

/** This text with `\n` for every other line break an app may copy, as [LineFeedsOnly] leaves a field. */
fun String.withLineFeedsOnly(): String = replace(OtherLineBreaks, "\n")

/** Keeps `\n` as the only line break in a multi-line text field: a paste brings those of the app it comes from. */
object LineFeedsOnly : InputTransformation {
    override fun TextFieldBuffer.transformInput() = replaceWithLineFeeds(OtherLineBreaks)
}

/** [LineFeedsOnly] for code, where a vertical tab or a Unicode separator can be meant and stays. */
object CodeLineFeedsOnly : InputTransformation {
    override fun TextFieldBuffer.transformInput() = replaceWithLineFeeds(CarriageReturns)
}

private fun TextFieldBuffer.replaceWithLineFeeds(lineBreaks: Regex) {
    val found = lineBreaks.findAll(asCharSequence().toString()).map { it.range }.toList()
    if (found.isEmpty()) return
    // Each `\r\n` before an index moves it back by one.
    fun moved(index: Int) = index - found.filter { it.first < index }.sumOf { it.last - it.first }
    val caret = TextRange(moved(selection.start), moved(selection.end))
    // From the end, so the ranges still to replace stay right.
    for (range in found.asReversed()) replace(range.first, range.last + 1, "\n")
    selection = caret
}

/** Replaces the selection of this field with one tab character and puts the caret after it. */
fun TextFieldState.insertTabCharacter() {
    edit {
        val start = selection.min
        replace(start, selection.max, "\t")
        selection = TextRange(start + 1)
    }
}
