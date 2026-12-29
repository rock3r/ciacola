package dev.sebastiano.ciacola.inspector.lint

import kotlin.math.roundToInt

/**
 * Stable identifier constants for runtime playback performance Insight rules.
 */
object PlaybackInsightRules {
    const val FRAME_BUDGET_DROP = "FRAME_BUDGET_DROP"
}

/**
 * Thresholds and anti-jitter configuration for evaluating produced-frame cadence and draw/render
 * work duration during active motion windows against a 60 fps (`16.67 ms`) target budget.
 */
data class PlaybackFrameBudgetThresholds(
    val targetFrameBudgetMs: Double = DEFAULT_FRAME_BUDGET_MS,
    val warmupFramesPerWindow: Int = DEFAULT_WARMUP_FRAMES,
    val minSamplesForP95: Int = DEFAULT_MIN_SAMPLES_FOR_P95,
    val effectiveFpsThreshold: Double = DEFAULT_EFFECTIVE_FPS_THRESHOLD,
    val minConsecutiveSlowFrames: Int = DEFAULT_MIN_CONSECUTIVE_SLOW_FRAMES,
    val consecutiveSlowMultiplier: Double = DEFAULT_CONSECUTIVE_SLOW_MULTIPLIER,
    val stallMultiplier: Double = DEFAULT_STALL_MULTIPLIER,
    val minConsecutiveStallConfirmFrames: Int = DEFAULT_MIN_CONSECUTIVE_STALL_CONFIRM_FRAMES,
    val idleGapMs: Double = DEFAULT_IDLE_GAP_MS,
    val sustainedCadenceTolerance: Double = DEFAULT_SUSTAINED_CADENCE_TOLERANCE,
) {
    init {
        require(targetFrameBudgetMs > 0.0) { "targetFrameBudgetMs must be > 0" }
        require(warmupFramesPerWindow >= 0) { "warmupFramesPerWindow must be >= 0" }
        require(minSamplesForP95 >= 1) { "minSamplesForP95 must be >= 1" }
        require(effectiveFpsThreshold > 0.0) { "effectiveFpsThreshold must be > 0" }
        require(minConsecutiveSlowFrames >= 2) { "minConsecutiveSlowFrames must be >= 2" }
        require(consecutiveSlowMultiplier >= 1.0) { "consecutiveSlowMultiplier must be >= 1.0" }
        require(stallMultiplier >= 1.0) { "stallMultiplier must be >= 1.0" }
        require(minConsecutiveStallConfirmFrames >= 1) { "minConsecutiveStallConfirmFrames must be >= 1" }
        require(idleGapMs > 0.0) { "idleGapMs must be > 0" }
        require(sustainedCadenceTolerance >= 1.0) { "sustainedCadenceTolerance must be >= 1.0" }
    }

    val consecutiveSlowFrameMs: Double
        get() = targetFrameBudgetMs * consecutiveSlowMultiplier

    val stallFrameMs: Double
        get() = targetFrameBudgetMs * stallMultiplier

    /** p95 frame time above which a window counts as sustained slow cadence (budget plus vsync jitter). */
    val sustainedSlowFrameMs: Double
        get() = targetFrameBudgetMs * sustainedCadenceTolerance

    /**
     * Frame rate below which a window counts as sustained slow cadence. [effectiveFpsThreshold] is for the
     * default budget, so another budget scales it: a 30 fps budget accepts 30 fps.
     */
    val sustainedSlowFps: Double
        get() = effectiveFpsThreshold * DEFAULT_FRAME_BUDGET_MS / targetFrameBudgetMs

    /** Idle-gap cutoff, never below twice the stall threshold so large custom budgets still see stalls. */
    val effectiveIdleGapMs: Double
        get() = maxOf(idleGapMs, stallFrameMs * 2.0)

    companion object {
        const val DEFAULT_FRAME_BUDGET_MS: Double = 1_000.0 / 60.0 // ~16.6667 ms
        const val DEFAULT_WARMUP_FRAMES: Int = 2
        const val DEFAULT_MIN_SAMPLES_FOR_P95: Int = 8
        const val DEFAULT_EFFECTIVE_FPS_THRESHOLD: Double = 55.0
        const val DEFAULT_MIN_CONSECUTIVE_SLOW_FRAMES: Int = 2
        const val DEFAULT_CONSECUTIVE_SLOW_MULTIPLIER: Double = 1.2 // > 20.0 ms at 60 fps
        const val DEFAULT_STALL_MULTIPLIER: Double = 2.0 // > 33.33 ms at 60 fps (>= 2 missed frames)
        const val DEFAULT_MIN_CONSECUTIVE_STALL_CONFIRM_FRAMES: Int = 2

        /**
         * A gap between two produced frames longer than this (with cheap draw work) means nothing
         * was drawing in between (idle rest, minimized window, held key), not a playback stall.
         */
        const val DEFAULT_IDLE_GAP_MS: Double = 500.0

        /**
         * Healthy 60 Hz playback jitters around 16.67 ms (e.g. 16.6 / 16.7 / 17.1 ms); only a p95
         * more than 10% over budget (> 18.3 ms) counts as a sustained slowdown.
         */
        const val DEFAULT_SUSTAINED_CADENCE_TOLERANCE: Double = 1.1
    }
}

/** Stable `(slideId, beatIndex)` hotspot bucket identifier. */
data class PlaybackBeatKey(
    val slideId: String,
    val beatIndex: Int,
)

/**
 * Per-frame sample emitted only when a frame is actually produced during an active motion window.
 */
private data class ProducedFrameSample(
    val effectiveFrameMs: Double,
    val intervalMs: Double?,
    val renderWorkMs: Double,
)

/** Reason a `(slideId, beatIndex)` hotspot violated its frame budget. */
enum class PlaybackDropReason {
    /** Sustained p95 frame time / effective fps below target across the active motion window. */
    SustainedSlowCadence,

    /** Multiple consecutive frames exceeded the slow-frame tolerance (`> budget * 1.2`). */
    ConsecutiveSlowFrames,

    /** A multi-frame stall (`> budget * 2.0`) paired with sustained slow confirmation (not a single OS hiccup). */
    ConfirmedMultiFrameStall,
}

/**
 * Aggregated frame-budget summary for one `(slideId, beatIndex)` across recorded active motion windows.
 */
data class PlaybackHotspotReport(
    val slideId: String,
    val beatIndex: Int,
    val sampleCount: Int,
    val activeWindowMs: Double,
    val p95FrameMs: Double,
    val p95RenderWorkMs: Double,
    val maxFrameMs: Double,
    val effectiveFps: Double,
    val maxConsecutiveSlowFrames: Int,
    val reason: PlaybackDropReason,
    /** Display refreshes missed across the window: each frame `n` budgets long hides `n - 1` of them. */
    val droppedFrames: Int = 0,
)

private class BeatBucketAccumulator {
    val samples = ArrayList<ProducedFrameSample>()
    var activeWindowMs: Double = 0.0
    var currentSlowStreak: Int = 0
    var maxSlowStreak: Int = 0
    var consecutiveStallPairs: Int = 0
    var previousFrameWasSlow: Boolean = false
    var stallConfirmedByAdjacentSlow: Boolean = false
    var maxFrameMs: Double = 0.0

    /** Motion segment the last sample belonged to; adjacency checks never cross segments. */
    var segment: Long = -1L

    /** Index in [samples] where the current segment's samples start. */
    var segmentStartIndex: Int = 0
}

/**
 * Active-motion-gated produced-frame budget sampler.
 *
 * Invariants:
 * - Only samples recorded while `isMotionActive == true`, `isWindowFocused == true`,
 *   `!isWindowMinimized`, and `!isScrubSettling` count toward active motion metrics. Static resting
 *   slides producing `0 Hz` never enter a motion window and are never flagged.
 * - Drops the first [PlaybackFrameBudgetThresholds.warmupFramesPerWindow] produced frames after
 *   entering a new `(slideId, beatIndex)`, resuming motion after idle, refocusing/unminimizing, or
 *   stage resize so one-time JIT/composition/layout spikes do not trigger false positives.
 * - Evaluates both produced-frame intervals (actual drawn stage frames, independent of vsync rate
 *   or recomposition count) and per-frame draw/render work duration, with anti-jitter guards so a
 *   single transient OS hiccup never flags a hotspot.
 */
class PlaybackFrameBudgetSampler(
    private val thresholds: PlaybackFrameBudgetThresholds = PlaybackFrameBudgetThresholds(),
) {
    private val buckets = LinkedHashMap<PlaybackBeatKey, BeatBucketAccumulator>()

    private var currentBeat: PlaybackBeatKey? = null
    private var currentStageWidthPx: Int = 0
    private var currentStageHeightPx: Int = 0
    private var warmupRemaining: Int = thresholds.warmupFramesPerWindow
    private var prevActiveProducedNanos: Long? = null
    private var lastActiveFrameNanos: Long? = null
    private var inActiveMotionWindow: Boolean = false
    private var motionSegment: Long = 0L

    /**
     * Resets the current contiguous active motion segment (e.g. when motion goes idle, window
     * loses focus/minimizes, or playback pauses) without discarding previously recorded metrics.
     */
    fun endMotionSegment() {
        inActiveMotionWindow = false
        prevActiveProducedNanos = null
        lastActiveFrameNanos = null
        warmupRemaining = thresholds.warmupFramesPerWindow
    }

    /** Clears all accumulated hotspot buckets and resets tracking state. */
    fun resetAll() {
        buckets.clear()
        currentBeat = null
        currentStageWidthPx = 0
        currentStageHeightPx = 0
        endMotionSegment()
    }

    /**
     * Records a produced stage frame observation.
     *
     * Callers pass monotonic [frameTimestampNanos] (wall clock or deterministic test clock) and
     * measured synchronous draw/render work [renderWorkNanos] (stage draw/render pass, or full
     * `ImageComposeScene.render` wall time in headless checks).
     *
     * When measuring headless offscreen mechanical sweeps with synthetic frame timestamps, set
     * [evaluateIntervalCadence] to `false` so only actual render work duration is checked against
     * [PlaybackFrameBudgetThresholds.targetFrameBudgetMs].
     */
    fun recordFrame(
        slideId: String,
        beatIndex: Int,
        frameTimestampNanos: Long,
        renderWorkNanos: Long,
        isMotionActive: Boolean,
        isWindowFocused: Boolean = true,
        isWindowMinimized: Boolean = false,
        isScrubSettling: Boolean = false,
        stageWidthPx: Int = 0,
        stageHeightPx: Int = 0,
        evaluateIntervalCadence: Boolean = true,
    ) {
        if (!isMotionActive || !isWindowFocused || isWindowMinimized || isScrubSettling || slideId.isBlank()) {
            endMotionSegment()
            return
        }

        val targetKey = PlaybackBeatKey(slideId = slideId, beatIndex = beatIndex.coerceAtLeast(0))
        val resized = stageWidthPx > 0 && stageHeightPx > 0 &&
            (stageWidthPx != currentStageWidthPx || stageHeightPx != currentStageHeightPx)
        val beatChanged = targetKey != currentBeat
        val renderWorkMs = (renderWorkNanos.coerceAtLeast(0L)) / 1_000_000.0
        val previousActiveFrame = lastActiveFrameNanos
        lastActiveFrameNanos = frameTimestampNanos
        // A long gap with cheap draw work means no frames were requested in between (the stage sat
        // idle under a continuous-motion beat, the window was minimized, or the next advance came
        // after a pause). Treat it as a fresh motion segment rather than a multi-second "stall".
        val resumedAfterIdleGap = evaluateIntervalCadence &&
            previousActiveFrame != null &&
            (frameTimestampNanos - previousActiveFrame) / 1_000_000.0 > thresholds.effectiveIdleGapMs &&
            renderWorkMs <= thresholds.stallFrameMs
        val resumingMotion = !inActiveMotionWindow || resumedAfterIdleGap

        if (beatChanged || resized || resumingMotion) {
            currentBeat = targetKey
            if (stageWidthPx > 0 && stageHeightPx > 0) {
                currentStageWidthPx = stageWidthPx
                currentStageHeightPx = stageHeightPx
            }
            inActiveMotionWindow = true
            prevActiveProducedNanos = null
            warmupRemaining = thresholds.warmupFramesPerWindow
            motionSegment++
        }

        if (warmupRemaining > 0) {
            warmupRemaining--
            prevActiveProducedNanos = null
            return
        }

        val intervalMs: Double? = if (evaluateIntervalCadence) {
            val prev = prevActiveProducedNanos
            prevActiveProducedNanos = frameTimestampNanos
            if (prev != null && frameTimestampNanos > prev) {
                (frameTimestampNanos - prev) / 1_000_000.0
            } else {
                null
            }
        } else {
            prevActiveProducedNanos = frameTimestampNanos
            null
        }

        val effectiveFrameMs = maxOf(renderWorkMs, intervalMs ?: 0.0)

        val acc = buckets.getOrPut(targetKey) { BeatBucketAccumulator() }
        if (acc.segment != motionSegment) {
            // A new motion window (beat change, resize, idle-gap resume, or returning to this
            // beat later) must not pair its frames with slow frames from an earlier window.
            acc.segment = motionSegment
            acc.segmentStartIndex = acc.samples.size
            acc.currentSlowStreak = 0
            acc.previousFrameWasSlow = false
        }
        acc.samples += ProducedFrameSample(
            effectiveFrameMs = effectiveFrameMs,
            intervalMs = intervalMs,
            renderWorkMs = renderWorkMs,
        )
        acc.activeWindowMs += intervalMs ?: maxOf(renderWorkMs, thresholds.targetFrameBudgetMs)
        if (effectiveFrameMs > acc.maxFrameMs) {
            acc.maxFrameMs = effectiveFrameMs
        }

        val isSlow = effectiveFrameMs > thresholds.consecutiveSlowFrameMs
        val isStall = effectiveFrameMs > thresholds.stallFrameMs

        if (isSlow) {
            acc.currentSlowStreak++
            if (acc.currentSlowStreak > acc.maxSlowStreak) {
                acc.maxSlowStreak = acc.currentSlowStreak
            }
            if (isStall && acc.previousFrameWasSlow) {
                acc.stallConfirmedByAdjacentSlow = true
            }
        } else {
            acc.currentSlowStreak = 0
        }
        // Also catch two consecutive frames where the first was a stall and the second remained slow.
        val hasPrevInSegment = acc.samples.size - 2 >= acc.segmentStartIndex
        if (hasPrevInSegment) {
            val prevSample = acc.samples[acc.samples.size - 2]
            if (prevSample.effectiveFrameMs > thresholds.stallFrameMs &&
                effectiveFrameMs > thresholds.targetFrameBudgetMs * 1.1
            ) {
                acc.stallConfirmedByAdjacentSlow = true
            }
        }
        acc.previousFrameWasSlow = isSlow

        if (hasPrevInSegment && isStall) {
            val prevSample = acc.samples[acc.samples.size - 2]
            if (prevSample.effectiveFrameMs > thresholds.stallFrameMs) {
                acc.consecutiveStallPairs++
            }
        }
    }

    /**
     * Evaluates all accumulated `(slideId, beatIndex)` buckets and returns detected hotspots.
     */
    fun evaluateHotspots(): List<PlaybackHotspotReport> {
        if (buckets.isEmpty()) return emptyList()
        val out = ArrayList<PlaybackHotspotReport>()
        for ((key, acc) in buckets) {
            val count = acc.samples.size
            if (count < 2) continue

            val effectiveSorted = acc.samples.map { it.effectiveFrameMs }.sorted()
            val renderSorted = acc.samples.map { it.renderWorkMs }.sorted()
            val p95Effective = percentile(effectiveSorted, 0.95)
            val p95Render = percentile(renderSorted, 0.95)
            val meanEffective = acc.samples.sumOf { it.effectiveFrameMs } / count.toDouble()
            val effectiveFps = if (meanEffective > 0.0) {
                (1_000.0 / maxOf(p95Effective, meanEffective)).coerceAtLeast(1.0)
            } else {
                60.0
            }

            // Anti-jitter: a single isolated spike inside an otherwise clean window must NOT flag.
            val hasConfirmedStall = acc.stallConfirmedByAdjacentSlow || acc.consecutiveStallPairs > 0
            val hasConsecutiveSlow = acc.maxSlowStreak >= thresholds.minConsecutiveSlowFrames
            val nonStallMax = if (effectiveSorted.size >= 3) {
                effectiveSorted[effectiveSorted.size - 2]
            } else {
                effectiveSorted.first()
            }
            val sustainedBudgetExceeded = count >= thresholds.minSamplesForP95 &&
                (p95Effective > thresholds.sustainedSlowFrameMs || effectiveFps < thresholds.sustainedSlowFps) &&
                nonStallMax > thresholds.sustainedSlowFrameMs

            val reason: PlaybackDropReason? = when {
                hasConfirmedStall -> PlaybackDropReason.ConfirmedMultiFrameStall
                hasConsecutiveSlow -> PlaybackDropReason.ConsecutiveSlowFrames
                sustainedBudgetExceeded -> PlaybackDropReason.SustainedSlowCadence
                else -> null
            }
            if (reason == null) continue

            val displayFps = effectiveFpsFromMeanOrP95(acc.samples, p95Effective)
            out += PlaybackHotspotReport(
                slideId = key.slideId,
                beatIndex = key.beatIndex,
                sampleCount = count,
                activeWindowMs = acc.activeWindowMs,
                p95FrameMs = p95Effective,
                p95RenderWorkMs = p95Render,
                maxFrameMs = acc.maxFrameMs,
                effectiveFps = displayFps,
                maxConsecutiveSlowFrames = acc.maxSlowStreak,
                reason = reason,
                droppedFrames = acc.samples.sumOf { sample ->
                    ((sample.effectiveFrameMs / thresholds.targetFrameBudgetMs).roundToInt() - 1).coerceAtLeast(0)
                },
            )
        }
        return out
    }

    private fun effectiveFpsFromMeanOrP95(
        samples: List<ProducedFrameSample>,
        p95Effective: Double,
    ): Double {
        val avg = samples.sumOf { it.effectiveFrameMs } / samples.size.coerceAtLeast(1)
        val representativeMs = maxOf(avg, p95Effective)
        return if (representativeMs <= 0.0) 60.0 else (1_000.0 / representativeMs).coerceIn(1.0, 120.0)
    }

    private fun percentile(sorted: List<Double>, q: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = ((sorted.size - 1) * q).roundToInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx]
    }
}
