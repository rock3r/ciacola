package dev.sebastiano.ciacola.replications.smooth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `smooth.attemptCounter`: pops in, ka-clonks (overshoot and settle), leaves. */
class SmoothBackportCH2SpecimensTest {
    private fun at(ms: Int) = attemptCounterPose(ms / 1000f)

    @Test
    fun `counter pops in, shows the old value, then leaves by the end of the cycle`() {
        assertTrue(at(0).pillAlpha <= 0.01f, "starts hidden")
        assertTrue(at(300).pillAlpha > 0.99f, "visible once popped in")
        assertEquals(0f, at(350).roll, "still on the old value before the clonk")
        assertTrue(at(ATTEMPT_COUNTER_CYCLE_MS).pillAlpha <= 0.001f, "gone at the end of the cycle")
    }

    @Test
    fun `clonk winds back, overshoots the new value, and settles on it`() {
        val samples = (0..ATTEMPT_COUNTER_CYCLE_MS step 10).map { at(it).roll }
        assertTrue(samples.min() < -0.05f, "winds back (ka) before the snap")
        assertTrue(samples.max() > 1.05f, "overshoots the new value (clonk)")
        val settled = at(1600).roll
        assertTrue(kotlin.math.abs(settled - 1f) < 0.01f, "settled on the new value, was $settled")
    }
}
