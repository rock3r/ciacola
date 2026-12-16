package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
 * - `-Dciacola.debug.autoAdvanceMs=<ms>` also enters Present mode after the deck loads, jumps to
 *   the first beat and steps forward through the whole deck, resting `<ms>` on each beat so looping beats get measured.
 * - `-Dciacola.debug.autoAdvanceBackward=true` makes the automatic run also step backward from the
 *   last beat to the first, after the forward pass.
 * - `-Dciacola.debug.frameTimesCsv=<path>` writes every frame interval of the automatic run to a
 *   CSV file (`pass,window,intervalMs`), for percentiles the log does not show.
 * - `-Dciacola.debug.exitAfterAutoAdvance=true` quits the app when the automatic run ends.
 * - `-Dciacola.debug.frameBudgetMs=<ms>` sets the frame budget for counting dropped frames
 *   (default 16.67 ms, which is 60 Hz).
 */
internal object DebugFrameTimes {
    const val ENABLED_PROPERTY: String = "ciacola.debug.frameTimes"
    const val AUTO_ADVANCE_PROPERTY: String = "ciacola.debug.autoAdvanceMs"
    const val EXIT_PROPERTY: String = "ciacola.debug.exitAfterAutoAdvance"
    const val BACKWARD_PROPERTY: String = "ciacola.debug.autoAdvanceBackward"
    const val CSV_PROPERTY: String = "ciacola.debug.frameTimesCsv"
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

    val autoAdvanceBackward: Boolean
        get() = System.getProperty(BACKWARD_PROPERTY).toBoolean()

    val csvPath: Path?
        get() = System.getProperty(CSV_PROPERTY)?.trim()?.takeIf { it.isNotEmpty() }?.let { Path.of(it) }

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
    /** Frames that missed at least one frame budget (they took 1.5 budgets or more to arrive). */
    val overBudget: Int = 0,
    /** Frames that missed at least two frame budgets (they took 2.5 budgets or more to arrive). */
    val overTwoBudgets: Int = 0,
) {
    fun format(): String = String.format(
        Locale.ROOT,
        "%s: frames=%d p50=%.1fms p95=%.1fms max=%.1fms dropped=%d over1x=%d over2x=%d",
        label,
        frames,
        p50Ms,
        p95Ms,
        maxMs,
        droppedFrames,
        overBudget,
        overTwoBudgets,
    )
}

/**
 * Collects the intervals between produced frames for one window and summarizes them. A frame
 * that took `n` budgets to arrive counts as `n - 1` dropped frames.
 *
 * The intervals live in a growable primitive array, so adding one does not allocate except when
 * the array grows. [summary] sorts a copy, and the recorder calls it off the frame thread.
 */
internal class FrameTimeWindow(val label: String, private val frameBudgetMs: Double) {
    private var intervalsMs = DoubleArray(INITIAL_CAPACITY)

    /** How many intervals the window holds. */
    var size: Int = 0
        private set

    /** The interval of the frame at [index], in the order the frames arrived. */
    fun intervalAt(index: Int): Double {
        require(index in 0 until size) { "No interval $index in a window of $size" }
        return intervalsMs[index]
    }

    fun add(intervalMs: Double) {
        if (size == intervalsMs.size) intervalsMs = intervalsMs.copyOf(size * 2)
        intervalsMs[size++] = intervalMs
    }

    fun summary(): FrameTimeSummary? {
        if (size == 0) return null
        val sorted = intervalsMs.copyOf(size).also { it.sort() }
        var dropped = 0
        var overBudget = 0
        var overTwoBudgets = 0
        for (i in 0 until size) {
            val interval = intervalsMs[i]
            dropped += ((interval / frameBudgetMs).roundToInt() - 1).coerceAtLeast(0)
            if (interval >= 1.5 * frameBudgetMs) overBudget++
            if (interval >= 2.5 * frameBudgetMs) overTwoBudgets++
        }
        return FrameTimeSummary(
            label = label,
            frames = size,
            p50Ms = sorted.nearestRank(0.50),
            p95Ms = sorted.nearestRank(0.95),
            maxMs = sorted.last(),
            droppedFrames = dropped,
            overBudget = overBudget,
            overTwoBudgets = overTwoBudgets,
        )
    }

    private fun DoubleArray.nearestRank(fraction: Double): Double =
        this[(ceil(fraction * size).toInt() - 1).coerceIn(0, lastIndex)]

    private companion object {
        const val INITIAL_CAPACITY = 256
    }
}

private const val WARM_UP_POLL_MS = 100L

/**
 * Quotes [value] as one CSV field (RFC 4180) when it holds a comma, a double quote, a carriage
 * return or a line feed, and doubles every double quote inside it. Slide ids can hold any of these.
 */
internal fun csvField(value: String): String =
    if (value.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) {
        "\"" + value.replace("\"", "\"\"") + "\""
    } else {
        value
    }

/** A frame that takes this many budgets or more is logged on its own line. */
private const val LATE_FRAME_LOG_BUDGETS = 1.5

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
 * Measures the intervals between frames that a stage window really produces.
 *
 * The frame loop runs inside the stage through [stageDecorator], because only the composition of
 * a window has a frame clock that follows the frames the window draws. The application-level
 * composition does not draw, so its frame clock does not match on-screen frames. Only one mounted
 * stage records at a time. When it leaves, the next stage that runs a frame takes over.
 */
internal class DebugFrameTimeRecorder(
    private val budgetMs: Double,
    private val logger: Logger,
    /**
     * Keeps every interval of every window for [writeCsv]. Off unless a CSV export was asked for:
     * without it, a closed window is summarized and then dropped.
     */
    private val keepRawIntervals: Boolean = false,
) {
    /**
     * Names the window for the current frame. The composition that owns the animatic sets it. It
     * runs on every frame, so it should return the same string instance while the window stays the
     * same.
     */
    var labelProvider: (() -> String)? = null

    /** Prefixes every window label, to tell the forward pass of the automatic run from the backward one. */
    var pass: String = FORWARD_PASS

    // Frame-thread state. A frame only stores its interval. The rest happens when a window closes
    // (a handoff to the summarizer) or after the run (strings and the file).
    private var window: FrameTimeWindow? = null
    private var lastFrameNanos = -1L
    private var owner: Any? = null
    private var lastProvidedLabel: String? = null
    private var lastPass: String? = null
    private var lastLabel: String = ""

    /** Closed windows kept for [writeCsv], in order. Empty unless [keepRawIntervals] is on. */
    private val keptWindows = ArrayList<FrameTimeWindow>()

    // Summarizer state, shared with its thread.
    private val lock = Any()
    private val finished = ArrayList<FrameTimeSummary>()
    private var generation = 0

    /** Sorts and logs closed windows away from the frame thread, one window at a time, in order. */
    private val summaryScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default.limitedParallelism(1) + CoroutineName("FrameTimeSummaries"),
    )

    /** How many closed windows the recorder keeps for [writeCsv]. */
    internal val keptWindowCount: Int get() = keptWindows.size

    val stageDecorator: ContentDecorator = ContentDecorator { content ->
        LaunchedEffect(Unit) {
            val token = Any()
            // One callback for every frame, rather than a new lambda per frame.
            val frameCallback: (Long) -> Unit = { nanos -> onFrame(token, nanos) }
            try {
                while (isActive) withFrameNanos(frameCallback)
            } finally {
                release(token)
            }
        }
        content()
    }

    /** Records one frame of the stage identified by [token]. Frames of other stages are ignored. */
    fun onFrame(token: Any, nanos: Long) {
        if (owner == null) owner = token
        if (owner !== token) return
        val provided = labelProvider?.invoke() ?: return
        if (provided !== lastProvidedLabel || pass !== lastPass) {
            lastProvidedLabel = provided
            lastPass = pass
            lastLabel = pass + provided
        }
        val label = lastLabel
        if (window?.label != label) {
            closeWindow()
            window = FrameTimeWindow(label, budgetMs)
        }
        if (lastFrameNanos >= 0L && nanos > lastFrameNanos) {
            val intervalMs = (nanos - lastFrameNanos) / 1_000_000.0
            if (intervalMs <= DebugFrameTimes.IDLE_GAP_MS) window?.add(intervalMs)
        }
        lastFrameNanos = nanos
    }

    /** Lets another stage record after the stage identified by [token] leaves. */
    fun release(token: Any) {
        if (owner === token) {
            owner = null
            lastFrameNanos = -1L
        }
    }

    /**
     * Forgets every frame recorded so far, so the automatic run does not count the frames before it,
     * and goes back to the forward pass. It keeps [labelProvider], which the composition owns, and
     * the stage that records, which stays mounted. The summarizer drops the windows it has not
     * reached yet.
     */
    fun reset() {
        pass = FORWARD_PASS
        window = null
        keptWindows.clear()
        lastFrameNanos = -1L
        synchronized(lock) {
            generation++
            finished.clear()
        }
    }

    /** Closes the open window, waits for the summarizer, and returns every window recorded so far. */
    suspend fun finish(): List<FrameTimeSummary> {
        closeWindow()
        // The summarizer runs one job at a time in order, so this one ends after every earlier window.
        summaryScope.launch {}.join()
        return synchronized(lock) { finished.toList() }
    }

    /**
     * Writes every interval recorded so far as `pass,window,intervalMs` rows to [path]. Call it after
     * the run: the rows are built here, not while frames are drawn.
     */
    fun writeCsv(path: Path) {
        check(keepRawIntervals) { "This recorder keeps no raw intervals: turn on the CSV export to keep them" }
        closeWindow()
        val rows = ArrayList<String>(1 + keptWindows.sumOf { it.size })
        rows += "pass,window,intervalMs"
        for (kept in keptWindows) {
            val passName = if (kept.label.startsWith(BACKWARD_PASS)) "back" else "fwd"
            val prefix = passName + "," + csvField(kept.label) + ","
            for (i in 0 until kept.size) rows += prefix + String.format(Locale.ROOT, "%.3f", kept.intervalAt(i))
        }
        Files.write(path, rows)
    }

    /** Hands the open window to the summarizer, and keeps it for the CSV export when that is on. */
    private fun closeWindow() {
        val closing = window ?: return
        window = null
        if (closing.size == 0) return
        if (keepRawIntervals) keptWindows += closing
        val closedIn = synchronized(lock) { generation }
        summaryScope.launch { summarize(closing, closedIn) }
    }

    /** Runs on the summarizer thread: logs the late frames and the summary of [closed]. */
    private fun summarize(closed: FrameTimeWindow, closedIn: Int) {
        if (synchronized(lock) { closedIn != generation }) return
        // Name each late frame and its place in the window, to tell a slow first frame (a scene
        // that composes) from a stall in the middle of the motion.
        for (i in 0 until closed.size) {
            val interval = closed.intervalAt(i)
            if (interval >= LATE_FRAME_LOG_BUDGETS * budgetMs) {
                logger.info(String.format(Locale.ROOT, "Late frame: %s frame %d took %.1fms", closed.label, i, interval))
            }
        }
        val summary = closed.summary() ?: return
        synchronized(lock) {
            if (closedIn != generation) return
            finished += summary
        }
        logger.info(summary.format())
    }

    companion object {
        /** The [pass] prefix of the forward pass of the automatic run: no prefix. */
        const val FORWARD_PASS: String = ""

        /** The [pass] prefix of the backward pass of the automatic run. */
        const val BACKWARD_PASS: String = "back "

        /** The single recorder for this process, or `null` while recording is off. */
        val instance: DebugFrameTimeRecorder? by lazy {
            if (!DebugFrameTimes.enabled) return@lazy null
            val logger = LoggerFactory.getLogger("dev.sebastiano.ciacola.FrameTimes")
            val budgetMs = DebugFrameTimes.frameBudgetMs
            logger.info("Frame-time recording on, frame budget ${"%.2f".format(Locale.ROOT, budgetMs)} ms")
            DebugFrameTimeRecorder(budgetMs, logger, keepRawIntervals = DebugFrameTimes.csvPath != null)
        }

        /** Adds the frame loop to a stage while recording is on, and does nothing otherwise. */
        val stageDecorator: ContentDecorator
            get() = instance?.stageDecorator ?: ContentDecorator.None
    }
}

/**
 * Names the frame-time windows after the beats and transitions of [animatic] while
 * `-Dciacola.debug.frameTimes=true` (or the automatic run) is on, and runs the automatic run when
 * `-Dciacola.debug.autoAdvanceMs` is set. Does nothing otherwise.
 */
@Composable
internal fun DebugFrameTimeRecorderEffect(
    animatic: Animatic,
    slideIdAt: (sceneIndex: Int) -> String?,
    onEnterPresent: () -> Unit,
    onExitApplication: () -> Unit,
    isWarmingUp: () -> Boolean = { false },
) {
    val recorder = DebugFrameTimeRecorder.instance ?: return
    val latestSlideIdAt by rememberUpdatedState(slideIdAt)
    val latestEnterPresent by rememberUpdatedState(onEnterPresent)
    val latestExit by rememberUpdatedState(onExitApplication)
    val latestWarmingUp by rememberUpdatedState(isWarmingUp)
    DisposableEffect(recorder, animatic) {
        // The recorder asks for the label on every frame, so build it only when the beat changes.
        var scene = -1
        var frame = -1
        var targetScene = -1
        var targetFrame = -1
        var label = ""
        recorder.labelProvider = {
            val current = animatic.currentIndex
            val target = animatic.targetIndex
            if (current.sceneIndex != scene || current.frameIndex != frame ||
                target.sceneIndex != targetScene || target.frameIndex != targetFrame
            ) {
                scene = current.sceneIndex
                frame = current.frameIndex
                targetScene = target.sceneIndex
                targetFrame = target.frameIndex
                label = frameTimeWindowLabel(current, target, latestSlideIdAt)
            }
            label
        }
        onDispose { recorder.labelProvider = null }
    }
    val dwellMs = DebugFrameTimes.autoAdvanceDwellMs ?: return
    LaunchedEffect(recorder, animatic) {
        delay(DebugFrameTimes.AUTO_ADVANCE_START_DELAY_MS)
        // Let the background presentation warm-up finish before the measured run.
        while (isActive && latestWarmingUp()) delay(WARM_UP_POLL_MS)
        latestEnterPresent()
        // The app restores the last viewed beat, so start the run from the first beat.
        animatic.jumpTo(animatic.storyboard.indices.first())
        recorder.reset()
        recorder.pass = DebugFrameTimeRecorder.FORWARD_PASS
        val runStart = RunClocks.read()
        delay(dwellMs)
        val first = animatic.storyboard.indices.first()
        val last = animatic.storyboard.indices.last()
        while (isActive && animatic.currentIndex != last) {
            if (!animatic.advance(AdvanceDirection.Forward)) break
            delay(dwellMs)
        }
        if (DebugFrameTimes.autoAdvanceBackward) {
            recorder.pass = DebugFrameTimeRecorder.BACKWARD_PASS
            while (isActive && animatic.currentIndex != first) {
                if (!animatic.advance(AdvanceDirection.Backward)) break
                delay(dwellMs)
            }
        }
        val runCost = RunCost.between(runStart, RunClocks.read())
        DebugFrameTimes.csvPath?.let { recorder.writeCsv(it) }
        val windows = recorder.finish()
        val logger = LoggerFactory.getLogger("dev.sebastiano.ciacola.FrameTimes")
        logger.info("Automatic run finished: ${windows.size} windows")
        logger.info("Automatic run timing: ${runCost.format()}; ${runMachineSummary()}")
        windows.sortedByDescending { it.p95Ms }.take(DebugFrameTimes.SLOWEST_WINDOWS_LOGGED).forEach {
            logger.info("Slowest: ${it.format()}")
        }
        if (DebugFrameTimes.exitAfterAutoAdvance) latestExit()
    }
}
