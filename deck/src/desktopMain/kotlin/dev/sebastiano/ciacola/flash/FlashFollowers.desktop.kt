package dev.sebastiano.ciacola.flash

private const val UP: Byte = 1
private const val DOWN: Byte = -1

/**
 * Finds the general changes of relative luminance in each of [cells] cells: 0.1 or more from the last peak
 * or valley, with the darker side below 0.8.
 */
internal class BrightnessFollower(cells: Int) {
    private val direction = ByteArray(cells)
    private val low = FloatArray(cells) { Float.POSITIVE_INFINITY }
    private val high = FloatArray(cells) { Float.NEGATIVE_INFINITY }

    /** Whether the next [luminance] of [cell] completes a change. */
    fun changes(cell: Int, luminance: Float): Boolean {
        val going = direction[cell]
        if (going != UP && luminance < low[cell]) low[cell] = luminance
        if (going != DOWN && luminance > high[cell]) high[cell] = luminance
        if (going != UP && luminance - low[cell] >= CHANGE && low[cell] < DARK_SIDE_LIMIT) {
            direction[cell] = UP
            high[cell] = luminance
            return true
        }
        if (going != DOWN && high[cell] - luminance >= CHANGE && luminance < DARK_SIDE_LIMIT) {
            direction[cell] = DOWN
            low[cell] = luminance
            return true
        }
        return false
    }

    private companion object {
        // Just under 0.1 and 0.8, so that rounding does not decide about a value that is exactly there.
        const val CHANGE = 0.0999f
        const val DARK_SIDE_LIMIT = 0.7999f
    }
}

/**
 * Finds the changes to and from a saturated red in each of [cells] cells.
 *
 * WCAG: one of the two colors has `R / (R + G + B) >= 0.8`, and the two are more than 0.2 apart in the
 * CIE 1976 UCS diagram (u', v').
 *
 * A color is a point, so it has no peak or valley of its own. Here the distance to pure red gives the order.
 * While a cell is red, this keeps its saturated red that is nearest to pure red. While it is not, this keeps
 * its color that is farthest from pure red. A change is a move of more than 0.2 from the kept color:
 * away from the kept red, or from the kept other color to a saturated red. Then the cell waits for the
 * opposite change, so a slow ramp counts once, however many frames it takes.
 *
 * It can miss a change that is only just over 0.2, when the kept color is a little nearer to the new color
 * than another color of the same stretch was. Two saturated reds are never 0.2 apart.
 *
 * Black has no place in the diagram. Here it counts as gray, because a dark screen reflects the light of the
 * room. So red and black are a red flash, also when the red is too dark for a general flash. Colors that are
 * nearly black (`R + G + B` below 0.02) count as black. Dark colors above that, up to 0.1, are skipped and
 * the cell stays as it was, so noise in a dark picture changes nothing. This misses flashes of a red darker
 * than about sRGB 89.
 */
internal class RedFollower(cells: Int) {
    private val direction = ByteArray(cells)
    private val redU = FloatArray(cells)
    private val redV = FloatArray(cells)
    private val redDistance = FloatArray(cells) { Float.POSITIVE_INFINITY }
    private val otherU = FloatArray(cells)
    private val otherV = FloatArray(cells)
    private val otherDistance = FloatArray(cells) { Float.NEGATIVE_INFINITY }

    /** Whether the next color of [cell], in linear light, completes a change. */
    fun changes(cell: Int, red: Float, green: Float, blue: Float): Boolean {
        val sum = red + green + blue
        if (sum >= BLACK && sum < DARK) return false
        val isBlack = sum < BLACK
        val r = if (isBlack) 1f else red
        val g = if (isBlack) 1f else green
        val b = if (isBlack) 1f else blue

        val x = 0.4124564f * r + 0.3575761f * g + 0.1804375f * b
        val y = 0.2126729f * r + 0.7151522f * g + 0.0721750f * b
        val z = 0.0193339f * r + 0.1191920f * g + 0.9503041f * b
        val scale = x + 15f * y + 3f * z
        val u = 4f * x / scale
        val v = 9f * y / scale
        val isRed = !isBlack && red / sum >= SATURATED_RED
        val distance = squaredDistance(u, v, PURE_RED_U, PURE_RED_V)

        val going = direction[cell]
        if (going != DOWN && isRed && distance < redDistance[cell]) keepRed(cell, u, v, distance)
        if (going != UP && distance > otherDistance[cell]) keepOther(cell, u, v, distance)
        if (going != UP && isRed && squaredDistance(u, v, otherU[cell], otherV[cell]) > CHANGE_SQUARED) {
            direction[cell] = UP
            keepRed(cell, u, v, distance)
            return true
        }
        val hasBeenRed = redDistance[cell] != Float.POSITIVE_INFINITY
        if (going != DOWN && hasBeenRed && squaredDistance(u, v, redU[cell], redV[cell]) > CHANGE_SQUARED) {
            direction[cell] = DOWN
            keepOther(cell, u, v, distance)
            return true
        }
        return false
    }

    private fun keepRed(cell: Int, u: Float, v: Float, distance: Float) {
        redU[cell] = u
        redV[cell] = v
        redDistance[cell] = distance
    }

    private fun keepOther(cell: Int, u: Float, v: Float, distance: Float) {
        otherU[cell] = u
        otherV[cell] = v
        otherDistance[cell] = distance
    }

    private fun squaredDistance(u1: Float, v1: Float, u2: Float, v2: Float): Float =
        (u1 - u2) * (u1 - u2) + (v1 - v2) * (v1 - v2)

    private companion object {
        const val SATURATED_RED = 0.8f
        const val CHANGE_SQUARED = 0.2f * 0.2f

        /** The place of sRGB red, (1, 0, 0), in the diagram. */
        const val PURE_RED_U = 0.450706f
        const val PURE_RED_V = 0.522887f

        const val BLACK = 0.02f
        const val DARK = 0.1f
    }
}
