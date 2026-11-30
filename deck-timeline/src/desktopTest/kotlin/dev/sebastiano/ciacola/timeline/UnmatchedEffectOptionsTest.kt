package dev.sebastiano.ciacola.timeline

import kotlin.test.Test
import kotlin.test.assertTrue

/** The Magic Move inspector only offers effects that can carry an unmatched object in or out. */
class UnmatchedEffectOptionsTest {

    @Test
    fun `emphasis-only effects are not offered`() {
        for (id in listOf("jiggle", "pulse", "spin", "shake", "colorPulse", "wave", "trackingBreathe", "axisWave", "keyboard")) {
            assertTrue(id !in UNMATCHED_EFFECT_IDS, "$id offered: $UNMATCHED_EFFECT_IDS")
        }
        for (id in listOf("dissolve", "zoom", "moveIn", "pop", "flip", "drum")) {
            assertTrue(id in UNMATCHED_EFFECT_IDS, "$id missing: $UNMATCHED_EFFECT_IDS")
        }
    }
}
