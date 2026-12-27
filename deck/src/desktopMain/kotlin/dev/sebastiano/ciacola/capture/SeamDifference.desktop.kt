package dev.sebastiano.ciacola.capture

import kotlin.math.abs

/** The picture is compared on a grid about this many cells wide, whatever its size. */
private const val GRID_COLUMNS = 160

/**
 * The smallest colour change of a cell that counts, out of 255. In a picture 1280 pixels wide, a black
 * and white edge that moves by one pixel stays below it.
 */
private const val MIN_CELL_CHANGE = 16f

/** Where and how much a picture jumps. The box is in pixels of the picture, [right] and [bottom] excluded. */
internal data class SeamDifference(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    /** Share of the picture that changed, `0..1`. */
    val changed: Double,
    /** The strongest change after the blur, `0..1`: 1 is black to white. */
    val strength: Double,
)

/**
 * The jump between [end] and [start], or `null` when there is none to see. They are the RGBA frames
 * 1 ms before and 1 ms after a loop starts again.
 *
 * Both are averaged into cells and blurred, so antialiasing and fine noise do not count. [beforeEnd]
 * is the frame 1 ms before [end]. What changes at the same pace between those two is a flicker or a fast
 * move that is not special to the seam, so it does not count either.
 */
internal fun seamDifference(beforeEnd: ByteArray, end: ByteArray, start: ByteArray, width: Int, height: Int): SeamDifference? {
    val cell = ((width + GRID_COLUMNS - 1) / GRID_COLUMNS).coerceAtLeast(1)
    val columns = (width + cell - 1) / cell
    val rows = (height + cell - 1) / cell
    val usual = cellChanges(beforeEnd, end, width, height, cell, columns, rows)
    val atSeam = cellChanges(end, start, width, height, cell, columns, rows)

    var minX = columns
    var minY = rows
    var maxX = -1
    var maxY = -1
    var count = 0
    var strongest = 0f
    for (y in 0 until rows) for (x in 0 until columns) {
        val i = y * columns + x
        if (atSeam[i] - 2f * usual[i] < MIN_CELL_CHANGE) continue
        count++
        strongest = maxOf(strongest, atSeam[i])
        minX = minOf(minX, x)
        minY = minOf(minY, y)
        maxX = maxOf(maxX, x)
        maxY = maxOf(maxY, y)
    }
    if (count == 0) return null
    return SeamDifference(
        left = minX * cell,
        top = minY * cell,
        right = ((maxX + 1) * cell).coerceAtMost(width),
        bottom = ((maxY + 1) * cell).coerceAtMost(height),
        changed = count.toDouble() / (columns * rows),
        strength = strongest / 255.0,
    )
}

/** Per cell, the largest change of a colour channel from [a] to [b], averaged over the cell and its neighbours. */
private fun cellChanges(a: ByteArray, b: ByteArray, width: Int, height: Int, cell: Int, columns: Int, rows: Int): FloatArray {
    val sums = IntArray(columns * rows * 3)
    for (y in 0 until height) for (x in 0 until width) {
        val pixel = (y * width + x) * 4
        val at = (y / cell * columns + x / cell) * 3
        for (c in 0..2) sums[at + c] += (b[pixel + c].toInt() and 0xFF) - (a[pixel + c].toInt() and 0xFF)
    }
    val result = FloatArray(columns * rows)
    for (y in 0 until rows) for (x in 0 until columns) {
        val x0 = maxOf(x - 1, 0)
        val x1 = minOf(x + 1, columns - 1)
        val y0 = maxOf(y - 1, 0)
        val y1 = minOf(y + 1, rows - 1)
        // Cells at the right and bottom edge can be smaller.
        val pixels = (minOf((x1 + 1) * cell, width) - x0 * cell) * (minOf((y1 + 1) * cell, height) - y0 * cell)
        for (c in 0..2) {
            var sum = 0
            for (ny in y0..y1) for (nx in x0..x1) sum += sums[(ny * columns + nx) * 3 + c]
            result[y * columns + x] = maxOf(result[y * columns + x], abs(sum).toFloat() / pixels)
        }
    }
    return result
}
