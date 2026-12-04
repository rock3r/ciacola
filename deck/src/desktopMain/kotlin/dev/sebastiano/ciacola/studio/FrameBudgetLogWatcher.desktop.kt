package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.inspector.lint.PlaybackDropReason
import dev.sebastiano.ciacola.inspector.lint.PlaybackFrameBudgetSampler
import dev.sebastiano.ciacola.inspector.lint.PlaybackFrameBudgetThresholds
import dev.sebastiano.ciacola.inspector.lint.PlaybackHotspotReport
import java.util.Locale
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Writes frame-budget warnings to the app log while presenting or playing the timeline, whatever
 * the Insights level (#378). Each beat or transition is judged once, when it ends (the beat changes
 * or its motion stops), by the same sampler and anti-jitter rules as the `FRAME_BUDGET_DROP` insight,
 * so a single hiccup never logs and a slow beat logs one line, never one per frame. Lines carry the
 * slide id and beat only, never slide text.
 *
 * Called from the stage's draw pass: a frame reads no Compose state and allocates nothing here
 * beyond the sampler's own sample, and the line is formatted and written on [LogScope], off the UI
 * thread, because the app log's file appender writes synchronously.
 */
class FrameBudgetLogWatcher(
    private val thresholds: PlaybackFrameBudgetThresholds = PlaybackFrameBudgetThresholds(),
    /** Receives each warning as a deferred line; the default formats and writes it on [LogScope]. */
    private val warn: (line: () -> String) -> Unit = { line -> LogScope.launch { CiacolaLoggers.Present.warn(line()) } },
) {
    private val sampler = PlaybackFrameBudgetSampler(thresholds)
    private var windowSlideId: String? = null
    private var windowBeat: Int = -1

    /** Records one drawn stage frame; a frame outside the current motion window ends that window. */
    fun onFrame(
        slideId: String?,
        beatIndex: Int,
        timestampNanos: Long,
        drawWorkNanos: Long,
        isMotionActive: Boolean,
        isWindowFocused: Boolean,
        isWindowMinimized: Boolean,
        isScrubSettling: Boolean,
        stageWidthPx: Int = 0,
        stageHeightPx: Int = 0,
    ) {
        val counts = isMotionActive && isWindowFocused && !isWindowMinimized && !isScrubSettling && !slideId.isNullOrBlank()
        val beat = beatIndex.coerceAtLeast(0)
        val nextSlideId = if (counts) slideId else null
        if (nextSlideId != windowSlideId || (nextSlideId != null && beat != windowBeat)) {
            flush()
            windowSlideId = nextSlideId
            windowBeat = beat
        }
        if (nextSlideId == null) return
        sampler.recordFrame(
            slideId = nextSlideId,
            beatIndex = beat,
            frameTimestampNanos = timestampNanos,
            renderWorkNanos = drawWorkNanos,
            isMotionActive = true,
            stageWidthPx = stageWidthPx,
            stageHeightPx = stageHeightPx,
        )
    }

    /** Judges the motion window in progress, if any, and starts afresh (session end, deck switch). */
    fun flush() {
        if (windowSlideId == null) return
        val hotspots = sampler.evaluateHotspots()
        sampler.resetAll()
        windowSlideId = null
        windowBeat = -1
        for (h in hotspots) warn { h.logLine() }
    }
}

/** Writes the warnings one at a time off the UI thread, so a slow disk never stalls a frame. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val LogScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1) + CoroutineName("FrameBudgetLog"))

private fun PlaybackHotspotReport.logLine(): String = String.format(
    Locale.US,
    "Frame budget missed on slide %s beat %d: worst frame %.1f ms, %d frames dropped over %.1f s (~%.0f fps, %s)",
    slideId,
    beatIndex,
    maxFrameMs,
    droppedFrames,
    activeWindowMs / 1_000.0,
    effectiveFps,
    reason.logLabel(),
)

private fun PlaybackDropReason.logLabel(): String = when (this) {
    PlaybackDropReason.SustainedSlowCadence -> "sustained slow frames"
    PlaybackDropReason.ConsecutiveSlowFrames -> "consecutive slow frames"
    PlaybackDropReason.ConfirmedMultiFrameStall -> "multi-frame stall"
}
