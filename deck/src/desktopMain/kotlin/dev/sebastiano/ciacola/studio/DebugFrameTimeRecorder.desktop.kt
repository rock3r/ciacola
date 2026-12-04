package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * Debug-only switches for measuring real on-screen frame times. Everything is off unless a system
 * property turns it on, so normal Studio and Present sessions never run this code.
 *
 * - `-Dciacola.debug.frameTimes=true` logs frame-time statistics for every resting beat and every
 *   transition to the app log (`ciacola.log`).
 * - `-Dciacola.debug.autoAdvanceMs=<ms>` also enters Present mode after the deck loads and steps
 *   forward through the whole deck, resting `<ms>` on each beat so looping beats get measured.
 * - `-Dciacola.debug.exitAfterAutoAdvance=true` quits the app when the automatic run ends.
 * - `-Dciacola.debug.frameBudgetMs=<ms>` sets the frame budget for counting dropped frames
 *   (default 16.67 ms, which is 60 Hz).
 */
internal object DebugFrameTimes {
    const val ENABLED_PROPERTY: String = "ciacola.debug.frameTimes"
    const val AUTO_ADVANCE_PROPERTY: String = "ciacola.debug.autoAdvanceMs"
    const val EXIT_PROPERTY: String = "ciacola.debug.exitAfterAutoAdvance"
    const val BUDGET_PROPERTY: String = "ciacola.debug.frameBudgetMs"

    const val DEFAULT_FRAME_BUDGET_MS: Double = 1_000.0 / 60.0

    /**
     * Gaps longer than this mean nothing was drawing (a hidden or minimized window), not a slow
     * frame, so they are left out.
     */
    const val IDLE_GAP_MS: Double = 1_000.0

    /** The automatic run waits this long for the deck to load before it starts. */
    const val AUTO_ADVANCE_START_DELAY_MS: Long = 4_000L

    /** The final summary lists this many of the slowest windows. */
    const val SLOWEST_WINDOWS_LOGGED: Int = 15

    val enabled: Boolean
        get() = System.getProperty(ENABLED_PROPERTY).toBoolean() || autoAdvanceDwellMs != null

    val autoAdvanceDwellMs: Long?
        get() = System.getProperty(AUTO_ADVANCE_PROPERTY)?.trim()?.toLongOrNull()?.takeIf { it >= 0L }

    val exitAfterAutoAdvance: Boolean
        get() = System.getProperty(EXIT_PROPERTY).toBoolean()

    val frameBudgetMs: Double
        get() = System.getProperty(BUDGET_PROPERTY)?.trim()?.toDoubleOrNull()?.takeIf { it > 0.0 }
            ?: DEFAULT_FRAME_BUDGET_MS
}

/** Frame-time statistics for one resting beat or one transition. */
internal data class FrameTimeSummary(
    val label: String,
    val frames: Int,
    val p50Ms: Double,
    val p95Ms: Double,
    val maxMs: Double,
    val droppedFrames: Int,
) {
    fun format(): String = String.format(
        Locale.ROOT,
        "%s: frames=%d p50=%.1fms p95=%.1fms max=%.1fms dropped=%d",
        label,
        frames,
        p50Ms,
        p95Ms,
        maxMs,
        droppedFrames,
    )
}

/**
 * Collects the intervals between produced frames for one window and summarizes them. A frame
 * that took `n` budgets to arrive counts as `n - 1` dropped frames.
 */
internal class FrameTimeWindow(val label: String, private val frameBudgetMs: Double) {
    private val intervalsMs = ArrayList<Double>()

    fun add(intervalMs: Double) {
        intervalsMs += intervalMs
    }

    fun summary(): FrameTimeSummary? {
        if (intervalsMs.isEmpty()) return null
        val sorted = intervalsMs.sorted()
        val dropped = intervalsMs.sumOf { ((it / frameBudgetMs).roundToInt() - 1).coerceAtLeast(0) }
        return FrameTimeSummary(
            label = label,
            frames = sorted.size,
            p50Ms = sorted.nearestRank(0.50),
            p95Ms = sorted.nearestRank(0.95),
            maxMs = sorted.last(),
            droppedFrames = dropped,
        )
    }

    private fun List<Double>.nearestRank(fraction: Double): Double =
        this[(ceil(fraction * size).toInt() - 1).coerceIn(0, lastIndex)]
}

/** Names the window a frame belongs to: the beat on stage, or the transition towards it. */
internal fun frameTimeWindowLabel(
    current: Storyboard.Index,
    target: Storyboard.Index,
    slideIdAt: (sceneIndex: Int) -> String?,
): String {
    fun describe(index: Storyboard.Index): String {
        val id = slideIdAt(index.sceneIndex)?.let { " ($it)" }.orEmpty()
        return "slide ${index.sceneIndex + 1}$id beat ${index.frameIndex}"
    }
    return if (current == target) "rest ${describe(target)}" else "transition to ${describe(target)}"
}

/**
 * Logs frame times for every beat and transition of [animatic] while
 * `-Dciacola.debug.frameTimes=true` (or the automatic run) is on, and runs the automatic run when
 * `-Dciacola.debug.autoAdvanceMs` is set. Does nothing otherwise.
 */
@Composable
internal fun DebugFrameTimeRecorderEffect(
    animatic: Animatic,
    slideIdAt: (sceneIndex: Int) -> String?,
    onEnterPresent: () -> Unit,
    onExitApplication: () -> Unit,
) {
    if (!DebugFrameTimes.enabled) return
    val latestSlideIdAt by rememberUpdatedState(slideIdAt)
    val latestEnterPresent by rememberUpdatedState(onEnterPresent)
    val latestExit by rememberUpdatedState(onExitApplication)
    LaunchedEffect(animatic) {
        val logger: Logger = LoggerFactory.getLogger("dev.sebastiano.ciacola.FrameTimes")
        val budgetMs = DebugFrameTimes.frameBudgetMs
        val finished = ArrayList<FrameTimeSummary>()
        var window: FrameTimeWindow? = null
        var lastFrameNanos = -1L

        fun closeWindow() {
            window?.summary()?.let { summary ->
                finished += summary
                logger.info(summary.format())
            }
            window = null
        }

        val dwellMs = DebugFrameTimes.autoAdvanceDwellMs
        if (dwellMs != null) {
            launch {
                delay(DebugFrameTimes.AUTO_ADVANCE_START_DELAY_MS)
                latestEnterPresent()
                delay(dwellMs)
                val last = animatic.storyboard.indices.last()
                while (isActive && animatic.currentIndex != last) {
                    if (!animatic.advance(AdvanceDirection.Forward)) break
                    delay(dwellMs)
                }
                closeWindow()
                logger.info("Automatic run finished: ${finished.size} windows, frame budget ${"%.2f".format(Locale.ROOT, budgetMs)} ms")
                finished.sortedByDescending { it.p95Ms }.take(DebugFrameTimes.SLOWEST_WINDOWS_LOGGED).forEach {
                    logger.info("Slowest: ${it.format()}")
                }
                if (DebugFrameTimes.exitAfterAutoAdvance) latestExit()
            }
        }

        logger.info("Frame-time recording on, frame budget ${"%.2f".format(Locale.ROOT, budgetMs)} ms")
        while (isActive) {
            withFrameNanos { now ->
                val label = frameTimeWindowLabel(animatic.currentIndex, animatic.targetIndex, latestSlideIdAt)
                if (window?.label != label) {
                    closeWindow()
                    window = FrameTimeWindow(label, budgetMs)
                }
                if (lastFrameNanos >= 0L) {
                    val intervalMs = (now - lastFrameNanos) / 1_000_000.0
                    if (intervalMs <= DebugFrameTimes.IDLE_GAP_MS) window?.add(intervalMs)
                }
                lastFrameNanos = now
            }
        }
    }
}
