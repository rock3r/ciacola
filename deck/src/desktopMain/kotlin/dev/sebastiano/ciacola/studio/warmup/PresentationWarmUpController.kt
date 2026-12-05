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

/**
 * State of the background presentation warm-up: which units are drawn, which are left, the
 * progress, and the reasons the work is held.
 *
 * The warm-up runs while the deck is open in Studio. It never runs while presenting: Present starts
 * at once, and the warm-up is held ([presenting]) until Studio is back. Work is also held while the
 * user pauses it ([userPaused]) and while they drag or scrub ([heldByActivity]), so Studio stays
 * smooth.
 *
 * Units are remembered by [WarmUpUnit.key]. After an edit, [schedule] queues only the units whose
 * slides changed.
 */
@Stable
class PresentationWarmUpController {
    var phase: WarmUpPhase by mutableStateOf(WarmUpPhase.Idle)
        private set

    /** Set by the Pause button in the Studio notice. */
    var userPaused: Boolean by mutableStateOf(false)
        private set

    /** Set while the user drags or scrubs in Studio. */
    var heldByActivity: Boolean by mutableStateOf(false)

    /** Set while presenting. Present never waits for the warm-up. */
    var presenting: Boolean by mutableStateOf(false)

    /** The units still to draw, most valuable first. */
    var pending: List<WarmUpUnit> by mutableStateOf(emptyList())
        private set

    /** Progress of the current pass, or `null` while idle. Read [progressVersion] to observe it. */
    var progress: WarmUpProgress? = null
        private set

    /** Changes whenever [progress] changes, so the notice recomposes. */
    var progressVersion: Int by mutableIntStateOf(0)
        private set

    private val warmedKeys = HashSet<Any?>()

    /** How many distinct units have been drawn since the deck was loaded. */
    val warmedCount: Int get() = warmedKeys.size

    /** `true` when units are left and nothing holds the work. */
    val canRun: Boolean
        get() = phase == WarmUpPhase.Warming && !userPaused && !heldByActivity && !presenting

    /** The next unit to draw, or `null` when none is left. */
    val nextUnit: WarmUpUnit? get() = pending.firstOrNull()

    /**
     * Queues the units of [units] that are not drawn yet, keeping their order, and starts a new
     * progress count for them. Returns how many units were queued.
     */
    fun schedule(units: List<WarmUpUnit>): Int {
        val todo = units.filter { it.key !in warmedKeys }.distinctBy { it.key }
        pending = todo
        progress = WarmUpProgress(todo.size)
        progressVersion++
        phase = if (todo.isEmpty()) WarmUpPhase.Ready else WarmUpPhase.Warming
        return todo.size
    }

    /** Records that [unit] was drawn, after [activeNanos] of active (not held) work. */
    fun completeUnit(unit: WarmUpUnit, activeNanos: Long) {
        warmedKeys += unit.key
        if (unit !in pending) return
        pending = pending - unit
        progress?.recordUnit(activeNanos)
        progressVersion++
        if (pending.isEmpty() && phase == WarmUpPhase.Warming) phase = WarmUpPhase.Ready
    }

    fun togglePause() {
        userPaused = !userPaused
    }

    /** Forgets every drawn unit and stops, for example when warm-up is turned off or the deck changes. */
    fun reset() {
        phase = WarmUpPhase.Idle
        pending = emptyList()
        progress = null
        warmedKeys.clear()
        userPaused = false
        progressVersion++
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
 * Draws one unit, one point at a time: seeks to each fraction and waits [framesPerPoint] frames.
 * Checks [canContinue] before every point, so a hold stops the unit after at most one point instead
 * of after the whole unit. Returns `false` when it stopped early.
 */
internal suspend fun drawWarmUpPoints(
    fractions: List<Float>,
    framesPerPoint: Int,
    canContinue: () -> Boolean,
    seek: suspend (fraction: Float) -> Unit,
    awaitFrame: suspend () -> Unit,
): Boolean {
    for (fraction in fractions) {
        if (!canContinue()) return false
        seek(fraction)
        repeat(framesPerPoint) { awaitFrame() }
    }
    return true
}

/**
 * Tells whether the user is using Studio: a mouse button is down, or there was any mouse or key
 * input in the last [settleNanos]. The warm-up holds while this is active.
 */
internal class InputActivity(private val settleNanos: Long) {
    @Volatile private var buttonDown = false

    @Volatile private var lastInputNanos = Long.MIN_VALUE

    fun onButtonPressed(nowNanos: Long) {
        buttonDown = true
        lastInputNanos = nowNanos
    }

    fun onButtonReleased(nowNanos: Long) {
        buttonDown = false
        lastInputNanos = nowNanos
    }

    fun onInput(nowNanos: Long) {
        lastInputNanos = nowNanos
    }

    fun isActive(nowNanos: Long): Boolean =
        buttonDown || (lastInputNanos != Long.MIN_VALUE && nowNanos - lastInputNanos < settleNanos)
}
