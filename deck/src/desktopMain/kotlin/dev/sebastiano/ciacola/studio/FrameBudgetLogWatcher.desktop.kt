package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.inspector.lint.PlaybackBeatKey
import dev.sebastiano.ciacola.inspector.lint.PlaybackDropReason
import dev.sebastiano.ciacola.inspector.lint.PlaybackFrameBudgetSampler
import dev.sebastiano.ciacola.inspector.lint.PlaybackFrameBudgetThresholds
import java.util.Locale

/**
 * Writes frame-budget warnings to the app log while presenting or playing the timeline, whatever
 * the Insights level (#378). Each beat or transition is judged once, when it ends (the beat changes
 * or its motion stops), by the same sampler and anti-jitter rules as the `FRAME_BUDGET_DROP` insight,
 * so a single hiccup never logs and a slow beat logs one line, never one per frame. Lines carry the
 * slide id and beat only, never slide text.
 */
class FrameBudgetLogWatcher(
    private val thresholds: PlaybackFrameBudgetThresholds = PlaybackFrameBudgetThresholds(),
    private val warn: (String) -> Unit = { CiacolaLoggers.Present.warn(it) },
) {
    private val sampler = PlaybackFrameBudgetSampler(thresholds)
    private var window: PlaybackBeatKey? = null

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
        val key = if (counts) PlaybackBeatKey(slideId!!, beatIndex.coerceAtLeast(0)) else null
        if (key != window) {
            flush()
            window = key
        }
        if (key == null) return
        sampler.recordFrame(
            slideId = key.slideId,
            beatIndex = key.beatIndex,
            frameTimestampNanos = timestampNanos,
            renderWorkNanos = drawWorkNanos,
            isMotionActive = true,
            stageWidthPx = stageWidthPx,
            stageHeightPx = stageHeightPx,
        )
    }

    /** Judges the motion window in progress, if any, and starts afresh (session end, deck switch). */
    fun flush() {
        val hotspots = sampler.evaluateHotspots()
        sampler.resetAll()
        window = null
        for (h in hotspots) {
            warn(
                String.format(
                    Locale.US,
                    "Frame budget missed on slide %s beat %d: worst frame %.1f ms, %d frames dropped over %.1f s (~%.0f fps, %s)",
                    h.slideId,
                    h.beatIndex,
                    h.maxFrameMs,
                    h.droppedFrames,
                    h.activeWindowMs / 1_000.0,
                    h.effectiveFps,
                    h.reason.logLabel(),
                ),
            )
        }
    }
}

private fun PlaybackDropReason.logLabel(): String = when (this) {
    PlaybackDropReason.SustainedSlowCadence -> "sustained slow frames"
    PlaybackDropReason.ConsecutiveSlowFrames -> "consecutive slow frames"
    PlaybackDropReason.ConfirmedMultiFrameStall -> "multi-frame stall"
}
