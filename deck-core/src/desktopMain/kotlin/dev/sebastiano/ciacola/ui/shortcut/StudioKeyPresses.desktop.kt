@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import java.awt.KeyboardFocusManager
import java.beans.PropertyChangeListener
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke

/** The [StudioKeyPresses] of the windows below, or null where nothing tracks key presses. */
val LocalStudioKeyPresses: ProvidableCompositionLocal<StudioKeyPresses?> = staticCompositionLocalOf { null }

/**
 * The key that is down now, across all of Studio's windows. A command that opens, closes or resizes
 * windows calls [spendCurrentPress], and the rest of that press (its auto-repeats) then does nothing
 * in any window.
 *
 * `ShortcutRepeatPolicy.OnceUntilRelease` is not enough for such a command. Each window has its own
 * shortcut host, and a host forgets the held key when its window loses focus. Going full screen and
 * opening a window can both move the focus, so the next repeat would count as a new press.
 *
 * AWT does not mark repeats, and macOS can drop a key-up while windows change. So a press ends with:
 * - its key-up, in any window;
 * - a key-down of another key, because only the last key pressed repeats;
 * - no key-down for [REPEAT_QUIET_MILLIS], or [FIRST_REPEAT_QUIET_MILLIS] before the first repeat.
 *   This counts only time in which a window had the focus, and it starts again when the focus comes
 *   back. It uses the times of the key events, so a busy UI thread does not end a press.
 *
 * After a dropped key-up, a new press of the same key within that quiet time cannot be told from a
 * repeat, so it is ignored. Its own key-up ends the wait, and the next press works.
 *
 * Use it on the UI thread only.
 */
class StudioKeyPresses(private val clock: () -> Long = System::currentTimeMillis) {
    private class Press(val key: Key, var lastActivityMillis: Long) {
        var quietMillis = FIRST_REPEAT_QUIET_MILLIS
        var spent = false
        var ignoredRepeats = 0

        fun hasEndedAt(millis: Long) = millis - lastActivityMillis >= quietMillis
    }

    private var press: Press? = null
    private var windowFocused = true

    /** Follows `KeyboardFocusManager`'s `focusedWindow`, which is null while no Studio window has the focus. */
    val focusedWindowListener: PropertyChangeListener = PropertyChangeListener { change ->
        if (windowFocused) onFocusLost()
        windowFocused = change.newValue != null
        if (windowFocused) onFocusGained()
    }

    /** Ignores the rest of the current key press. Does nothing when no key is down, as after a click. */
    fun spendCurrentPress() {
        val current = press ?: return
        if (current.spent) return
        current.spent = true
        logger.debug("{} acted; ignoring its repeats until it is released", current.key)
    }

    /** Sees each key event of a window before its shortcuts do. Returns whether to consume it. */
    fun onPreviewKeyEvent(event: KeyEvent): Boolean {
        if (JewelKeyStroke.isModifierOrUnmappable(event)) return false
        return when (event.type) {
            KeyEventType.KeyDown -> onKeyDown(event.key, event.awtEventOrNull?.`when` ?: clock())
            KeyEventType.KeyUp -> {
                onKeyUp(event.key)
                false
            }
            else -> false
        }
    }

    private fun onKeyDown(key: Key, atMillis: Long): Boolean {
        val current = press
        if (current == null || current.key != key || current.hasEndedAt(atMillis)) {
            if (current != null && current.spent) {
                logger.debug(
                    "{} ended without a key-up: another key is down, or it was quiet for {} ms",
                    current.key,
                    atMillis - current.lastActivityMillis,
                )
            }
            press = Press(key, atMillis)
            return false
        }
        val gap = atMillis - current.lastActivityMillis
        current.lastActivityMillis = maxOf(current.lastActivityMillis, atMillis)
        current.quietMillis = REPEAT_QUIET_MILLIS
        if (!current.spent) return false
        current.ignoredRepeats++
        if (current.ignoredRepeats == 1 || gap >= LOGGED_GAP_MILLIS) {
            logger.debug("Ignored a repeat of {}: {} ms after the last sign of it, handled {} ms late", key, gap, clock() - atMillis)
        }
        return true
    }

    private fun onKeyUp(key: Key) {
        val current = press ?: return
        if (current.key != key) return
        if (current.spent) logger.debug("{} released after {} ignored repeats", key, current.ignoredRepeats)
        press = null
    }

    private fun onFocusLost() {
        val current = press ?: return
        if (current.hasEndedAt(clock())) {
            press = null
        } else if (current.spent) {
            logger.debug("The focused window changed or lost the focus while {} was down", current.key)
        }
    }

    private fun onFocusGained() {
        val current = press ?: return
        val now = clock()
        if (current.spent) {
            logger.debug("A window has the focus, {} ms after the last sign of {}", now - current.lastActivityMillis, current.key)
        }
        current.lastActivityMillis = maxOf(current.lastActivityMillis, now)
        current.quietMillis = REPEAT_QUIET_MILLIS
    }

    companion object {
        /** The time without repeats after which a key counts as released. The shortcut hosts use the same. */
        const val REPEAT_QUIET_MILLIS: Long = 1_200

        /** The same before the first repeat, which a slow keyboard setting delays more than the later ones. */
        const val FIRST_REPEAT_QUIET_MILLIS: Long = 2_500

        private const val LOGGED_GAP_MILLIS = 500L
        private val logger = CiacolaLoggers.Present
    }
}

/** Shows the focus changes of this process's windows to [presses]. */
@Composable
fun TrackWindowFocusForKeyPresses(presses: StudioKeyPresses) {
    DisposableEffect(presses) {
        val focusManager = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        focusManager.addPropertyChangeListener(FOCUSED_WINDOW, presses.focusedWindowListener)
        onDispose { focusManager.removePropertyChangeListener(FOCUSED_WINDOW, presses.focusedWindowListener) }
    }
}

/** Shows the keys below to [presses], if any. It must come before the shortcut host's resolver root. */
internal fun Modifier.trackKeyPresses(presses: StudioKeyPresses?): Modifier =
    if (presses == null) this else onPreviewKeyEvent(presses::onPreviewKeyEvent)

private const val FOCUSED_WINDOW = "focusedWindow"
