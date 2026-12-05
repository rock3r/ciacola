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
 * default proportional. When no `D` gives the span (every phase has an explicit duration, an
 * explicit phase already ends past the target, or the span jumps past it), it writes explicit phase
 * durations instead and pins the current delays, so no phase start moves while its neighbours
 * change length.
 */
internal object TextMorphResizePlanner {
    /**
     * The largest `D` the search tries (about 74 hours). It only stops the search for a span that
     * does not grow with `D`; such a span then gets an explicit edit, never a shorter `D`.
     */
    private const val MAX_SEARCH_BASE_MS = 1 shl 28

    /**
     * The smallest `D` whose span reaches [targetSpanMs] exactly (to 1 ms of rounding), or `null`
     * when no `D` does: the span never gets that short, never grows that long, or jumps past it.
     * The span never shrinks as `D` grows, so the search first doubles an upper bound until it
     * brackets the target, then bisects.
     */
    internal fun baseForSpan(targetSpanMs: Int, spanAt: (Int) -> Int): Int? {
        if (spanAt(0) > targetSpanMs) return null
        var hi = 1
        while (spanAt(hi) < targetSpanMs) {
            if (hi >= MAX_SEARCH_BASE_MS) return null
            hi = minOf(hi * 2, MAX_SEARCH_BASE_MS)
        }
        var lo = 0
        while (lo < hi) {
            val mid = lo + (hi - lo) / 2
            if (spanAt(mid) >= targetSpanMs) hi = mid else lo = mid + 1
        }
        return lo.takeIf { spanAt(it) - targetSpanMs <= 1 }
    }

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
        if (clamped == currentSpanMs) return DocumentTimelineMutationSupport.TextMorphResizePlan()

        // Try `D` first. [spanAt] resolves every phase at each candidate `D`, springs included: a
        // spring keeps its settle duration but its default start chains on the phases before it,
        // so it moves with `D` and is not a floor here.
        if (baseIsEditable) baseForSpan(clamped, ::spanAt)?.let { base ->
            return if (base == currentBaseDurationMs) null else DocumentTimelineMutationSupport.TextMorphResizePlan(fallbackDurationMs = base)
        }

        // Explicit edit: pin every present phase's start, then stretch or trim the phases that end
        // at (when growing) or past (when shrinking) the target. `D` does not change and every
        // start is pinned, so a spring's current end is a real floor on this path only.
        val springFloorMs = present.filter { current.getValue(it).curve is Curve.Spring }
            .maxOfOrNull { endOf(it, current.getValue(it)) } ?: 0
        val targetSpanMs = maxOf(clamped, springFloorMs)
        if (targetSpanMs == currentSpanMs) return null
        val ends = editable.associateWith { endOf(it, current.getValue(it)) }
        val changed = if (targetSpanMs > currentSpanMs) {
            val lastEnd = ends.values.max()
            editable.filter { ends.getValue(it) == lastEnd }
        } else {
            editable.filter { ends.getValue(it) > targetSpanMs }
        }
        if (changed.isEmpty()) return null
        // When shrinking, a phase that starts at or past the target cannot end there by trimming
        // alone: it moves earlier by its overshoot (never before 0), then is trimmed to the target.
        val movedDelays = if (targetSpanMs < currentSpanMs) {
            changed.mapNotNull { phase ->
                val timing = current.getValue(phase)
                if (lastStart(phase, timing.delayMs) < targetSpanMs) return@mapNotNull null
                val overshoot = endOf(phase, timing) - targetSpanMs
                phase to (timing.delayMs - overshoot).coerceAtLeast(0)
            }.toMap()
        } else {
            emptyMap()
        }
        fun delayOf(phase: SlotPhase) = movedDelays[phase] ?: current.getValue(phase).delayMs
        val durations = changed.associateWith { phase ->
            (targetSpanMs - lastStart(phase, delayOf(phase))).coerceAtLeast(0)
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
            morphPhaseDelays = pinnedDelays + movedDelays,
        )
    }
}
