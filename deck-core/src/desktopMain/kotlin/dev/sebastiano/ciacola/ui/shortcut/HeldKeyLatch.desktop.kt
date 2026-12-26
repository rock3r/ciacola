package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type

/**
 * Tells a new key press from the auto-repeats of a held key, for a raw key claim (`claimKeyEvent`),
 * which has no `ShortcutRepeatPolicy`. A keymap binding uses `ShortcutRepeatPolicy.OnceUntilRelease`
 * instead.
 *
 * Pass every claimed key-down to [isRepeat], also those that may repeat: another key ends the press.
 * Apply [releasesHeldKey] with the claim, so the key-up ends it too. Like the keymap engine's latch,
 * the press also ends after [quietMillis] without a key-down, because a key-up can get lost.
 */
class HeldKeyLatch(
    private val quietMillis: Long = DEFAULT_QUIET_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var heldKey: Key? = null
    private var lastDownMillis = 0L

    /** Records the key-down [event], and returns whether it repeats the press before it. */
    fun isRepeat(event: KeyEvent): Boolean {
        val now = clock()
        val repeats = event.key == heldKey && now - lastDownMillis < quietMillis
        heldKey = event.key
        lastDownMillis = now
        return repeats
    }

    internal fun onKeyUp(key: Key) {
        if (key == heldKey) heldKey = null
    }

    internal fun onFocusLost() {
        heldKey = null
    }

    private companion object {
        /** The keymap engine's own `OnceUntilRelease` latch window. */
        const val DEFAULT_QUIET_MILLIS = 1_200L
    }
}

/** Ends the press that [latch] holds when its key goes up, or when this node loses the focus. Consumes nothing. */
fun Modifier.releasesHeldKey(latch: HeldKeyLatch): Modifier = this
    .onFocusChanged { if (!it.hasFocus) latch.onFocusLost() }
    .onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyUp) latch.onKeyUp(event.key)
        false
    }
