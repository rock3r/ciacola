package dev.sebastiano.ciacola.studio

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Disabled app bar icons are drawn greyed out, like IntelliJ's disabled icons, instead of being
 * flattened to one tint colour that hides the details of multi-colour icons (#219).
 */
class DisabledIconColorFilterTest {
    private fun apply(r: Float, g: Float, b: Float, a: Float): FloatArray {
        val m = disabledIconColorMatrix().values
        val v = floatArrayOf(r, g, b, a)
        return FloatArray(4) { row ->
            (0 until 4).sumOf { col -> (m[row * 5 + col] * v[col]).toDouble() }.toFloat() + m[row * 5 + 4]
        }
    }

    @Test
    fun desaturatesColours() {
        val out = apply(1f, 0f, 0f, 1f)
        assertTrue(abs(out[0] - out[1]) < 1e-4f && abs(out[1] - out[2]) < 1e-4f, "red must become grey: ${out.toList()}")
    }

    @Test
    fun keepsDifferentShadesDistinct() {
        val light = apply(0.9f, 0.9f, 0.9f, 1f)
        val dark = apply(0.2f, 0.2f, 0.2f, 1f)
        assertTrue(light[0] - dark[0] > 0.5f, "interior details must survive: ${light[0]} vs ${dark[0]}")
    }

    @Test
    fun halvesOpacity() {
        assertEquals(0.5f, apply(0.3f, 0.6f, 0.9f, 1f)[3], 1e-4f)
    }
}
