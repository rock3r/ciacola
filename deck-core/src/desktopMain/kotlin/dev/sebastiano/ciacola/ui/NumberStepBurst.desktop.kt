package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.input.key.KeyEvent
import dev.sebastiano.ciacola.document.EditBurst
import dev.sebastiano.ciacola.ui.shortcut.HeldKeyLatch

/** Arrow steps of a number field closer together than this are one burst, as for a nudge on the stage. */
internal const val NUMBER_STEP_BURST_GAP_MS = 1_000L

/**
 * How long a held arrow may wait for its next repeat. The first repeat can take almost two seconds with the
 * slowest keyboard setting of macOS. It has a limit because a key-up can get lost.
 */
private const val HELD_STEP_GAP_MS = 3_000L

/** The time that number fields measure their step bursts with. Tests set it. */
internal val LocalNumberStepClock = staticCompositionLocalOf<() -> Long> { System::currentTimeMillis }

/** Tells which arrow steps of one number field belong together, so a held arrow is one undo step ([EditBurst]). */
internal class NumberStepBurst(private val clock: () -> Long) {
    private var nowMs = 0L
    private var lastAtMs = 0L
    private var lastTarget: Any? = null
    private var key: Any? = null

    /** Knows whether the arrow is still down. The field applies `releasesHeldKey` with it. */
    val held = HeldKeyLatch(HELD_STEP_GAP_MS) { nowMs }

    /** The merge key of the step that [event] makes on [target]: the key of the step before it, or a new one. */
    fun keyFor(event: KeyEvent, target: Any?): Any {
        nowMs = clock()
        val repeats = held.isRepeat(event)
        val joins = target == lastTarget && (repeats || nowMs - lastAtMs in 0..NUMBER_STEP_BURST_GAP_MS)
        lastAtMs = nowMs
        lastTarget = target
        return key?.takeIf { joins } ?: Any().also { key = it }
    }

    /** The next step starts a new undo step. */
    fun end() {
        key = null
    }
}
