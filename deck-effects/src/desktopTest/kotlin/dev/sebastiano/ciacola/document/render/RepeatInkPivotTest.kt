package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Offset
import dev.sebastiano.ciacola.document.RepeatCopy
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A preset's fallback field is spaced by the ink, so each copy must scale and turn around the ink
 * centre: the ink centre of a copy lands at the ink centre plus the copy's grid offset.
 */
class RepeatInkPivotTest {

    /** Where the frame-centred transform of [copy] sends a point [p] (relative to the frame centre). */
    private fun place(copy: RepeatCopy, p: Offset): Offset {
        val rad = copy.rotationDeg * PI.toFloat() / 180f
        val x = copy.scale * (cos(rad) * p.x - sin(rad) * p.y)
        val y = copy.scale * (sin(rad) * p.x + cos(rad) * p.y)
        return Offset(copy.dx + x, copy.dy + y)
    }

    @Test
    fun `copies scale and turn around the ink centre`() {
        val ink = Offset(-450f, 20f) // short left-aligned text in a wide frame
        val grid = listOf(
            RepeatCopy(dx = -55f, dy = 0f, scale = 0.5f, rotationDeg = 0f, alpha = 1f, colorT = Float.NaN),
            RepeatCopy(dx = 0f, dy = 66f, scale = 0.8f, rotationDeg = 30f, alpha = 1f, colorT = Float.NaN),
        )
        val pivoted = pivotOnInk(grid, ink)
        for ((before, after) in grid.zip(pivoted)) {
            val landed = place(after, ink)
            assertEquals(ink.x + before.dx, landed.x, 1e-3f)
            assertEquals(ink.y + before.dy, landed.y, 1e-3f)
            assertEquals(before.scale, after.scale)
            assertEquals(before.rotationDeg, after.rotationDeg)
        }
    }

    @Test
    fun `centred ink leaves the copies as they are`() {
        val grid = listOf(RepeatCopy(10f, 5f, 0.5f, 12f, 1f, Float.NaN))
        assertEquals(grid, pivotOnInk(grid, Offset.Zero))
    }
}
