package dev.sebastiano.ciacola.decks

import androidx.compose.ui.unit.IntSize
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.export.BeatExportSpan
import dev.bnorm.storyboard.easel.export.FfmpegVideoFrameSink
import dev.bnorm.storyboard.easel.export.StoryboardVideoExporter
import dev.bnorm.storyboard.easel.export.VideoFrameSink
import dev.bnorm.storyboard.easel.export.VideoMotionBlur
import dev.bnorm.storyboard.easel.export.requireFfmpeg
import dev.sebastiano.ciacola.flash.FlashAnalyzer
import dev.sebastiano.ciacola.flash.FlashFrameScaler
import dev.sebastiano.ciacola.flash.FlashKind
import dev.sebastiano.ciacola.flash.FlashRegion
import dev.sebastiano.ciacola.flash.FlashViolation
import java.nio.file.Path
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal typealias VideoExporterFactory = (
    fps: Int,
    holdDurationForState: (Storyboard.Index) -> Duration,
    outputSize: IntSize,
    onBeatSpan: (BeatExportSpan) -> Unit,
    backward: Boolean,
    flashCheck: VideoFlashCheck,
    motionBlur: VideoMotionBlur?,
) -> StoryboardVideoExporter

internal val defaultVideoExporterFactory: VideoExporterFactory =
    { fps, holdDurationForState, outputSize, onBeatSpan, backward, flashCheck, motionBlur ->
        StoryboardVideoExporter(
            fps = fps,
            ffmpegChecker = {
                if (flashCheck.writesVideo) requireFfmpeg()
                true
            },
            sinkFactory = flashCheck::openSink,
            holdDurationForState = holdDurationForState,
            outputSize = outputSize,
            onBeatSpan = onBeatSpan,
            backward = backward,
            motionBlur = motionBlur,
        )
    }

/**
 * Looks for flashes that can cause seizures in the frames of one video export, on their way to the encoder.
 * It never stops the export. Without [writesVideo] the frames go nowhere else, so no ffmpeg is needed.
 */
internal class VideoFlashCheck(
    val writesVideo: Boolean = true,
    private val openEncoder: (path: Path, width: Int, height: Int, fps: Int) -> VideoFrameSink =
        { path, width, height, fps -> FfmpegVideoFrameSink(path, width, height, fps) },
) {
    private val analyzer = FlashAnalyzer()
    private var fps = 1
    private var frames = 0L
    private var hasFailed = false

    fun openSink(path: Path, width: Int, height: Int, fps: Int): VideoFrameSink {
        this.fps = fps
        val encoder = if (writesVideo) openEncoder(path, width, height, fps) else null
        val scaler = FlashFrameScaler(width, height)
        return object : VideoFrameSink {
            override suspend fun writeFrame(rgbaBytes: ByteArray) {
                withContext(Dispatchers.Default) { look(scaler, rgbaBytes) }
                encoder?.writeFrame(rgbaBytes)
            }

            override suspend fun finish() {
                encoder?.finish()
            }

            override fun abort() {
                encoder?.abort()
            }
        }
    }

    private fun look(scaler: FlashFrameScaler, rgba: ByteArray) {
        if (hasFailed) return
        try {
            analyzer.addFrame(frames * NANOS_PER_SECOND / fps, scaler.scale(rgba))
            frames++
        } catch (_: RuntimeException) {
            // A video without this check is better than no video.
            hasFailed = true
        }
    }

    /** Prints one line for each group of flashes, and what to do about them, to stderr. */
    fun printWarnings(spans: List<ExportedBeatSpan>) {
        warnings(spans).forEach(System.err::println)
        if (hasFailed) System.err.println("Note: The flash check stopped early, so it can miss flashes.")
    }

    /** Prints the warnings, and to stdout what a run that writes no video has checked. */
    fun printCheckOnlyResult(deckId: String, spans: List<ExportedBeatSpan>) {
        printWarnings(spans)
        val count = analyzer.violations().size
        val result = when (count) {
            0 -> "no quick flashes found"
            1 -> "1 flash warning"
            else -> "$count flash warnings"
        }
        println(String.format(Locale.US, "Checked '%s' (%d frames, %.1f s): %s.", deckId, frames, frames.toDouble() / fps, result))
    }

    fun warnings(spans: List<ExportedBeatSpan>): List<String> {
        val violations = analyzer.violations()
        if (violations.isEmpty()) return emptyList()
        return violations.map { warning(it, spans) } + ADVICE
    }

    /** The kinds of flashes during [span], for the spans file: `general`, `red`, `general+red` or nothing. */
    fun label(span: ExportedBeatSpan): String =
        analyzer.violations().filter { it.overlaps(span) }.map { it.kind.name.lowercase(Locale.ROOT) }
            .distinct().sorted().joinToString("+")

    private fun FlashViolation.overlaps(span: ExportedBeatSpan): Boolean =
        frameAt(startNanos) < span.span.endFrameExclusive && frameAt(endNanos) >= span.span.transitionStartFrame

    private fun frameAt(nanos: Long): Int = (nanos.toDouble() * fps / NANOS_PER_SECOND).roundToInt()

    private fun warning(violation: FlashViolation, spans: List<ExportedBeatSpan>): String {
        val red = if (violation.kind == FlashKind.Red) " red" else ""
        val time = String.format(
            Locale.US,
            "%.1f s to %.1f s",
            violation.startNanos.toDouble() / NANOS_PER_SECOND,
            violation.endNanos.toDouble() / NANOS_PER_SECOND,
        )
        return "Warning: ${subject(violation, spans)}$red up to ${violation.flashesInWorstSecond} times in one second, " +
            "${place(violation.region)}, from $time in the video."
    }

    /** Where the flashes are, with the verb. Slides and Build Steps count from 1, as in Studio. */
    private fun subject(violation: FlashViolation, spans: List<ExportedBeatSpan>): String {
        val during = spans.filter { violation.overlaps(it) }
        if (during.isEmpty()) return "The video flashes"
        val slides = during.map { it.originalSlideNumber1Based }
        val steps = during.map { it.beatIndex + 1 }
        return when {
            slides.min() != slides.max() -> "Slides ${slides.min()} to ${slides.max()} flash"
            steps.min() != steps.max() -> "Slide ${slides.first()}, Build Steps ${steps.min()} to ${steps.max()} flash"
            else -> "Slide ${slides.first()}, Build Step ${steps.first()} flashes"
        }
    }

    private fun place(region: FlashRegion): String {
        if (region.right - region.left >= MOST && region.bottom - region.top >= MOST) return "over most of the slide"
        val column = third((region.left + region.right) / 2)
        val row = third((region.top + region.bottom) / 2)
        val side = listOf("left", "middle", "right")[column]
        return when (row) {
            0 -> if (column == 1) "at the top" else "at the top $side"
            1 -> if (column == 1) "in the middle" else "on the $side"
            else -> if (column == 1) "at the bottom" else "at the bottom $side"
        }
    }

    private fun third(position: Float): Int = (position * 3).toInt().coerceIn(0, 2)

    private companion object {
        const val NANOS_PER_SECOND = 1_000_000_000L

        /** From this part of the width and of the height on, the flashes are not in one corner or side. */
        const val MOST = 0.6f

        const val ADVICE = "More than 3 flashes in one second can cause seizures in some people. " +
            "To be safe, slow the effect down, use softer colors or make it smaller."
    }
}
