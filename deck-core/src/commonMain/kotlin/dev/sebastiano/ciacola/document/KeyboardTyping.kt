package dev.sebastiano.ciacola.document

import kotlin.math.roundToInt

/**
 * `keyboard` on whole text. The effect always types character by character, so [SegmentPlanner]
 * plans a whole text node by character: one keystroke per character at the typing speed
 * (`charsPerSec`). Without this, the whole node got the effect's 50 ms keystroke as its whole
 * duration and the text appeared at once.
 */
object KeyboardTyping {

    /** Length of one keystroke slot: the `keyboard` declaration's default duration. */
    const val KEYSTROKE_MS: Int = 50

    /** The id of the effect that types text. */
    const val EFFECT_ID: String = "keyboard"

    /**
     * The duration that a new build of [decl] stores. `keyboard` stores none, so the typing speed sets its
     * length: its default duration is one keystroke, and a whole text that fits into it shows all at once.
     */
    fun newBuildDurationMs(decl: BuildEffectDeclaration): Int? = decl.defaultDurationMs.takeUnless { decl.id == EFFECT_ID }

    /** True when [effectId] is `keyboard` on a whole [node] that has text. */
    fun typesWholeText(effectId: String, by: DeliveryBy, node: NodeSpec): Boolean =
        effectId == EFFECT_ID && by == DeliveryBy.Whole && node.text != null

    /**
     * Fits the keystrokes of [schedule] into [durationMs] when the build sets one: the last
     * keystroke then lands at the end of the build, and the gaps keep their (jittered) rhythm.
     * Keystrokes that all start together (a single character) land at the end of the build.
     * Without a duration the typing speed sets the length.
     */
    fun fitToDuration(schedule: PieceSchedule, durationMs: Int?): PieceSchedule {
        if (durationMs == null || schedule.slots.isEmpty()) return schedule
        val lastStart = schedule.slots.maxOf { it.startMs }
        val keystroke = schedule.slots.first().durationMs.coerceAtMost(durationMs)
        val target = (durationMs - keystroke).coerceAtLeast(0)
        val slots = if (lastStart <= 0) {
            schedule.slots.map { it.copy(startMs = target, durationMs = keystroke) }
        } else {
            val scale = target.toDouble() / lastStart
            schedule.slots.map { it.copy(startMs = (it.startMs * scale).roundToInt(), durationMs = keystroke) }
        }
        return schedule.copy(slots = slots)
    }
}
