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

    /** The same for a [build] of [node]. Its duration then sets the length of the typing, also next to a spring. */
    fun typesWholeText(build: Build, node: NodeSpec): Boolean = when (build) {
        is Build.Enter -> typesWholeText(build.effect, build.by, node)
        is Build.Exit -> typesWholeText(build.effect, build.by, node)
        is Build.Emphasis -> typesWholeText(build.effect, build.by, node)
        is Build.Change, is Build.Playback, is Build.Sim -> false
    }

    /**
     * Fits the keystrokes of [schedule] into [durationMs] when the build sets one: the last
     * keystroke then lands at the end of the build, and the gaps keep their (jittered) rhythm.
     * Keystrokes that all start together (a single character) land at the end of the build.
     * Without a duration the typing speed sets the length.
     *
     * [schedule] has the automatic start of every keystroke. The hand-set starts go on top of the
     * result ([PieceSchedule.withManualStarts]). They are never scaled, and they do not move the others.
     */
    fun fitToDuration(schedule: PieceSchedule, durationMs: Int?): PieceSchedule {
        if (schedule.slots.isEmpty()) return schedule
        if (durationMs == null) return schedule.copy(typing = TypingLength(schedule.spanMs, fitsDuration = false))
        val lastStart = schedule.slots.maxOf { it.startMs }
        val keystroke = schedule.slots.first().durationMs.coerceAtMost(durationMs)
        val target = (durationMs - keystroke).coerceAtLeast(0)
        val slots = if (lastStart <= 0) {
            schedule.slots.map { it.copy(startMs = target, durationMs = keystroke) }
        } else {
            val scale = target.toDouble() / lastStart
            schedule.slots.map { it.copy(startMs = (it.startMs * scale).roundToInt(), durationMs = keystroke) }
        }
        return schedule.copy(slots = slots, typing = TypingLength(durationMs, fitsDuration = true))
    }

    /**
     * How long a track with the pieces of [schedule] plays. Typing with a duration takes at least that
     * long, also when its last letter has an earlier hand-set start. A hand-set start after the end of
     * the typing makes the track longer.
     */
    fun trackSpanMs(schedule: PieceSchedule): Int {
        val typing = schedule.typing?.takeIf { it.fitsDuration } ?: return schedule.spanMs
        return maxOf(schedule.spanMs, typing.ms)
    }

    /**
     * The duration that brings a typing bar with the pieces of [schedule] closest to [spanMs]. The bar
     * cannot end before a hand-set letter. While it is that letter that ends the bar, a shorter span
     * keeps the length of the typing. Otherwise the other letters would spread out as the bar gets shorter.
     */
    fun durationForSpan(schedule: PieceSchedule?, spanMs: Int): Int {
        val typedMs = schedule?.typing?.ms ?: return spanMs
        return if (spanMs > typedMs && spanMs < schedule.spanMs) typedMs else spanMs
    }
}

/**
 * The length [ms] of whole-text typing, from the automatic starts of its letters. With [fitsDuration]
 * the build or its phase sets that length. Without it, the typing speed does.
 */
data class TypingLength(val ms: Int, val fitsDuration: Boolean)
