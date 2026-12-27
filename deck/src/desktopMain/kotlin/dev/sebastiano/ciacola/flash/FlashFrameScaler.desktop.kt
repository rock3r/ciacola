package dev.sebastiano.ciacola.flash

import kotlin.math.max
import kotlin.math.pow

/**
 * Turns RGBA frames of [width] by [height] sRGB pixels into the small linear frames that [FlashAnalyzer]
 * takes. Each cell is the average of a few evenly spaced pixels, about 100,000 to 250,000 in a whole frame.
 */
internal class FlashFrameScaler(
    private val width: Int,
    private val height: Int,
    private val columns: Int = FlashAnalyzer.COLUMNS,
    private val rows: Int = FlashAnalyzer.ROWS,
) {
    private val stepX = oddStep(width / columns)
    private val stepY = oddStep(height / rows)
    private val cells = FloatArray(columns * rows * 3)

    /** The next call writes over the array that this one returns. */
    fun scale(rgba: ByteArray): FloatArray {
        require(rgba.size >= width * height * 4) { "The frame is smaller than ${width}x$height" }
        for (row in 0 until rows) {
            val top = row * height / rows
            val bottom = max(top + 1, (row + 1) * height / rows)
            for (column in 0 until columns) {
                val left = column * width / columns
                val right = max(left + 1, (column + 1) * width / columns)
                average(rgba, left, top, right, bottom, (row * columns + column) * 3)
            }
        }
        return cells
    }

    private fun average(rgba: ByteArray, left: Int, top: Int, right: Int, bottom: Int, target: Int) {
        var red = 0f
        var green = 0f
        var blue = 0f
        var count = 0
        for (y in top until bottom step stepY) for (x in left until right step stepX) {
            val pixel = (y * width + x) * 4
            red += LINEAR[rgba[pixel].toInt() and 0xFF]
            green += LINEAR[rgba[pixel + 1].toInt() and 0xFF]
            blue += LINEAR[rgba[pixel + 2].toInt() and 0xFF]
            count++
        }
        cells[target] = red / count
        cells[target + 1] = green / count
        cells[target + 2] = blue / count
    }

    private companion object {
        const val SAMPLES_PER_SIDE = 4

        /** An odd step does not always hit the same squares of a one pixel checkerboard. */
        fun oddStep(cellSize: Int): Int {
            val step = max(1, cellSize / SAMPLES_PER_SIDE)
            return if (step % 2 == 0) step - 1 else step
        }

        /** The linear light of each 8-bit sRGB value, as WCAG defines it for relative luminance. */
        val LINEAR = FloatArray(256) { value ->
            val srgb = value / 255.0
            (if (srgb <= 0.04045) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)).toFloat()
        }
    }
}
