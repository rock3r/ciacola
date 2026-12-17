@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import dev.bnorm.storyboard.easel.isEnterKey
import dev.sebastiano.ciacola.ui.shortcut.EscapeHoldLatch
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.claimKeyEvent
import org.jetbrains.jewel.ui.component.SpeedSearchScope

/** A key-down that types a character into the speed search: no Ctrl, Meta or Alt, and not `Space`. */
private fun KeyEvent.typesSearchCharacter(): Boolean {
    if (type != KeyEventType.KeyDown || isCtrlPressed || isMetaPressed || isAltPressed) return false
    if (key == Key.Spacebar || key.isEnterKey() || key == Key.Tab) return false
    // Keys that type nothing (F10, Shift alone) carry AWT's CHAR_UNDEFINED, not a character.
    val code = utf16CodePoint
    return code > 0x20 && code != 0x7F && code != java.awt.event.KeyEvent.CHAR_UNDEFINED.code && !Character.isISOControl(code)
}

private val SearchEditKeys = setOf(Key.Backspace, Key.Delete, Key.Escape)

/**
 * Gives typed characters to [scope]'s speed search while the list or tree under this modifier holds
 * focus. Studio's Layers tree and the Review comments list use it. Typed characters come before the
 * keymap, so a typed `K` searches instead of playing the timeline. `Backspace`, `Delete` and `Esc`
 * belong to the search only while it shows: the first `Esc` clears it, the next one reaches the
 * Studio Esc chain. A held `Esc` is one press (#513): [escapeLatch] keeps its auto-repeats from the
 * Esc chain until the key-up, like the keymap's `OnceUntilRelease`. The arrows, `Home`, `End`,
 * `Enter` and `Space` stay with the list's own keys. While [enabled] is `false` (for example, while a
 * name is being edited in place), every key goes to the focused field.
 */
fun Modifier.speedSearchTypingKeys(
    scope: SpeedSearchScope,
    escapeLatch: EscapeHoldLatch,
    enabled: () -> Boolean = { true },
): Modifier =
    // Key claims see only key-downs: the key-up that ends a held Esc comes through Compose.
    onPreviewKeyEvent { event ->
        if (enabled() && event.type == KeyEventType.KeyUp && event.key == Key.Escape) escapeLatch.isHeldRepeat(event) else false
    }.claimKeyEvent(
        matcher = { event ->
            enabled() && (event.typesSearchCharacter() ||
                (event.type == KeyEventType.KeyDown && event.key == Key.Escape && escapeLatch.isLatched) ||
                (event.type == KeyEventType.KeyDown && scope.speedSearchState.isVisible && event.key in SearchEditKeys))
        },
    ) { event ->
        if (event.key != Key.Escape) {
            scope.processKeyEvent(event)
        } else if (!escapeLatch.isHeldRepeat(event)) {
            scope.processKeyEvent(event)
            escapeLatch.latch()
        }
    }
