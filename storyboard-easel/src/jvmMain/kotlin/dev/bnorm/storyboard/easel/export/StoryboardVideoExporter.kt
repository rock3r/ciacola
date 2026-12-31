package dev.bnorm.storyboard.easel.export

import androidx.compose.runtime.CompositionLocalAccessorScope
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.IntSize
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.BackwardNavigation
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.EaselLog
import dev.bnorm.storyboard.easel.LocalExportBlursMotion
import dev.bnorm.storyboard.easel.LocalExportEmittedFrameIndex
import dev.bnorm.storyboard.easel.LocalExportFps
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.rememberAnimatic
import io.github.vinceglb.filekit.FileKit
import io.github.vinceglb.filekit.dialogs.openFileSaver
import java.io.BufferedOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.readLines
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

internal val FFMPEG_MISSING_MESSAGE: String = ffmpegMissingMessage(System.getProperty("os.name", ""))

/** A running Windows program does not see a new `PATH`, so it has to start again. */
internal fun ffmpegMissingMessage(osName: String): String = when {
    osName.startsWith("Mac", ignoreCase = true) ->
        "Video export needs ffmpeg. To install it, run 'brew install ffmpeg' in a terminal, then try again."
    osName.startsWith("Windows", ignoreCase = true) ->
        "Video export needs ffmpeg. To install it, run 'winget install ffmpeg' in a terminal, then restart the app."
    else -> "Video export needs ffmpeg. Install it with your package manager, then try again."
}

private const val FFMPEG_BROKEN_MESSAGE =
    "Video export cannot start: ffmpeg is installed but does not work. To see why, run 'ffmpeg -version' in a terminal."

private const val DEFAULT_FPS = 60
private const val DEFAULT_BEAT_HOLD_MILLIS = 400L
private const val MAX_LAYOUT_SETTLE_PASSES = 3
private const val MAX_MEASUREMENT_FRAMES = 50_000

/**
 * The longest animation between two beats, in time of the video. It only stops an animation that never
 * ends, so it is well above any real one, such as a five minute countdown.
 */
private const val MAX_SEGMENT_MINUTES = 10
private const val ENCODER_EXIT_WAIT_SECONDS = 2L

/**
 * Converts the sRGB frames with the BT.709 matrix and labels the video with it. By default ffmpeg uses
 * the BT.601 matrix and writes no label, and players then read an HD video as BT.709, which shifts every
 * saturated color. The transfer is labelled as what the frames are, sRGB.
 */
private const val BT709_FILTERS = "scale=out_color_matrix=bt709:out_range=tv," +
    "setparams=range=tv:colorspace=bt709:color_primaries=bt709:color_trc=iec61966-2-1"

/**
 * Consumer of deterministic RGBA video frames produced by [StoryboardVideoExporter].
 * Implementations handle encoding/writing off the UI thread and cleanup on cancellation.
 */
interface VideoFrameSink : AutoCloseable {
    suspend fun writeFrame(rgbaBytes: ByteArray)
    suspend fun finish()
    fun abort()
    override fun close() = abort()
}

/**
 * Frame-accurate span emitted for each beat during [StoryboardVideoExporter.exportAsMp4].
 */
data class BeatExportSpan(
    val beatOrdinal: Int,
    val index: Storyboard.Index,
    val transitionStartFrame: Int,
    val holdStartFrame: Int,
    val endFrameExclusive: Int,
    val fps: Int,
) {
    val transitionStartSeconds: Double get() = transitionStartFrame.toDouble() / fps
    val holdStartSeconds: Double get() = holdStartFrame.toDouble() / fps
    val endSeconds: Double get() = endFrameExclusive.toDouble() / fps
}

/**
 * The clock that drawn content reads in an export, in steps of a frame. Without motion blur a step is a
 * whole frame. It notes who reads it: content that moves while the slide rests, such as a loop or a
 * particle system, can only do so by reading this clock.
 */
private class ExportFrameClock(private val stepsPerFrame: Int) {
    var step by mutableLongStateOf(0L)
        private set

    /** Whether any content has read the clock since the current frame began. */
    var wasRead = false
        private set

    /** Reads [step] for content. Composition calls it, so the reader composes again when [step] changes. */
    val readByContent: CompositionLocalAccessorScope.() -> Long? = {
        wasRead = true
        step
    }

    fun startFrame(frame: Int) {
        wasRead = false
        step = frame.toLong() * stepsPerFrame
        Snapshot.sendApplyNotifications()
    }

    fun nextStep() {
        step++
        Snapshot.sendApplyNotifications()
    }
}

private class FfmpegUnavailableException(override val message: String) : IOException(message)

class StoryboardVideoExporter(
    private val coordinator: ExportCoordinator = ExportCoordinator(),
    private val fps: Int = DEFAULT_FPS,
    private val beatHoldMillis: Long = DEFAULT_BEAT_HOLD_MILLIS,
    private val ffmpegChecker: suspend () -> Boolean = ::defaultCheckFfmpegAvailable,
    private val sinkFactory: (path: Path, width: Int, height: Int, fps: Int) -> VideoFrameSink =
        ::FfmpegVideoFrameSink,
    private val holdDurationForState: ((Storyboard.Index) -> Duration)? = null,
    private val outputSize: IntSize? = null,
    private val onBeatSpan: ((BeatExportSpan) -> Unit)? = null,
    /**
     * Plays the storyboard from its last beat back to its first, the way stepping backward in a
     * presentation does. Spans then come in reverse beat order.
     */
    private val backward: Boolean = false,
    /**
     * Blurs what moves, or `null` for sharp frames. Frames where nothing moves are drawn once, as without
     * blur. Content that moves on a resting step without [LocalExportEmittedFrameIndex] stays sharp there.
     */
    private val motionBlur: VideoMotionBlur? = null,
    /** Asks where to write the file, given a suggested name without an extension. `null` cancels. */
    private val chooseTarget: suspend (suggestedName: String) -> Path? = ::chooseVideoExportTarget,
) {
    init {
        require(fps > 0) { "fps must be positive, got $fps" }
        require(beatHoldMillis >= 0L) { "beatHoldMillis must be non-negative, got $beatHoldMillis" }
        if (outputSize != null) {
            require(outputSize.width > 0 && outputSize.height > 0) {
                "outputSize dimensions must be positive, got ${outputSize.width}x${outputSize.height}"
            }
        }
    }

    /** How many pictures the last export used for its frames, blur samples included. Tests read the cost here. */
    internal var renderedPictures = 0
        private set

    val status: ExportStatus? get() = coordinator.status

    /** `true` from the moment an export is requested (file dialog included) until it ends. */
    val isExporting: Boolean get() = coordinator.isExporting

    /** Clears an [ExportStatus.Failed] status; a running export's progress is left alone. */
    fun dismissFailure() = coordinator.dismissFailure()

    /** Cancels an active MP4 export, if any. */
    fun cancel() = coordinator.cancel()

    /** Checks `ffmpeg` availability, asks for a save path, and exports [storyboard] to MP4. */
    suspend fun export(storyboard: Storyboard) {
        coordinator.runExclusive(kind = "MP4", failureMessage = ::failureMessage) { updateStatus ->
            // The app can show another deck by the time the save dialog closes. The hold times must be
            // those of the requested deck, so they are read before anything here waits.
            val holdFramesPerBeat = holdFramesPerBeat(storyboard)
            if (!ffmpegChecker()) {
                throw FfmpegUnavailableException(FFMPEG_MISSING_MESSAGE)
            }
            val path = chooseTarget(exportFileName(storyboard.title))
            if (path != null) {
                exportAsMp4Locked(
                    storyboard = storyboard,
                    path = path,
                    holdFramesPerBeat = holdFramesPerBeat,
                    updateStatus = updateStatus,
                )
            }
        }
    }

    /**
     * Headlessly exports [storyboard] directly to [path] without opening a save dialog.
     *
     * The offscreen scenes run on the AWT event thread, as they do in Studio's [export], even
     * when the caller is on another thread. See [OffscreenSceneThread].
     */
    suspend fun exportAsMp4(
        storyboard: Storyboard,
        path: Path,
    ) {
        coordinator.runExclusive(kind = "MP4", failureMessage = ::failureMessage) { updateStatus ->
            val holdFramesPerBeat = holdFramesPerBeat(storyboard)
            if (!ffmpegChecker()) {
                throw FfmpegUnavailableException(FFMPEG_MISSING_MESSAGE)
            }
            OffscreenSceneThread.run { exportAsMp4Locked(storyboard, path, holdFramesPerBeat, updateStatus) }
        }
    }

    private fun failureMessage(e: Throwable): String = when (e) {
        is FfmpegUnavailableException -> e.message
        else -> "MP4 export failed: ${exportErrorDetail(e)}"
    }

    /** How many frames the video stays on each step of [storyboard], by the hold times of this moment. */
    private fun holdFramesPerBeat(storyboard: Storyboard): IntArray {
        val indices = storyboard.indices
        return IntArray(indices.size) { beatIdx ->
            computeHoldFrames(
                index = indices[beatIdx],
                fps = fps,
                beatHoldMillis = beatHoldMillis,
                holdDurationForState = holdDurationForState,
            )
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private suspend fun exportAsMp4Locked(
        storyboard: Storyboard,
        path: Path,
        holdFramesPerBeat: IntArray,
        updateStatus: (ExportStatus?) -> Unit,
    ) {
        val indices = storyboard.indices
        if (indices.isEmpty()) {
            throw IOException("Storyboard has no frames to export")
        }

        val targetSize = outputSize ?: storyboard.format.size
        val width = targetSize.width
        val height = targetSize.height
        val holdTotal = holdFramesPerBeat.sum()

        updateStatus(ExportStatus.Exporting(0f, "Preparing MP4 export\u2026"))
        yield()

        val estimatedTotalFrames = estimateTotalFrames(storyboard, fps, holdFramesPerBeat)
            .coerceAtLeast(holdTotal)
        coordinator.reportStarted(
            path,
            "${width}x$height at $fps fps, ${indices.size} beats, about $estimatedTotalFrames frames",
        )

        val stepsPerFrame = motionBlur?.stepsPerFrame ?: 1
        val clock = ExportFrameClock(stepsPerFrame)
        renderedPictures = 0
        var animatic: Animatic? = null
        var sceneScope: CoroutineScope? = null
        val sceneFailure = OffscreenSceneFailure()
        // Offscreen composition stays on the caller (UI) thread to avoid SnapshotStateObserver
        // deadlocks while a live Compose window may be active.
        val scene = ImageComposeScene(
            width = width,
            height = height,
            density = storyboard.format.density,
            coroutineContext = OffscreenSceneThread.dispatcher + sceneFailure,
        ) {
            sceneScope = rememberCoroutineScope()
            val a = rememberAnimatic(
                initialIndex = if (backward) indices.last() else indices.first(),
                // Live navigation steps back instantly; the export renders reverse playback on purpose.
                backwardNavigation = BackwardNavigation.Animated,
                storyboard = { storyboard },
            )
            animatic = a
            CompositionLocalProvider(
                if (motionBlur == null) {
                    LocalExportEmittedFrameIndex provides clock.step
                } else {
                    LocalExportEmittedFrameIndex providesComputed clock.readByContent
                },
                LocalExportFps provides fps * stepsPerFrame,
                LocalExportBlursMotion provides (motionBlur != null),
            ) {
                CenteredEasel(a)
            }
        }

        val rgbaInfo = ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.PREMUL)
        val bitmap = Bitmap().apply { allocPixels(rgbaInfo) }
        var sink: VideoFrameSink? = null
        var finishedCleanly = false

        try {
            currentCoroutineContext().ensureActive()
            val activeSink = withContext(NonCancellable + Dispatchers.IO) {
                sinkFactory(path, width, height, fps).also { sink = it }
            }
            currentCoroutineContext().ensureActive()
            var frameTick = 0L
            var frameTimeNanos = 0L
            fun nextTimeNanos(): Long {
                frameTimeNanos = (frameTick++) * 1_000_000_000L / fps
                return frameTimeNanos
            }

            fun readAndClose(image: Image): ByteArray {
                renderedPictures++
                return try {
                    sceneFailure.throwIfFailed()
                    if (!image.readPixels(bitmap)) {
                        throw IOException("Failed to read pixels from rendered frame")
                    }
                    bitmap.readPixels(dstInfo = rgbaInfo, dstRowBytes = width * 4, srcX = 0, srcY = 0)
                        ?: throw IOException("Failed to extract RGBA buffer from rendered frame")
                } finally {
                    image.close()
                }
            }

            val average by lazy(LazyThreadSafetyMode.NONE) { LinearLightAverage(width * height) }

            /**
             * Renders the later samples of the frame that shows [rgba] and writes the average to [rgba].
             * The next frame starts after the last sample, so time never goes back.
             */
            fun addMotionBlur(rgba: ByteArray, samples: Int, hasLeftSpan: () -> Boolean) {
                val weights = hannWeights(samples)
                average.reset()
                average.add(rgba, weights[0])
                for (sample in 1 until samples) {
                    clock.nextStep()
                    val offsetNanos = sample * 1_000_000_000L / (fps.toLong() * stepsPerFrame)
                    val picture = readAndClose(scene.render(frameTimeNanos + offsetNanos))
                    // The animation became shorter meanwhile, so this picture is already the next one.
                    if (hasLeftSpan()) break
                    average.add(picture, weights[sample])
                }
                average.writeTo(rgba)
            }

            var renderedFrames = 0
            suspend fun writeRenderedImage(image: Image, samples: Int = 1, hasLeftSpan: () -> Boolean = { false }) {
                val bytes = readAndClose(image)
                if (samples > 1) addMotionBlur(bytes, samples, hasLeftSpan)
                activeSink.writeFrame(bytes)
                renderedFrames++
                // Advance the observable emitted-frame counter only after frame `k` is emitted so
                // every render attempt for frame `k+1` (including settle retries) observes `k+1`.
                clock.startFrame(renderedFrames)
                val totalDenom = maxOf(estimatedTotalFrames, renderedFrames)
                updateStatus(
                    ExportStatus.Exporting(
                        progress = (renderedFrames.toFloat() / totalDenom).coerceIn(0f, 0.99f),
                        message = "Rendering MP4 ($renderedFrames / $totalDenom frames)\u2026",
                    )
                )
            }

            /**
             * The samples of a frame on a resting step: only what reads the clock moves there. The last frame
             * stays sharp, because a simulation starts the next step from the last moment it has shown.
             */
            fun samplesAtRest(isLastFrame: Boolean): Int =
                if (motionBlur == null || isLastFrame || !clock.wasRead) 1 else motionBlur.samples

            // Initial render and settle on Beat 0 (emittedFrameIndex == 0L throughout settle).
            var initialImage = scene.render(nextTimeNanos())
            var settlePass = 0
            while (scene.hasInvalidations() && settlePass < MAX_LAYOUT_SETTLE_PASSES) {
                initialImage.close()
                initialImage = scene.render(nextTimeNanos())
                settlePass++
            }
            val activeAnimatic = animatic ?: throw IOException("Failed to initialize offscreen Animatic")
            val activeScope = sceneScope ?: throw IOException("Failed to initialize offscreen CoroutineScope")

            // Play order: forward from the first beat, or backward from the last one.
            val order = if (backward) indices.indices.reversed() else indices.indices
            val firstBeat = order.first()

            // Hold on the starting beat.
            val beat0StartFrame = renderedFrames
            val firstHoldFrames = holdFramesPerBeat[firstBeat]
            writeRenderedImage(initialImage, samplesAtRest(isLastFrame = firstHoldFrames <= 1))
            yield()
            repeat(firstHoldFrames - 1) {
                val holdImage = scene.render(nextTimeNanos())
                writeRenderedImage(holdImage, samplesAtRest(isLastFrame = it == firstHoldFrames - 2))
                yield()
            }
            onBeatSpan?.invoke(
                BeatExportSpan(
                    beatOrdinal = firstBeat,
                    index = indices[firstBeat],
                    transitionStartFrame = beat0StartFrame,
                    holdStartFrame = beat0StartFrame,
                    endFrameExclusive = renderedFrames,
                    fps = fps,
                ),
            )

            // Advance deterministically beat by beat until the final resting state.
            val direction = if (backward) AdvanceDirection.Backward else AdvanceDirection.Forward
            for (beatIdx in order.drop(1)) {
                val transitionStartFrame = renderedFrames
                val advanceJob = activeScope.launch {
                    activeAnimatic.advance(direction)
                }
                var emittedCompletionFrame = false
                try {
                    val maxFrames = MAX_SEGMENT_MINUTES * 60L * fps
                    var safetyFrames = 0L
                    while (!advanceJob.isCompleted && safetyFrames++ < maxFrames) {
                        val image = scene.render(nextTimeNanos())
                        if (activeAnimatic.scrubSettling) {
                            // Play-time-0 settle frames are not presentable video frames; do not
                            // emit or advance emittedFrameIndex.
                            image.close()
                        } else {
                            // A completed animation shows its resting picture, which stays sharp.
                            val samples = if (motionBlur == null || advanceJob.isCompleted) {
                                1
                            } else {
                                motionBlur.samplesWithin(activeAnimatic.remainingSegmentNanos(), fps)
                            }
                            writeRenderedImage(image, samples) { advanceJob.isCompleted || activeAnimatic.scrubSettling }
                            // When it ended in a later sample, the resting picture still needs a frame.
                            if (advanceJob.isCompleted && samples == 1) {
                                emittedCompletionFrame = true
                            }
                        }
                        yield()
                    }
                    sceneFailure.throwIfFailed()
                    if (!advanceJob.isCompleted) {
                        throw IOException("The animation before beat $beatIdx did not end within $MAX_SEGMENT_MINUTES minutes")
                    }
                } finally {
                    advanceJob.cancel()
                }

                val holdStartFrame = if (emittedCompletionFrame) {
                    (renderedFrames - 1).coerceAtLeast(transitionStartFrame)
                } else {
                    renderedFrames
                }
                val beatHoldFrames = holdFramesPerBeat[beatIdx]
                val remainingHoldFrames = if (emittedCompletionFrame) beatHoldFrames - 1 else beatHoldFrames
                repeat(remainingHoldFrames.coerceAtLeast(0)) {
                    val holdImage = scene.render(nextTimeNanos())
                    writeRenderedImage(holdImage, samplesAtRest(isLastFrame = it == remainingHoldFrames - 1))
                    yield()
                }
                onBeatSpan?.invoke(
                    BeatExportSpan(
                        beatOrdinal = beatIdx,
                        index = indices[beatIdx],
                        transitionStartFrame = transitionStartFrame,
                        holdStartFrame = holdStartFrame,
                        endFrameExclusive = renderedFrames,
                        fps = fps,
                    ),
                )
            }

            updateStatus(ExportStatus.Exporting(1.0f, "Encoding MP4\u2026"))
            activeSink.finish()
            finishedCleanly = true
            updateStatus(null)
        } finally {
            val toAbort = sink
            if (!finishedCleanly && toAbort != null) {
                withContext(NonCancellable + Dispatchers.IO) {
                    runInterruptible { toAbort.abort() }
                }
            }
            bitmap.close()
            scene.close()
        }
    }

    internal suspend fun estimateTotalFrames(storyboard: Storyboard): Int {
        if (storyboard.indices.isEmpty()) return 0
        val holdFramesPerBeat = holdFramesPerBeat(storyboard)
        // Like the export itself, the measurement scene runs on the AWT event thread.
        return OffscreenSceneThread.run { estimateTotalFrames(storyboard, fps, holdFramesPerBeat) }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private suspend fun estimateTotalFrames(
        storyboard: Storyboard,
        fps: Int,
        holdFramesPerBeat: IntArray,
    ): Int {
        val beatCount = storyboard.indices.size
        val holdTotal = holdFramesPerBeat.sum()
        if (beatCount <= 1) return holdTotal

        var animatic: Animatic? = null
        var sceneScope: CoroutineScope? = null
        // Measurement pass intentionally leaves LocalExportEmittedFrameIndex / LocalExportFps null
        // so non-emitted measurement renders never advance emitted-frame time.
        // Its failures only make the estimate wrong: the export scene finds and reports its own.
        val measurementFailure = OffscreenSceneFailure()
        val scene = ImageComposeScene(
            width = 64,
            height = 36,
            density = storyboard.format.density,
            coroutineContext = OffscreenSceneThread.dispatcher + measurementFailure,
        ) {
            sceneScope = rememberCoroutineScope()
            val a = rememberAnimatic(storyboard = { storyboard })
            animatic = a
            Easel(a, mode = SceneMode.Preview)
        }
        var transitionFrames = 0
        try {
            scene.render(0L).close()
            val activeAnimatic = animatic ?: return holdTotal
            val activeScope = sceneScope ?: return holdTotal
            val job = activeScope.launch {
                val durations = activeAnimatic.measurePlaybackDurationsNanos()
                for (duration in durations) {
                    transitionFrames += transitionFramesForDurationNanos(duration, fps)
                }
            }
            try {
                var frames = 0
                while (!job.isCompleted && frames < MAX_MEASUREMENT_FRAMES) {
                    val timeNanos = (++frames).toLong() * 1_000_000_000L / fps
                    scene.render(timeNanos).close()
                    if (frames % 16 == 0) yield()
                }
            } finally {
                job.cancel()
            }
        } finally {
            scene.close()
        }
        measurementFailure.cause?.let { EaselLog.warn("Could not measure the whole MP4 export: {}", it::class.simpleName) }
        return holdTotal + transitionFrames
    }
}

/**
 * How long the running segment still moves. The fraction is a `Float`, so this is a little less than the
 * real time: a sample must never reach the end by a rounding error.
 */
private fun Animatic.remainingSegmentNanos(): Double {
    val duration = activeSegmentDurationNanos.toDouble()
    return (1.0 - activeFraction) * duration - duration * 1e-6 - 1_000.0
}

/**
 * Computes the hold frame count for [index].
 *
 * - When [holdDurationForState] is `null`, preserves legacy truncating arithmetic
 *   `((beatHoldMillis * fps) / 1000L).toInt().coerceAtLeast(1)`.
 * - When [holdDurationForState] is supplied, rounds `(duration * fps)` to the nearest integer frame
 *   count (half-up) with a minimum of `1` frame (so `Duration.ZERO` / `autoAdvanceMs = 0` yields `1`).
 */
internal fun computeHoldFrames(
    index: Storyboard.Index,
    fps: Int,
    beatHoldMillis: Long,
    holdDurationForState: ((Storyboard.Index) -> Duration)?,
): Int {
    if (holdDurationForState == null) {
        return ((beatHoldMillis * fps) / 1000L).toInt().coerceAtLeast(1)
    }
    val duration = holdDurationForState(index)
    require(!duration.isNegative()) {
        "holdDurationForState($index) must be non-negative, got $duration"
    }
    if (duration == Duration.ZERO) return 1
    val wholeSecs = duration.inWholeSeconds
    val remNanos = (duration - wholeSecs.seconds).inWholeNanoseconds
    val rounded = wholeSecs * fps.toLong() + (remNanos * fps.toLong() + 500_000_000L) / 1_000_000_000L
    return rounded.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
}

/**
 * Exact integer ceiling of `(durationNanos * fps / 1_000_000_000)` to avoid IEEE-754 rounding drift
 * on frame-aligned durations (e.g. `250ms` at `60fps` == exact `15` frames).
 */
internal fun transitionFramesForDurationNanos(durationNanos: Long, fps: Int): Int {
    if (durationNanos <= 0L) return 0
    val wholeSecs = durationNanos / 1_000_000_000L
    val remNanos = durationNanos % 1_000_000_000L
    val total = wholeSecs * fps.toLong() + (remNanos * fps.toLong() + 999_999_999L) / 1_000_000_000L
    return total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

/** Whether ffmpeg runs. Throws when it is installed and does not, so that nobody is told to install it again. */
internal suspend fun defaultCheckFfmpegAvailable(
    searchPath: String? = System.getenv("PATH"),
    fallbackDirs: List<String> = HOMEBREW_BIN_DIRS,
): Boolean {
    val works = runInterruptible(Dispatchers.IO) {
        try {
            val process = ProcessBuilder(findFfmpeg(searchPath, fallbackDirs), "-version")
                .redirectErrorStream(true)
                .start()
            process.inputStream.use { it.readBytes() }
            val exited = process.waitFor(5, TimeUnit.SECONDS)
            if (!exited) {
                process.destroyForcibly()
                false
            } else {
                process.exitValue() == 0
            }
        } catch (_: IOException) {
            false
        }
    }
    if (!works && installedFfmpeg(searchPath, fallbackDirs) != null) throw FfmpegUnavailableException(FFMPEG_BROKEN_MESSAGE)
    return works
}

/** Throws an [IOException] with the message for the user when ffmpeg is missing or does not work. */
suspend fun requireFfmpeg(searchPath: String? = System.getenv("PATH"), fallbackDirs: List<String> = HOMEBREW_BIN_DIRS) {
    if (!defaultCheckFfmpegAvailable(searchPath, fallbackDirs)) throw FfmpegUnavailableException(FFMPEG_MISSING_MESSAGE)
}

/**
 * [VideoFrameSink] that pipes RGBA frames into `ffmpeg` and writes an H.264 MP4 to [outputPath].
 * H.264 needs even sides, so an odd [width] or [height] grows by one pixel that repeats the frame's edge.
 */
class FfmpegVideoFrameSink internal constructor(
    outputPath: Path,
    private val width: Int,
    private val height: Int,
    fps: Int,
    ffmpeg: String,
    startProcess: (ProcessBuilder) -> Process,
    onShutdown: (action: () -> Unit) -> (() -> Unit),
) : VideoFrameSink {
    constructor(outputPath: Path, width: Int, height: Int, fps: Int) :
        this(outputPath, width, height, fps, findFfmpeg(), ProcessBuilder::start, ::runAtShutdown)

    private val destination = exportDestination(outputPath)
    private val tempOutput: Path
    private val logFile: Path
    private val process: Process
    private val stdin: BufferedOutputStream
    private val cancelShutdownCleanup: () -> Unit

    @Volatile
    private var finished = false

    @Volatile
    private var aborted = false

    init {
        val parent = destination.parent
            ?: throw IOException("Invalid output path: $outputPath")
        if (!Files.isDirectory(parent)) {
            throw IOException("Output directory does not exist: $parent")
        }

        tempOutput = createExportTempFile(destination, extension = "mp4")
        logFile = try {
            Files.createTempFile(parent, ".storyboard-ffmpeg-", ".log")
        } catch (e: IOException) {
            runCatching { Files.deleteIfExists(tempOutput) }
            throw e
        }

        var spawned: Process? = null
        try {
            val command = ProcessBuilder(
                ffmpeg,
                "-y",
                "-f", "rawvideo",
                "-pix_fmt", "rgba",
                "-s", "${width + width % 2}x${height + height % 2}",
                "-r", fps.toString(),
                "-i", "-",
                "-vf", "pad=ceil(iw/2)*2:ceil(ih/2)*2,$BT709_FILTERS",
                "-c:v", "libx264",
                "-preset", "fast",
                "-crf", "18",
                "-pix_fmt", "yuv420p",
                "-color_range", "tv",
                "-colorspace", "bt709",
                "-color_primaries", "bt709",
                "-color_trc", "iec61966-2-1",
                "-movflags", "+faststart",
                tempOutput.toString(),
            )
                .redirectErrorStream(true)
                .redirectOutput(logFile.toFile())
            val started = startProcess(command)
            spawned = started
            if (Thread.currentThread().isInterrupted) {
                throw IOException("Interrupted while spawning ffmpeg")
            }
            process = started
            stdin = BufferedOutputStream(started.outputStream, 1024 * 1024)
            cancelShutdownCleanup = onShutdown { cleanUpAtShutdown(started, tempOutput, logFile) }
        } catch (t: Throwable) {
            spawned?.destroyForcibly()
            runCatching { Files.deleteIfExists(tempOutput) }
            runCatching { Files.deleteIfExists(logFile) }
            throw t
        }
    }

    override suspend fun writeFrame(rgbaBytes: ByteArray) {
        runInterruptible(Dispatchers.IO) {
            try {
                if (width % 2 == 0 && height % 2 == 0) stdin.write(rgbaBytes) else writeEvenFrame(rgbaBytes)
            } catch (e: IOException) {
                throw encoderFailure(e)
            }
        }
    }

    /** Repeats the last column, the last row or both. A black edge would also tint the pixels next to it. */
    private fun writeEvenFrame(rgbaBytes: ByteArray) {
        val rowBytes = width * 4
        for (y in 0 until height + height % 2) {
            val row = y.coerceAtMost(height - 1) * rowBytes
            stdin.write(rgbaBytes, row, rowBytes)
            if (width % 2 != 0) stdin.write(rgbaBytes, row + rowBytes - 4, 4)
        }
    }

    override suspend fun finish() {
        runInterruptible(Dispatchers.IO) {
            try {
                try {
                    stdin.flush()
                    stdin.close()
                } catch (e: IOException) {
                    throw encoderFailure(e)
                }
                val exitCode = process.waitFor()
                if (exitCode != 0) throw exitFailure(exitCode)
                if (!tempOutput.exists() || tempOutput.fileSize() <= 0L) {
                    throw IOException("ffmpeg produced an empty output file")
                }
                moveExportIntoPlace(tempOutput, destination)
                finished = true
            } finally {
                runCatching { Files.deleteIfExists(logFile) }
                if (finished) cancelShutdownCleanup()
            }
        }
    }

    override fun abort() {
        if (finished || aborted) return
        aborted = true
        runCatching { stdin.close() }
        if (process.isAlive) {
            process.destroy()
            val exited = runCatching { process.waitFor(500, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!exited) {
                process.destroyForcibly()
            }
        }
        runCatching { Files.deleteIfExists(tempOutput) }
        runCatching { Files.deleteIfExists(logFile) }
        cancelShutdownCleanup()
    }

    /**
     * Why the pipe to ffmpeg broke with [e]. ffmpeg closes it when it stops early, for example on a full
     * disk, and only its exit code and log say why ("Broken pipe" does not).
     */
    private fun encoderFailure(e: IOException): IOException =
        if (process.waitFor(ENCODER_EXIT_WAIT_SECONDS, TimeUnit.SECONDS)) {
            exitFailure(process.exitValue()).apply { initCause(e) }
        } else {
            e
        }

    private fun exitFailure(exitCode: Int): IOException {
        val logTail = readLogTail()
        val detail = if (logTail.isNotBlank()) ": $logTail" else ""
        return IOException("ffmpeg exited with code $exitCode$detail")
    }

    private fun readLogTail(): String =
        runCatching {
            if (logFile.exists()) {
                logFile.readLines().takeLast(6).joinToString(" | ")
            } else {
                ""
            }
        }.getOrDefault("")
}

/**
 * Stops ffmpeg and removes the unfinished files while the JVM shuts down. It leaves the pipe alone:
 * the export thread may still be writing to it, and closing it would wait for that write.
 */
private fun cleanUpAtShutdown(process: Process, vararg files: Path) {
    process.destroyForcibly()
    // Once it has ended, ffmpeg cannot create its output again.
    runCatching { process.waitFor(500, TimeUnit.MILLISECONDS) }
    for (file in files) runCatching { Files.deleteIfExists(file) }
}

private suspend fun chooseVideoExportTarget(suggestedName: String): Path? =
    FileKit.openFileSaver(
        suggestedName = suggestedName,
        defaultExtension = "mp4",
        allowedExtensions = setOf("mp4"),
    )?.file?.toPath()
