package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.CurveEvaluator
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.PieceSchedule
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.TextMorphPhaseDefaults

/**
 * Turns a requested span for a text-morph bar into document edits.
 *
 * A morph's phases resolve through [TextMorphPhaseDefaults], the same code the planner uses. Unset
 * durations scale with the morph's base duration `D`, and unset delays chain on the phases before
 * them. So the planner first tries to reach the span by changing `D` alone, which keeps every
 * default proportional. When `D` cannot reach the span (every phase has an explicit duration, or an
 * explicit phase already ends past the target), it writes explicit phase durations instead and pins
 * the current delays, so no phase start moves while its neighbours change length.
 */
internal object TextMorphResizePlanner {
    private const val MAX_BASE_DURATION_MS = 120_000

    /**
     * @param currentBaseDurationMs the morph's base duration `D` as the planner resolved it.
     * @param phasesForBase the explicit phases the morph would resolve with if `D` were the given value
     *   (usually constant; a transition morph's inherited move duration *is* `D`).
     * @param baseIsEditable whether writing `D` changes anything (a spring base does not).
     */
    fun plan(
        pieces: PieceSchedule,
        currentSpanMs: Int,
        requestedSpanMs: Int,
        currentBaseDurationMs: Int,
        fallbackCurve: Curve,
        phasesForBase: (Int) -> Phases?,
        baseIsEditable: Boolean,
        manualAddresses: Set<String> = emptySet(),
    ): DocumentTimelineMutationSupport.TextMorphResizePlan? {
        val clamped = requestedSpanMs.coerceAtLeast(0)
        if (pieces.slots.isEmpty()) return DocumentTimelineMutationSupport.TextMorphResizePlan(fallbackDurationMs = clamped)
        val hasExit = pieces.slots.any { it.phase == SlotPhase.Exit }
        val hasEnter = pieces.slots.any { it.phase == SlotPhase.Enter }

        fun resolveAt(base: Int) = TextMorphPhaseDefaults.resolve(
            phases = phasesForBase(base),
            hasExit = hasExit,
            hasEnter = hasEnter,
            baseDurationMs = base,
            fallbackCurve = fallbackCurve,
            durationFor = { curve, requestedMs ->
                when (curve) {
                    is Curve.Spring -> CurveEvaluator.springSettleDurationMs(curve.damping, curve.stiffness)
                    else -> requestedMs.coerceAtLeast(0)
                }
            },
        )

        val current = resolveAt(currentBaseDurationMs)
        val present = SlotPhase.entries.filter { phase -> pieces.slots.any { it.phase == phase } }
        // A cascaded piece starts at its stagger offset on top of the phase delay; that offset does
        // not depend on `D`. A piece with a manual start (`stagger.manual`) starts at that absolute
        // time, whatever the phase delay, as SegmentPlanner places it. Only its duration follows `D`.
        val staggerTail = present.associateWith { phase ->
            pieces.slots.filter { it.phase == phase && it.address !in manualAddresses }
                .maxOfOrNull { it.startMs - current.getValue(phase).delayMs }
        }
        val manualStart = present.associateWith { phase ->
            pieces.slots.filter { it.phase == phase && it.address in manualAddresses }.maxOfOrNull { it.startMs }
        }

        /** The latest start of any piece of [phase] when the phase starts at [delayMs]. */
        fun lastStart(phase: SlotPhase, delayMs: Int): Int = maxOf(
            staggerTail.getValue(phase)?.let { it + delayMs } ?: Int.MIN_VALUE,
            manualStart.getValue(phase) ?: Int.MIN_VALUE,
        )

        fun endOf(phase: SlotPhase, timing: TextMorphPhaseDefaults.PhaseTiming): Int =
            lastStart(phase, timing.delayMs) + timing.durationMs

        fun spanAt(base: Int): Int {
            val resolved = resolveAt(base)
            return present.maxOf { phase -> endOf(phase, resolved.getValue(phase)) }
        }

        val editable = present.filter { current.getValue(it).curve !is Curve.Spring }
        if (editable.isEmpty()) return null
        val springFloorMs = present.filter { current.getValue(it).curve is Curve.Spring }
            .maxOfOrNull { endOf(it, current.getValue(it)) } ?: 0
        val targetSpanMs = maxOf(clamped, springFloorMs)
        if (targetSpanMs == currentSpanMs) {
            return if (clamped == currentSpanMs) DocumentTimelineMutationSupport.TextMorphResizePlan() else null
        }

        val spanFollowsBase = baseIsEditable && spanAt(currentBaseDurationMs + 1_000) != spanAt(currentBaseDurationMs)
        if (spanFollowsBase && spanAt(0) <= targetSpanMs) {
            // The span grows with `D`: find the smallest `D` that reaches the target.
            var lo = 0
            var hi = MAX_BASE_DURATION_MS
            while (lo < hi) {
                val mid = (lo + hi) / 2
                if (spanAt(mid) >= targetSpanMs) hi = mid else lo = mid + 1
            }
            if (lo == currentBaseDurationMs) return null
            return DocumentTimelineMutationSupport.TextMorphResizePlan(fallbackDurationMs = lo)
        }

        // Explicit edit: pin every present phase's start, then stretch or trim the phases that end
        // at (when growing) or past (when shrinking) the target.
        val ends = editable.associateWith { endOf(it, current.getValue(it)) }
        val changed = if (targetSpanMs > currentSpanMs) {
            val lastEnd = ends.values.max()
            editable.filter { ends.getValue(it) == lastEnd }
        } else {
            editable.filter { ends.getValue(it) > targetSpanMs }
        }
        if (changed.isEmpty()) return null
        val durations = changed.associateWith { phase ->
            (targetSpanMs - lastStart(phase, current.getValue(phase).delayMs)).coerceAtLeast(0)
        }
        val currentPhases = phasesForBase(currentBaseDurationMs)
        val pinnedDelays = present.filter { phase ->
            when (phase) {
                SlotPhase.Exit -> currentPhases?.exit?.delayMs
                SlotPhase.Move -> currentPhases?.move?.delayMs
                SlotPhase.Enter -> currentPhases?.enter?.delayMs
            } == null
        }.associateWith { current.getValue(it).delayMs }
        return DocumentTimelineMutationSupport.TextMorphResizePlan(
            morphPhaseDurations = durations,
            morphPhaseDelays = pinnedDelays,
        )
    }
}
