package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/**
 * Makes one physical `Esc` press run one step (#513), for `Esc` handlers that do not go through a
 * keymap binding with `ShortcutRepeatPolicy.OnceUntilRelease`.
 *
 * Pass every `Esc` event to [isHeldRepeat] first. It returns `true` for the auto-repeat key-downs and
 * the key-up of a latched press, which the handler must consume. After a key-down runs a step, call
 * [latch]. A step that closes the window or popup that receives the keys passes it as `onRelease`
 * instead: it then runs on the key-up, so no auto-repeat leaks into the window below and runs its
 * next step. Like the keymap engine, the repeat latch expires after [expiryMillis] without a repeat,
 * so a key-up lost to another window cannot block the next real press.
 */
class EscapeHoldLatch(
    private val expiryMillis: Long = DEFAULT_EXPIRY_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var latchedAt: Long? = null
    private var onRelease: (() -> Unit)? = null

    /** Whether an `Esc` press is latched. */
    val isLatched: Boolean
        get() = onRelease != null || latchedAt?.let { clock() - it < expiryMillis } == true

    /** Latches the current `Esc` press until its key-up, and runs [onRelease] on that key-up. */
    fun latch(onRelease: (() -> Unit)? = null) {
        latchedAt = clock()
        this.onRelease = onRelease
    }

    /** Returns `true` when [event] is a repeat or the key-up of a latched `Esc` press. */
    fun isHeldRepeat(event: KeyEvent): Boolean {
        if (event.key != Key.Escape) return false
        val held = isLatched
        when (event.type) {
            KeyEventType.KeyUp -> {
                val release = onRelease
                latchedAt = null
                onRelease = null
                release?.invoke()
            }
            KeyEventType.KeyDown -> if (held) latchedAt = clock() else latchedAt = null
        }
        return held
    }

    /**
     * The whole `Esc` handling of a popup whose `Esc` only closes it: runs [onClose] on the key-up and
     * takes every `Esc` event until then. Returns `false` for any other key.
     */
    fun closeOnRelease(event: KeyEvent, onClose: () -> Unit): Boolean {
        if (event.key != Key.Escape) return false
        if (!isHeldRepeat(event) && event.type == KeyEventType.KeyDown) latch(onRelease = onClose)
        return true
    }

    private companion object {
        /** The keymap engine's own `OnceUntilRelease` latch window. */
        const val DEFAULT_EXPIRY_MILLIS = 1_200L
    }
}
