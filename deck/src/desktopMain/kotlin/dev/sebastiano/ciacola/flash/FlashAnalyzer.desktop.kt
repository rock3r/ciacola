package dev.sebastiano.ciacola.flash

import kotlin.math.max
import kotlin.math.min

internal enum class FlashKind {
    /** The picture gets lighter and darker. */
    General,

    /** The picture changes to and from a saturated red. */
    Red,
}

/** A part of the picture, in fractions of its width and height. */
internal data class FlashRegion(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun union(other: FlashRegion) =
        FlashRegion(min(left, other.left), min(top, other.top), max(right, other.right), max(bottom, other.bottom))
}

/**
 * A stretch of time with more than three flashes in one second.
 *
 * [startNanos] is the first change that counts and [endNanos] the last one. [flashesInWorstSecond] is
 * the number that more than a quarter of the visual field reaches.
 */
internal data class FlashViolation(
    val kind: FlashKind,
    val startNanos: Long,
    val endNanos: Long,
    val flashesInWorstSecond: Int,
    val region: FlashRegion,
)

/**
 * Finds flashes that WCAG success criterion 2.3.1 ("Three Flashes or Below Threshold") does not allow.
 *
 * It takes small frames of [columns] by [rows] cells, one at a time, and keeps no frame. For each cell it
 * remembers only the last peak or valley and the times of the last changes.
 *
 * - A change goes from one peak or valley to the next, however many frames it takes, and counts once.
 * - Two opposite changes are one flash. More than three flashes in any one second are too many.
 * - A general change is 0.1 or more of relative luminance, with the darker side below 0.8.
 * - A red change goes to or from a saturated red, and the two colors are far enough apart. See [RedFollower].
 * - The cells that flash must cover more than a quarter of a 10 degree visual field. WCAG estimates that
 *   field as 341 x 256 pixels of a 1024 x 768 screen, so here it is a third of the width by a third of
 *   the height of the picture, at any place.
 * - WCAG counts only flashes that are concurrent and contiguous. This counts all the flashing cells in the
 *   field, also when they do not touch or do not flash in step, so it is stricter.
 */
internal class FlashAnalyzer(private val columns: Int = COLUMNS, private val rows: Int = ROWS) {
    init {
        require(columns >= 3 && rows >= 3) { "The grid needs at least 3 x 3 cells, got ${columns}x$rows" }
    }

    private val brightness = BrightnessFollower(columns * rows)
    private val redness = RedFollower(columns * rows)
    private val general = FlashCounter(FlashKind.General)
    private val red = FlashCounter(FlashKind.Red)
    private var lastNanos = Long.MIN_VALUE

    /**
     * Looks at the next frame. [linearRgb] has the red, green and blue of each cell, row by row, as linear
     * light from 0 to 1. The caller can reuse the array.
     */
    fun addFrame(timeNanos: Long, linearRgb: FloatArray) {
        require(linearRgb.size == columns * rows * 3) { "Expected ${columns * rows * 3} values, got ${linearRgb.size}" }
        require(timeNanos > lastNanos) { "Frames must be in time order" }
        lastNanos = timeNanos
        var generalChanged = false
        var redChanged = false
        for (cell in 0 until columns * rows) {
            val r = linearRgb[cell * 3]
            val g = linearRgb[cell * 3 + 1]
            val b = linearRgb[cell * 3 + 2]
            if (brightness.changes(cell, 0.2126f * r + 0.7152f * g + 0.0722f * b)) {
                general.addChange(cell, timeNanos)
                generalChanged = true
            }
            if (redness.changes(cell, r, g, b)) {
                red.addChange(cell, timeNanos)
                redChanged = true
            }
        }
        // The number of flashes in the last second only grows when something changes.
        if (generalChanged) general.check(timeNanos)
        if (redChanged) red.check(timeNanos)
    }

    /** What was found so far, in time order. */
    fun violations(): List<FlashViolation> = (general.found + red.found).sortedBy { it.startNanos }

    /** Counts the changes in every cell and finds the places with too many flashes. */
    private inner class FlashCounter(private val kind: FlashKind) {
        private val changeCount = IntArray(columns * rows)
        private val changeTimes = LongArray(columns * rows * MAX_CHANGES)

        /** How many cells flash too often above and to the left of each corner of the grid. */
        private val sums = IntArray((columns + 1) * (rows + 1))
        val found = ArrayList<FlashViolation>()

        fun addChange(cell: Int, now: Long) {
            changeTimes[cell * MAX_CHANGES + changeCount[cell] % MAX_CHANGES] = now
            changeCount[cell]++
        }

        /** The time of the change that is [back] changes before the last one of [cell]. */
        private fun changeTime(cell: Int, back: Int): Long =
            changeTimes[cell * MAX_CHANGES + (changeCount[cell] - 1 - back) % MAX_CHANGES]

        private fun flashesTooOften(cell: Int, now: Long): Boolean =
            changeCount[cell] >= CHANGES_OVER_LIMIT && changeTime(cell, CHANGES_OVER_LIMIT - 1) > now - ONE_SECOND

        private fun changesInLastSecond(cell: Int, now: Long): Int {
            val known = min(changeCount[cell], MAX_CHANGES)
            var count = 0
            while (count < known && changeTime(cell, count) > now - ONE_SECOND) count++
            return count
        }

        fun check(now: Long) {
            val stride = columns + 1
            for (row in 0 until rows) {
                var inRow = 0
                for (column in 0 until columns) {
                    if (flashesTooOften(row * columns + column, now)) inRow++
                    sums[(row + 1) * stride + column + 1] = sums[row * stride + column + 1] + inRow
                }
            }
            val width = columns / 3
            val height = rows / 3
            val area = width * height
            if (sums.last() * 4 <= area) return

            var most = 0
            var mostLeft = 0
            var mostTop = 0
            // The part of the grid that all the fields with too many flashing cells cover together.
            var left = columns
            var top = rows
            var right = 0
            var bottom = 0
            for (y in 0..rows - height) {
                for (x in 0..columns - width) {
                    val flashing = sums[(y + height) * stride + x + width] - sums[y * stride + x + width] -
                        sums[(y + height) * stride + x] + sums[y * stride + x]
                    if (flashing * 4 <= area) continue
                    if (flashing > most) {
                        most = flashing
                        mostLeft = x
                        mostTop = y
                    }
                    left = min(left, x)
                    top = min(top, y)
                    right = max(right, x + width)
                    bottom = max(bottom, y + height)
                }
            }
            if (most == 0) return
            record(now, mostLeft, mostTop, width, height, flashingRegion(now, left, top, right, bottom))
        }

        /** The box around the cells that flash too often between the given sides. */
        private fun flashingRegion(now: Long, left: Int, top: Int, right: Int, bottom: Int): FlashRegion {
            var minX = right
            var minY = bottom
            var maxX = left
            var maxY = top
            for (y in top until bottom) for (x in left until right) {
                if (!flashesTooOften(y * columns + x, now)) continue
                minX = min(minX, x)
                minY = min(minY, y)
                maxX = max(maxX, x + 1)
                maxY = max(maxY, y + 1)
            }
            return FlashRegion(
                minX.toFloat() / columns,
                minY.toFloat() / rows,
                maxX.toFloat() / columns,
                maxY.toFloat() / rows,
            )
        }

        private fun record(now: Long, left: Int, top: Int, width: Int, height: Int, region: FlashRegion) {
            var start = now
            val cellsWithFlashes = IntArray(MAX_CHANGES / 2 + 1)
            for (y in top until top + height) for (x in left until left + width) {
                val cell = y * columns + x
                if (!flashesTooOften(cell, now)) continue
                val changes = changesInLastSecond(cell, now)
                start = min(start, changeTime(cell, changes - 1))
                cellsWithFlashes[changes / 2]++
            }
            var flashes = cellsWithFlashes.lastIndex
            var reached = cellsWithFlashes[flashes]
            while (reached * 4 <= width * height) reached += cellsWithFlashes[--flashes]

            val last = found.lastOrNull()
            if (last != null && start - last.endNanos <= ONE_SECOND) {
                found[found.lastIndex] = last.copy(
                    endNanos = now,
                    flashesInWorstSecond = max(last.flashesInWorstSecond, flashes),
                    region = last.region.union(region),
                )
            } else {
                found += FlashViolation(kind, start, now, flashes, region)
            }
        }
    }

    companion object {
        /** A cell is about 0.3 degrees wide, so patterns finer than that blend into an even color. */
        const val COLUMNS = 96
        const val ROWS = 54

        private const val ONE_SECOND = 1_000_000_000L

        /** Four flashes, the first number that is more than three. */
        private const val CHANGES_OVER_LIMIT = 8

        /** The changes that a cell remembers: a full second at 60 fps. */
        private const val MAX_CHANGES = 64
    }
}
