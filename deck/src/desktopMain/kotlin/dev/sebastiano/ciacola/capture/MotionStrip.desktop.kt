package dev.sebastiano.ciacola.capture

import dev.sebastiano.ciacola.document.StageSize
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo

/**
 * About 60 frames per second. Deck times are whole milliseconds, so exactly 60 would give steps of 16 and
 * 17 ms in turn, and a smooth move would look uneven in the strip.
 */
private const val DEFAULT_STEP_MS = 16
private const val MAX_STEP_MS = 1_000
/** Rest shown on both sides of a transition. Without it, a jump at its start or end is one row at the edge. */
private const val TRANSITION_REST_MS = 160
private const val MAX_STRIP_FRAMES = 2_000
private const val MAX_STRIP_PIXELS = 10_000_000L

/** A straight line on the stage from ([x1], [y1]) to ([x2], [y2]), in the units of an element's `frame`. */
@Serializable
data class StripLine(val x1: Double, val y1: Double, val x2: Double, val y2: Double) {
    /** Why this line cannot be sampled on [stage], or `null`. */
    internal fun problem(stage: StageSize): String? {
        val inside = listOf(x1, x2).all { it >= 0.0 && it <= stage.width } && listOf(y1, y2).all { it >= 0.0 && it <= stage.height }
        if (inside) return null
        val points = listOf(x1, y1, x2, y2).joinToString(",") { it.toString().removeSuffix(".0") }
        return "The line $points goes outside the stage (${stage.width}x${stage.height})"
    }
}

/**
 * One motion strip: the colours along [line] in many frames, one row of a PNG for each frame.
 *
 * It takes its time range as a [SheetTarget] does. Set either [aroundMs] (deck time), with [spanMs]
 * milliseconds (default 1000) around it, or [slide], for [part] of [beat] (default 0).
 */
@Serializable
data class StripTarget(
    val line: StripLine,
    val aroundMs: Int? = null,
    val spanMs: Int? = null,
    val slide: String? = null,
    val beat: Int? = null,
    /** `null` is [SheetPart.Beat]. */
    val part: SheetPart? = null,
    /** Deck time between two rows. */
    val stepMs: Int = DEFAULT_STEP_MS,
) {
    /** What is wrong with this target whatever the deck, or `null`. */
    internal fun problem(): String? = when {
        (aroundMs != null) == (slide != null) -> "Give each motion strip either a slide or a deck time, not both or neither"
        aroundMs != null && (beat != null || part != null) -> "A motion strip around a deck time takes no slide, beat or part"
        slide != null && spanMs != null -> "The span of a motion strip only works around a deck time"
        aroundMs != null && aroundMs < 0 -> "Deck time must be 0 or more, got $aroundMs"
        spanMs != null && spanMs <= 0 -> "The span of a motion strip must be 1 ms or more, got $spanMs"
        beat != null && beat < 0 -> "Beats are numbered from 0, got $beat"
        stepMs !in 1..MAX_STEP_MS -> "The step of a motion strip must be 1 to $MAX_STEP_MS ms, got $stepMs"
        line.x1 == line.x2 && line.y1 == line.y2 -> "The line of a motion strip needs two different points"
        else -> null
    }
}

/**
 * How to read the PNG of a motion strip.
 *
 * Row `r`, counted from 0 at the top, shows the deck time `firstMs + r * stepMs`. The middle of column `c`,
 * counted from 0 at the left, is at `(c + 0.5) / width` of the way from the first point of [line] to the second.
 */
@Serializable
data class StripInfo(
    val width: Int,
    val height: Int,
    /** The axis of the picture along which time passes. */
    val timeAxis: String = "y",
    /** Where later frames are: always `down`, so the first frame is the top row. */
    val timeDirection: String = "down",
    /** The axis of the picture along [line]. Its first point is at the left. */
    val lineAxis: String = "x",
    /** In stage units. */
    val line: StripLine,
    /** Deck time of the top row. */
    val firstMs: Int,
    /** Deck time of the bottom row. */
    val lastMs: Int,
    /** Deck time between two rows. */
    val stepMs: Int,
)

/** Parses `x1,y1,x2,y2`, for example `0,540,1920,540`. */
internal fun parseStripLine(raw: String): StripLine {
    val values = raw.split(',').mapNotNull { it.trim().toDoubleOrNull()?.takeIf(Double::isFinite) }
    require(values.size == 4 && raw.count { it == ',' } == 3) {
        "Invalid --strip value '$raw' (expected x1,y1,x2,y2 in stage units, for example 0,540,1920,540)"
    }
    val (x1, y1, x2, y2) = values
    return StripLine(x1, y1, x2, y2)
}

/** The deck times of the rows of a strip. The step is always the same, so the shape of a move is true. */
internal object StripTimes {
    /** Times on the deck in the span around [momentMs], which is always one of them. */
    fun around(momentMs: Int, spanMs: Int?, stepMs: Int, totalMs: Int): IntProgression {
        require(momentMs <= totalMs) { "Deck time $momentMs ms is past the end of the deck ($totalMs ms)" }
        val span = spanMs ?: DEFAULT_SPAN_MS
        val before = minOf(span / 2, momentMs) / stepMs
        val after = minOf(span - span / 2, totalMs - momentMs) / stepMs
        return momentMs - before * stepMs..momentMs + after * stepMs step stepMs
    }

    /** Times from the start of [range] that never pass its end. */
    fun within(range: IntRange, stepMs: Int): IntProgression = range step stepMs

    /** Times through a whole transition, from its [range], and a little of the rest before and after it. */
    fun transition(range: IntRange, stepMs: Int, totalMs: Int): IntProgression {
        val before = minOf(TRANSITION_REST_MS, range.first) / stepMs
        val steps = (range.last - range.first + stepMs - 1) / stepMs + TRANSITION_REST_MS / stepMs
        return range.first - before * stepMs..minOf(range.first + steps * stepMs, totalMs) step stepMs
    }
}

/** Reads the colours along [line] from a picture of [width] x [height] pixels. */
internal class StripSampler(line: StripLine, stage: StageSize, private val width: Int, height: Int) {
    // A picture with other proportions than the stage shows it whole and centred.
    private val scale = minOf(width.toDouble() / stage.width, height.toDouble() / stage.height)
    private val left = (width - stage.width * scale) / 2
    private val top = (height - stage.height * scale) / 2

    /** The pixels of the stage, so that a sample at its edge does not take in the bars around it. */
    private val pixelColumns = pixels(left, stage.width * scale, width)
    private val pixelRows = pixels(top, stage.height * scale, height)

    /** One sample for each pixel of length that the line has in the picture. */
    val columns: Int = (hypot(line.x2 - line.x1, line.y2 - line.y1) * scale).roundToInt().coerceAtLeast(1)

    private val stepX = (line.x2 - line.x1) * scale / columns
    private val stepY = (line.y2 - line.y1) * scale / columns
    private val startX = left + line.x1 * scale + stepX / 2
    private val startY = top + line.y1 * scale + stepY / 2

    private fun pixels(start: Double, length: Double, size: Int): IntRange =
        floor(start).toInt().coerceIn(0, size - 1)..(ceil(start + length).toInt() - 1).coerceIn(0, size - 1)

    /** Writes one row of [columns] RGBA pixels into [target] at [offset]. Each mixes the four pixels around its place. */
    fun sample(rgba: ByteArray, target: ByteArray, offset: Int) {
        for (column in 0 until columns) {
            // The middle of pixel n is at n + 0.5.
            val x = startX + column * stepX - 0.5
            val y = startY + column * stepY - 0.5
            val x0 = floor(x).toInt()
            val y0 = floor(y).toInt()
            val rightShare = x - x0
            val lowerShare = y - y0
            for (channel in 0 until 4) {
                fun at(px: Int, py: Int): Int =
                    rgba[(py.coerceIn(pixelRows) * width + px.coerceIn(pixelColumns)) * 4 + channel].toInt() and 0xFF
                val upper = at(x0, y0) * (1 - rightShare) + at(x0 + 1, y0) * rightShare
                val lower = at(x0, y0 + 1) * (1 - rightShare) + at(x0 + 1, y0 + 1) * rightShare
                target[offset + column * 4 + channel] = (upper * (1 - lowerShare) + lower * lowerShare).roundToInt().toByte()
            }
        }
    }
}

internal class PlannedStrip(
    val fileName: String,
    private val target: StripTarget,
    private val sampler: StripSampler,
    val frames: List<PlannedFrame>,
) {
    fun info(): StripInfo = StripInfo(
        width = sampler.columns,
        height = frames.size,
        line = target.line,
        firstMs = frames.first().moment.timeMs,
        lastMs = frames.last().moment.timeMs,
        stepMs = target.stepMs,
    )

    /** Draws the strip as a PNG. It keeps only the samples of each frame that [capture] returns. */
    fun encodePng(capture: (PlannedFrame) -> ByteArray): ByteArray {
        val rowBytes = sampler.columns * 4
        val samples = ByteArray(rowBytes * frames.size)
        frames.forEachIndexed { row, frame -> sampler.sample(capture(frame), samples, row * rowBytes) }
        val info = ImageInfo(sampler.columns, frames.size, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
        return SkiaImage.makeRaster(info, samples, rowBytes).use { image ->
            image.encodeToData(EncodedImageFormat.PNG)?.use { it.bytes } ?: error("Could not encode the motion strip as PNG")
        }
    }

    companion object {
        /** Checks the size of the strip before anything is drawn. */
        fun plan(fileName: String, target: StripTarget, sampler: StripSampler, times: IntProgression, frameAt: (Int) -> PlannedFrame): PlannedStrip {
            val count = (times.last - times.first) / times.step + 1
            if (count < 2) {
                throw CaptureException("The motion strip would have only one frame. Use a longer time or a shorter step than ${target.stepMs} ms")
            }
            if (count > MAX_STRIP_FRAMES) {
                throw CaptureException(
                    "A motion strip can have at most $MAX_STRIP_FRAMES frames, this one needs $count. Use a shorter time or a longer step than ${target.stepMs} ms",
                )
            }
            if (count.toLong() * sampler.columns > MAX_STRIP_PIXELS) {
                throw CaptureException(
                    "The motion strip would be too large (${sampler.columns}x$count pixels). Use a smaller size, a shorter line or fewer frames",
                )
            }
            return PlannedStrip(fileName, target, sampler, times.map(frameAt))
        }
    }
}
