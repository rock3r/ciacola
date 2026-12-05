package dev.sebastiano.ciacola.document

import kotlin.math.roundToInt

/**
 * Default sequencing of a text morph's exit, move and enter phases, like Keynote's Magic Move by word:
 * leaving words fade out first, kept words start moving halfway through that fade, and new words
 * start fading in two thirds of the way through the move.
 *
 * Only the timing fields that the deck leaves unset take a default. An explicit
 * `phases.<phase>.delayMs` or `durationMs` (on the morph, or inherited from the beat or transition)
 * always wins:
 * - An unset duration is a share of the morph's base duration `D` (the build's `durationMs`, or the
 *   transition's move duration): exit 40 %, move 60 %, enter 40 % when all three phases have pieces.
 * - An unset delay chains on the phases before it: the move starts when the exit is half done, and
 *   the enter starts when the move is two thirds done. A phase with no pieces adds no wait.
 *
 * With every field unset the morph spans exactly `D`, so the step keeps its length. When a phase has
 * no pieces, the other phases take its share of time (see [lengthFraction]).
 *
 * The planner and Studio's timeline both resolve timings here, so the rendered schedule, the
 * inspector's numbers and the timeline's resize maths never disagree.
 */
object TextMorphPhaseDefaults {
    /** Share of the exit that plays before the move starts. */
    const val MOVE_AFTER_EXIT_FRACTION: Double = 0.5

    /** Share of the move that plays before the enter starts. */
    const val ENTER_AFTER_MOVE_FRACTION: Double = 2.0 / 3.0

    /** A phase's resolved timing inside the morph, relative to the morph's start. */
    data class PhaseTiming(val delayMs: Int, val durationMs: Int, val curve: Curve) {
        val endMs: Int get() = delayMs + durationMs
    }

    /**
     * The default duration of [phase], as a share of the morph's base duration, for a morph that has
     * exiting pieces ([hasExit]) and entering pieces ([hasEnter]). The move phase always exists,
     * because every morph carries the `@size` slot. The shares make an all-default morph end at 1.0.
     */
    fun lengthFraction(phase: SlotPhase, hasExit: Boolean, hasEnter: Boolean): Double = when (phase) {
        SlotPhase.Exit -> if (hasEnter) 0.4 else 0.5
        SlotPhase.Move -> when {
            hasExit && hasEnter -> 0.6
            hasExit || hasEnter -> 0.75
            else -> 1.0
        }
        SlotPhase.Enter -> if (hasExit) 0.4 else 0.5
    }

    /**
     * Resolves the three phases' timings. [phases] holds the explicit fields; [baseDurationMs] is the
     * morph's base duration `D`; [fallbackCurve] applies to phases without their own curve.
     * [durationFor] turns a curve and a requested duration into the real duration (springs settle
     * on their own time).
     */
    fun resolve(
        phases: Phases?,
        hasExit: Boolean,
        hasEnter: Boolean,
        baseDurationMs: Int,
        fallbackCurve: Curve,
        durationFor: (curve: Curve, requestedMs: Int) -> Int,
    ): Map<SlotPhase, PhaseTiming> {
        fun timingOf(phase: SlotPhase): Timing? = when (phase) {
            SlotPhase.Exit -> phases?.exit
            SlotPhase.Move -> phases?.move
            SlotPhase.Enter -> phases?.enter
        }

        fun durationOf(phase: SlotPhase): Pair<Int, Curve> {
            val t = timingOf(phase)
            val curve = t?.curve ?: fallbackCurve
            val requested = t?.durationMs
                ?: (lengthFraction(phase, hasExit, hasEnter) * baseDurationMs).roundToInt()
            return durationFor(curve, requested) to curve
        }

        val (exitDur, exitCurve) = durationOf(SlotPhase.Exit)
        val exitDelay = timingOf(SlotPhase.Exit)?.delayMs ?: 0
        val (moveDur, moveCurve) = durationOf(SlotPhase.Move)
        val moveDelay = timingOf(SlotPhase.Move)?.delayMs
            ?: if (hasExit) exitDelay + (exitDur * MOVE_AFTER_EXIT_FRACTION).roundToInt() else 0
        val (enterDur, enterCurve) = durationOf(SlotPhase.Enter)
        val enterDelay = timingOf(SlotPhase.Enter)?.delayMs
            ?: (moveDelay + (moveDur * ENTER_AFTER_MOVE_FRACTION).roundToInt())
        return mapOf(
            SlotPhase.Exit to PhaseTiming(exitDelay, exitDur, exitCurve),
            SlotPhase.Move to PhaseTiming(moveDelay, moveDur, moveCurve),
            SlotPhase.Enter to PhaseTiming(enterDelay, enterDur, enterCurve),
        )
    }
}
