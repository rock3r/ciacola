package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import dev.bnorm.storyboard.Storyboard
import kotlinx.coroutines.flow.first

/** Where a presentation warm-up run is. */
enum class WarmUpPhase {
    /** No run: not presenting, or warm-up is off. */
    Idle,

    /** Drawing the deck under the notice. */
    Running,

    /** Stopped by Pause; the notice stays until Resume or Present now. */
    Paused,

    /** Every unit was drawn. */
    Finished,

    /** Stopped early by Present now; some units were not drawn. */
    Stopped,
}

/**
 * State of the presentation warm-up: which units are done, the progress, and the controls of the
 * notice (Pause, Resume and Present now).
 *
 * The controller holds no presentation state. The warm-up draws the deck with its own animatic and
 * its own render session, so the live animatic, its loops, auto-advance, the speaker timer and the
 * playback statistics never see the warm-up frames. While the notice covers the stage the live stage
 * is not composed at all; when the notice goes away the live stage composes again from scratch on
 * the beat where presenting started ([startIndex]), so it starts clean.
 */
@Stable
class PresentationWarmUpController {
    var phase: WarmUpPhase by mutableStateOf(WarmUpPhase.Idle)
        private set

    /** The units of the current run; empty while [phase] is [WarmUpPhase.Idle]. */
    var plan: List<WarmUpUnit> = emptyList()
        private set

    /** The beat the live stage showed when presenting started; Present now returns to it. */
    var startIndex: Storyboard.Index? = null
        private set

    /** Progress of the current run, or `null` while idle. Read [progressVersion] to observe it. */
    var progress: WarmUpProgress? = null
        private set

    /** Changes whenever [progress] changes, so the notice recomposes. */
    var progressVersion: Int by mutableIntStateOf(0)
        private set

    /** Index in [plan] of the next unit to draw. */
    var nextUnit: Int = 0
        private set

    private val warmed = HashSet<Int>()

    /** Segments drawn by this run, the bulk warm-up and the look-ahead together. */
    val warmedSegments: Set<Int> get() = warmed

    /** Called once by [presentNow] with the beat to return the live stage to. */
    var onPresentNow: ((Storyboard.Index?) -> Unit)? = null

    /** `true` while the notice covers the stage and the live stage is not composed. */
    val isCovering: Boolean get() = phase == WarmUpPhase.Running || phase == WarmUpPhase.Paused

    /** `true` when Present now left some units undrawn, so a look-ahead may draw them later. */
    val hasUnwarmedUnits: Boolean get() = phase == WarmUpPhase.Stopped && plan.any { it.segment !in warmed }

    /**
     * Starts a run over [units] from [startIndex]. An empty plan finishes at once. Returns `false`
     * (and changes nothing) while a run is already covering the stage.
     */
    fun begin(units: List<WarmUpUnit>, startIndex: Storyboard.Index): Boolean {
        if (isCovering) return false
        plan = units
        this.startIndex = startIndex
        progress = WarmUpProgress(units.size)
        nextUnit = 0
        warmed.clear()
        progressVersion++
        phase = if (units.isEmpty()) WarmUpPhase.Finished else WarmUpPhase.Running
        return true
    }

    /** Records that [unit] was drawn, after [activeNanos] of active (not paused) work. */
    fun completeUnit(unit: WarmUpUnit, activeNanos: Long) {
        warmed += unit.segment
        if (phase == WarmUpPhase.Running || phase == WarmUpPhase.Paused) {
            if (plan.getOrNull(nextUnit) == unit) nextUnit++
            progress?.recordUnit(activeNanos)
            progressVersion++
            if (nextUnit >= plan.size) phase = WarmUpPhase.Finished
        }
    }

    /** Records a unit drawn by the look-ahead after the run stopped. */
    fun completeLookAhead(unit: WarmUpUnit) {
        warmed += unit.segment
    }

    fun pause() {
        if (phase == WarmUpPhase.Running) phase = WarmUpPhase.Paused
    }

    fun resume() {
        if (phase == WarmUpPhase.Paused) phase = WarmUpPhase.Running
    }

    fun togglePause() {
        if (phase == WarmUpPhase.Paused) resume() else pause()
    }

    /**
     * Stops the run at once and uncovers the stage on [startIndex]. Does nothing unless the notice
     * is up. Returns `true` if it stopped a run.
     */
    fun presentNow(): Boolean {
        if (!isCovering) return false
        phase = if (nextUnit >= plan.size) WarmUpPhase.Finished else WarmUpPhase.Stopped
        onPresentNow?.invoke(startIndex)
        return true
    }

    /** Ends everything without moving the live stage, for example when presenting ends. */
    fun reset() {
        phase = WarmUpPhase.Idle
        plan = emptyList()
        startIndex = null
        progress = null
        nextUnit = 0
        warmed.clear()
        progressVersion++
    }

    /**
     * Suspends while the run is paused. Returns `true` when the run may go on, `false` once it no
     * longer covers the stage (finished, stopped or reset).
     */
    suspend fun awaitRunning(): Boolean {
        val settled = snapshotFlow { phase }.first { it != WarmUpPhase.Paused }
        return settled == WarmUpPhase.Running
    }
}
