package dev.sebastiano.ciacola.studio.warmup

import dev.bnorm.storyboard.easel.Animatic

/**
 * One unit of presentation warm-up work: the segment of the animatic that starts at state
 * [segment], drawn once at each of [fractions].
 *
 * A segment is the step between two neighbouring animatic states. That covers every beat (a build
 * step inside a slide) and every slide transition, including the start and end boundary states that
 * the animatic places between slides. The last state of the deck has no segment after it, so its
 * unit has the single fraction `0`, which draws it at rest.
 *
 * [key] identifies what the unit draws: the content of the slides at both ends and the beats. A unit
 * whose key was already warmed does not need to be drawn again after an edit elsewhere in the deck.
 */
data class WarmUpUnit(
    val segment: Int,
    val fromSceneIndex: Int,
    val fromFrameIndex: Int,
    val toSceneIndex: Int,
    val toFrameIndex: Int,
    val fractions: List<Float>,
    val key: Any? = null,
) {
    /** `true` for the unit that only draws the last state at rest. */
    val isFinalRest: Boolean get() = fractions.size == 1 && fractions[0] == 0f &&
        fromSceneIndex == toSceneIndex && fromFrameIndex == toFrameIndex
}

/** Builds the list of [WarmUpUnit]s for a deck. Pure, so it can be tested without a window. */
object PresentationWarmUpPlanner {
    /**
     * The points of each segment that the warm-up draws. `0` is the resting state before the click;
     * the others are points inside the transition. The end of a segment is the start of the next
     * one, so it is drawn by the next unit.
     */
    val DefaultFractions: List<Float> = listOf(0f, 0.25f, 0.5f, 0.75f)

    /**
     * Plans one unit per segment of [states], then one unit for the last state at rest.
     *
     * The units come in the order the talk will most likely need them: from [startState] forwards to
     * the end of the deck, then the segments before [startState]. [sceneKey] gives the content of a
     * slide (by scene index), so a unit's key changes when either of its slides changes.
     */
    fun plan(
        states: List<Animatic.StateDescriptor>,
        fractions: List<Float> = DefaultFractions,
        startState: Int = 0,
        sceneKey: (sceneIndex: Int) -> Any? = { it },
    ): List<WarmUpUnit> {
        require(fractions.isNotEmpty()) { "fractions must not be empty" }
        require(fractions.all { it in 0f..1f }) { "fractions must be in 0..1, got $fractions" }
        if (states.isEmpty()) return emptyList()
        val sorted = fractions.distinct().sorted()
        val units = ArrayList<WarmUpUnit>(states.size)
        for (i in 0 until states.lastIndex) {
            val from = states[i]
            val to = states[i + 1]
            units += WarmUpUnit(
                segment = i,
                fromSceneIndex = from.sceneIndex,
                fromFrameIndex = from.frameIndex,
                toSceneIndex = to.sceneIndex,
                toFrameIndex = to.frameIndex,
                fractions = sorted,
                key = UnitKey(
                    sceneKey(from.sceneIndex), from.frameIndex,
                    sceneKey(to.sceneIndex), to.frameIndex, sorted,
                ),
            )
        }
        val last = states.last()
        units += WarmUpUnit(
            segment = states.lastIndex,
            fromSceneIndex = last.sceneIndex,
            fromFrameIndex = last.frameIndex,
            toSceneIndex = last.sceneIndex,
            toFrameIndex = last.frameIndex,
            fractions = listOf(0f),
            key = UnitKey(sceneKey(last.sceneIndex), last.frameIndex, null, -1, listOf(0f)),
        )
        val start = startState.coerceIn(0, units.lastIndex)
        return units.subList(start, units.size) + units.subList(0, start)
    }

    private data class UnitKey(
        val from: Any?,
        val fromFrame: Int,
        val to: Any?,
        val toFrame: Int,
        val fractions: List<Float>,
    )
}

/**
 * Progress and remaining-time estimate of the warm-up of the current deck.
 *
 * The progress is cumulative: [completedUnits] counts the units of the current plan that are drawn,
 * whenever they were drawn, out of [totalUnits] in that plan. A new plan after an edit calls [rebase]
 * with the new counts, so the progress falls only by the share of the units that changed, never back
 * to 0 because work was scheduled again.
 *
 * The estimate uses the mean time of the last [window] completed units, so it follows the warm-up as
 * the cost per unit drops (the first units pay for most of the one-time work). [rebase] keeps those
 * times, so a new plan has an estimate at once. Time spent held is not counted, because the caller
 * reports only the active time of each unit.
 */
class WarmUpProgress(totalUnits: Int, private val window: Int = DEFAULT_WINDOW) {
    init {
        require(totalUnits >= 0) { "totalUnits must not be negative, got $totalUnits" }
        require(window > 0) { "window must be positive, got $window" }
    }

    var totalUnits: Int = totalUnits
        private set

    var completedUnits: Int = 0
        private set

    private val recentNanos = ArrayDeque<Long>()

    /** Records that one more unit finished after [activeNanos] of active work. */
    fun recordUnit(activeNanos: Long) {
        if (completedUnits >= totalUnits) return
        completedUnits++
        recordTime(activeNanos)
    }

    /** Records the active time of a unit that does not count towards the progress. */
    fun recordTime(activeNanos: Long) {
        recentNanos.addLast(activeNanos.coerceAtLeast(0L))
        while (recentNanos.size > window) recentNanos.removeFirst()
    }

    /**
     * Moves to a new plan of [totalUnits] units, [completedUnits] of which are already drawn. Keeps
     * the recent unit times, so the estimate stays.
     */
    fun rebase(totalUnits: Int, completedUnits: Int) {
        require(totalUnits >= 0) { "totalUnits must not be negative, got $totalUnits" }
        require(completedUnits in 0..totalUnits) { "completedUnits must be in 0..$totalUnits, got $completedUnits" }
        this.totalUnits = totalUnits
        this.completedUnits = completedUnits
    }

    /** Completed share of the work, from `0` to `1`. An empty plan counts as done. */
    val fraction: Float
        get() = if (totalUnits == 0) 1f else completedUnits.toFloat() / totalUnits

    /** Whole percent done, rounded down so 100 appears only when every unit is done. */
    val percent: Int get() = (fraction * 100f).toInt().coerceIn(0, 100)

    /** Mean active time of the recent units, or `null` before the first unit finishes. */
    val meanUnitNanos: Long?
        get() = if (recentNanos.isEmpty()) null else recentNanos.sum() / recentNanos.size

    /**
     * Active time of the slowest of the recent units, or `null` before the first unit finishes. A
     * hold that was counted as work would show here as one unit as long as the hold.
     */
    val longestRecentUnitNanos: Long?
        get() = recentNanos.maxOrNull()

    /** Estimated time left in milliseconds, or `null` while there is no estimate yet. */
    val etaMillis: Long?
        get() {
            val mean = meanUnitNanos ?: return null
            val remaining = (totalUnits - completedUnits).coerceAtLeast(0)
            return remaining * mean / 1_000_000L
        }

    companion object {
        const val DEFAULT_WINDOW: Int = 8

        /** Short text for an ETA: "Less than a second", "About 12 s left", "About 2 min left". */
        fun formatEta(etaMillis: Long?): String {
            if (etaMillis == null) return "Estimating time left"
            val seconds = (etaMillis + 999L) / 1000L
            return when {
                etaMillis < 1000L -> "Less than a second left"
                seconds < 90L -> "About $seconds s left"
                else -> "About ${(seconds + 30L) / 60L} min left"
            }
        }
    }
}
