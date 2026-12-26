package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first

/** Where the background presentation warm-up is. */
enum class WarmUpPhase {
    /** Nothing scheduled: warm-up is off, or no deck is loaded yet. */
    Idle,

    /** Some units of the deck are not drawn yet. */
    Warming,

    /** Every unit of the current deck is drawn: the presentation is ready. */
    Ready,
}

/** What [PresentationWarmUpController.schedule] did with a new plan. */
data class WarmUpSchedule(
    /** Distinct units in the plan. */
    val total: Int,
    /** Units of the plan that were already drawn and stay warm. */
    val kept: Int,
    /** Units of the plan still to draw. */
    val queued: Int,
    /** Units to draw that were not in the previous plan: the units an edit changed. */
    val changed: Int,
)

/**
 * State of the background presentation warm-up: which units are drawn, which are left, the
 * progress, and the reasons the work is held.
 *
 * The warm-up runs while the deck is open in Studio. It never runs while presenting: Present starts
 * at once, and the warm-up is held ([presenting]) until Studio is back. Work is also held while the
 * user pauses it ([userPaused]), while the [holdPolicy] holds it ([heldByPolicy]), from an
 * edit until the new plan is scheduled ([awaitingPlan]), and while Studio is not visible
 * ([surfaceHidden]), because then it gets no frames to draw in.
 *
 * A hold never throws work away. Units are remembered by [WarmUpUnit.key], and a unit stopped
 * part-way goes on from its next point ([resumePoint]). After an edit, [schedule] queues only the
 * units whose slides changed, and the [progress] counts every unit of the new plan that is already
 * drawn, so it falls only by the share of the changed units.
 */
@Stable
class PresentationWarmUpController {
    var phase: WarmUpPhase by mutableStateOf(WarmUpPhase.Idle)
        private set

    /** Set by the Pause button in the Studio notice. */
    var userPaused: Boolean by mutableStateOf(false)
        private set

    /**
     * Set by the close button of the Studio notice, or Esc while the notice has focus. The warm-up
     * draws inside the notice, so closing it stops the work until [reset] or [onDeckOpened].
     */
    var dismissed: Boolean by mutableStateOf(false)
        private set

    /** Decides when the user's work holds the warm-up. Studio uses [STUDIO_WARM_UP_HOLD_POLICY]. */
    var holdPolicy: WarmUpHoldPolicy by mutableStateOf(STUDIO_WARM_UP_HOLD_POLICY)

    /**
     * Set while the [holdPolicy] holds the work, for example while an element is selected in
     * Edit mode ([WarmUpHoldPolicy.EditSelection]). Never set with [WarmUpHoldPolicy.None].
     */
    var heldByPolicy: Boolean by mutableStateOf(false)

    /** Set while presenting. Present never waits for the warm-up. */
    var presenting: Boolean by mutableStateOf(false)

    /** How long the Studio notice says "Presentation ready" before it goes away on its own. */
    internal var readyNoticeMillis: Long = READY_NOTICE_MS

    /**
     * Set while the window that draws the warm-up gets no frames, or too few: it is minimised,
     * covered, or on another Space (see [WarmUpSurfaceWatch]). Time while it is set is not work.
     */
    var surfaceHidden: Boolean by mutableStateOf(false)

    /**
     * Set by [onContentChanged] after an edit, until [schedule] receives the new plan. The queued
     * units may describe slides that no longer exist, so nothing is drawn meanwhile.
     */
    var awaitingPlan: Boolean by mutableStateOf(false)
        private set

    /** The units still to draw, most valuable first. */
    var pending: List<WarmUpUnit> by mutableStateOf(emptyList())
        private set

    /**
     * Cumulative progress of the current plan, or `null` before the first plan. Read
     * [progressVersion] to observe it.
     */
    var progress: WarmUpProgress? = null
        private set

    /** Changes whenever [progress] changes, so the notice recomposes. */
    var progressVersion: Int by mutableIntStateOf(0)
        private set

    private val warmedKeys = HashSet<Any?>()
    private var planKeys: Set<Any?> = emptySet()

    private var partialKey: Any? = null
    private var partialPoints = 0
    private var partialNanos = 0L

    /** How many distinct units have been drawn since the deck was loaded. */
    val warmedCount: Int get() = warmedKeys.size

    /** `true` when units are left and nothing holds the work. */
    val canRun: Boolean
        get() = phase == WarmUpPhase.Warming && !userPaused && !heldByPolicy && !presenting && !awaitingPlan &&
            !surfaceHidden && !dismissed

    /** The next unit to draw, or `null` when none is left. */
    val nextUnit: WarmUpUnit? get() = pending.firstOrNull()

    /** Holds the work until the plan for the edited deck arrives in [schedule]. */
    fun onContentChanged() {
        if (phase != WarmUpPhase.Idle) awaitingPlan = true
    }

    /**
     * Makes [units] the current plan. Queues the units that are not drawn yet, keeping their order,
     * and moves the [progress] to the new plan without losing the units already drawn.
     */
    fun schedule(units: List<WarmUpUnit>): WarmUpSchedule {
        val plan = units.distinctBy { it.key }
        val previousKeys = planKeys
        val todo = plan.filter { it.key !in warmedKeys }
        planKeys = plan.mapTo(HashSet(plan.size)) { it.key }
        pending = todo
        val kept = plan.size - todo.size
        val current = progress
        if (current == null) {
            progress = WarmUpProgress(plan.size).also { it.rebase(plan.size, kept) }
        } else {
            current.rebase(plan.size, kept)
        }
        if (partialKey != null && partialKey !in planKeys) clearPartial()
        progressVersion++
        awaitingPlan = false
        phase = if (todo.isEmpty()) WarmUpPhase.Ready else WarmUpPhase.Warming
        return WarmUpSchedule(
            total = plan.size,
            kept = kept,
            queued = todo.size,
            changed = if (previousKeys.isEmpty()) 0 else todo.count { it.key !in previousKeys },
        )
    }

    /** The first point of [unit] still to draw: `0`, or where a hold stopped it. */
    fun resumePoint(unit: WarmUpUnit): Int =
        if (partialKey == unit.key && unit.key != null) partialPoints.coerceAtMost(unit.fractions.size) else 0

    /**
     * Records that a hold stopped [unit] after its first [pointsDone] points and [activeNanos] of
     * active work, so it goes on from there instead of from its first point.
     */
    fun pauseUnit(unit: WarmUpUnit, pointsDone: Int, activeNanos: Long) {
        if (unit.key == null) return
        if (partialKey != unit.key) {
            partialKey = unit.key
            partialNanos = 0L
        }
        partialPoints = pointsDone
        partialNanos += activeNanos.coerceAtLeast(0L)
    }

    /** Records that [unit] was drawn, after [activeNanos] of active (not held) work. */
    fun completeUnit(unit: WarmUpUnit, activeNanos: Long) {
        val total = activeNanos.coerceAtLeast(0L) + if (partialKey == unit.key) partialNanos else 0L
        if (partialKey == unit.key) clearPartial()
        val newlyWarm = warmedKeys.add(unit.key)
        val progress = progress
        if (newlyWarm && unit.key in planKeys && progress != null) {
            progress.recordUnit(total)
        } else {
            progress?.recordTime(total)
        }
        if (unit in pending) pending = pending - unit
        progressVersion++
        if (pending.isEmpty() && phase == WarmUpPhase.Warming) phase = WarmUpPhase.Ready
    }

    fun togglePause() {
        userPaused = !userPaused
    }

    /** Closes the Studio notice and stops the work, keeping what is drawn. See [dismissed]. */
    fun dismiss() {
        dismissed = true
    }

    /**
     * Shows the notice again for a deck that opens after the author closed it in another one. What is
     * drawn stays warm, and a pause stays too: the notice shows it, with the button that ends it.
     */
    fun onDeckOpened() {
        dismissed = false
    }

    /** Forgets every drawn unit and stops, for example when warm-up is turned off. */
    fun reset() {
        phase = WarmUpPhase.Idle
        pending = emptyList()
        progress = null
        warmedKeys.clear()
        planKeys = emptySet()
        clearPartial()
        userPaused = false
        dismissed = false
        awaitingPlan = false
        progressVersion++
    }

    private fun clearPartial() {
        partialKey = null
        partialPoints = 0
        partialNanos = 0L
    }

    /**
     * Suspends while the work is held. Returns `true` when a unit may be drawn, `false` once
     * nothing is left (ready or reset).
     */
    suspend fun awaitCanRun(): Boolean {
        snapshotFlow { phase != WarmUpPhase.Warming || canRun }.first { it }
        return canRun
    }
}

/**
 * Draws one unit, one point at a time from [firstPoint]: seeks to each fraction and waits
 * [framesPerPoint] frames. Checks [canContinue] before every point, so a hold stops the unit after
 * at most one point instead of after the whole unit. Returns the index of the first point not drawn:
 * `fractions.size` when the unit is finished.
 */
internal suspend fun drawWarmUpPoints(
    fractions: List<Float>,
    framesPerPoint: Int,
    canContinue: () -> Boolean,
    seek: suspend (fraction: Float) -> Unit,
    awaitFrame: suspend () -> Unit,
    firstPoint: Int = 0,
): Int {
    for (point in firstPoint until fractions.size) {
        if (!canContinue()) return point
        seek(fractions[point])
        repeat(framesPerPoint) { awaitFrame() }
    }
    return fractions.size
}
