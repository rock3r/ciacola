package dev.bnorm.storyboard.easel.export

import java.util.stream.IntStream
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Motion blur of a video export. While something moves, each frame is the average of [samples] pictures,
 * taken at even steps while the shutter is open.
 *
 * The shutter opens at the frame's own time and stays open for half of the frame (180 degrees). The first
 * picture is then the frame as it is without blur, so the renderer never has to guess what comes next: it
 * already knows if the animation has ended there, and it only moves forward in time.
 */
class VideoMotionBlur(val samples: Int = DEFAULT_SAMPLES) {
    init {
        require(samples in SAMPLES) { "Motion blur takes ${SAMPLES.first} to ${SAMPLES.last} samples, got $samples" }
    }

    /** One frame lasts this many steps between two samples: the samples cover the first half of it. */
    internal val stepsPerFrame: Int get() = 2 * (samples - 1)

    /**
     * How many samples fit in the current span when it ends in [remainingNanos]. A sample at or after the
     * end would show the next picture. At least 1, the frame itself.
     */
    internal fun samplesWithin(remainingNanos: Double, fps: Int): Int {
        val stepNanos = 1e9 / (fps.toDouble() * stepsPerFrame)
        return (1 until samples).count { it * stepNanos < remainingNanos } + 1
    }

    companion object {
        const val DEFAULT_SAMPLES: Int = 8
        val SAMPLES: IntRange = 2..32
    }
}

/** The weights of [LinearLightAverage] add up to this, which stands for 1. */
internal const val WEIGHT_ONE = 1 shl 14

/**
 * The weights of [samples] pictures in a Hann window, which is high in the middle and low at both ends. The
 * zeros of the window are one step outside, so every picture counts. They add up to exactly [WEIGHT_ONE].
 */
internal fun hannWeights(samples: Int): IntArray {
    require(samples > 0) { "samples must be positive, got $samples" }
    val window = DoubleArray(samples) { sin(PI * (it + 1) / (samples + 1)).pow(2) }
    val sum = window.sum()
    val weights = IntArray(samples) { (window[it] / sum * WEIGHT_ONE).roundToInt() }
    // The middle has the largest weight, so the rounding error matters least there.
    weights[samples / 2] += WEIGHT_ONE - weights.sum()
    return weights
}

/**
 * Averages RGBA pictures of [pixels] sRGB pixels in linear light. It counts in whole numbers, so the
 * average of equal pictures is exactly that picture. One instance is used for all frames of a video.
 */
internal class LinearLightAverage(private val pixels: Int) {
    private val sums = IntArray(pixels * 4)
    private var weightSum = 0

    fun reset() {
        sums.fill(0)
        weightSum = 0
    }

    /** Adds a picture. The weights between two calls of [reset] add up to at most [WEIGHT_ONE]. */
    fun add(rgba: ByteArray, weight: Int) {
        weightSum += weight
        check(weightSum <= WEIGHT_ONE) { "The weights add up to $weightSum, more than $WEIGHT_ONE" }
        forEachPart { from, until ->
            for (i in from until until step 4) {
                sums[i] += TO_LINEAR[rgba[i].toInt() and 0xFF] * weight
                sums[i + 1] += TO_LINEAR[rgba[i + 1].toInt() and 0xFF] * weight
                sums[i + 2] += TO_LINEAR[rgba[i + 2].toInt() and 0xFF] * weight
                // Alpha is not light: it is averaged as it is.
                sums[i + 3] += (rgba[i + 3].toInt() and 0xFF) * weight
            }
        }
    }

    /** Writes the average of the added pictures to [rgba]. */
    fun writeTo(rgba: ByteArray) {
        check(weightSum > 0) { "No picture was added" }
        val total = weightSum
        val half = total / 2
        forEachPart { from, until ->
            for (i in from until until step 4) {
                rgba[i] = TO_SRGB[(sums[i] + half) / total]
                rgba[i + 1] = TO_SRGB[(sums[i + 1] + half) / total]
                rgba[i + 2] = TO_SRGB[(sums[i + 2] + half) / total]
                rgba[i + 3] = ((sums[i + 3] + half) / total).toByte()
            }
        }
    }

    /** Runs [block] for parts of the array that do not overlap, on several threads. */
    private fun forEachPart(block: (from: Int, until: Int) -> Unit) {
        val parts = (pixels + PART_PIXELS - 1) / PART_PIXELS
        IntStream.range(0, parts).parallel().forEach { part ->
            block(part * PART_PIXELS * 4, minOf(pixels, (part + 1) * PART_PIXELS) * 4)
        }
    }

    private companion object {
        const val PART_PIXELS = 1 shl 16
        const val LINEAR_MAX = 65_535

        /** Linear light of each 8-bit sRGB value. All 256 values differ, so [TO_SRGB] gives each one back. */
        val TO_LINEAR = IntArray(256) { value ->
            val srgb = value / 255.0
            val linear = if (srgb <= 0.04045) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
            (linear * LINEAR_MAX).roundToInt()
        }

        val TO_SRGB = ByteArray(LINEAR_MAX + 1) { value ->
            val linear = value.toDouble() / LINEAR_MAX
            val srgb = if (linear <= 0.0031308) linear * 12.92 else 1.055 * linear.pow(1 / 2.4) - 0.055
            (srgb * 255).roundToInt().toByte()
        }
    }
}
