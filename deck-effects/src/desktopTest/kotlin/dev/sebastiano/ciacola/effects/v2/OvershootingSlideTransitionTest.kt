package dev.sebastiano.ciacola.effects.v2

import androidx.compose.ui.geometry.Size
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A spring passes its end before it settles. Push, slide and reveal must stop at the stage edge
 * then: past it, the stage shows an empty strip (push) or the old slide again (slide).
 */
class OvershootingSlideTransitionTest {

    private val stage = Size(1000f, 500f)
    private val spring = CurveV2.Spring(damping = 0.3f, stiffness = 200f)
    private val fractions = (0..100).map { it / 100f }

    private fun frames(transition: SlideTransitionV2) =
        fractions.map { it to composeSlideTransition(transition, it, stage) }

    @Test
    fun `the spring passes its end`() {
        assertTrue(fractions.any { spring.sample(it) > 1.1f }, "control: the curve overshoots")
    }

    @Test
    fun `push with a spring leaves no gap at the trailing edge`() {
        for ((p, frame) in frames(SlideTransitionV2.Push(EffectDirection8.RightToLeft, spring))) {
            val b = frame.slideB.layer.translationX
            assertTrue(b in 0f..stage.width, "at $p the new slide starts at $b, inside the stage's right part")
            assertEquals(b - stage.width, frame.slideA.layer.translationX, 0.01f, "at $p the old slide ends where the new one starts")
        }
    }

    @Test
    fun `slide with a spring does not show the old slide again`() {
        for ((p, frame) in frames(SlideTransitionV2.Slide(EffectDirection8.RightToLeft, spring))) {
            val b = frame.slideB.layer.translationX
            assertTrue(b in 0f..stage.width, "at $p the new slide starts at $b")
        }
    }

    @Test
    fun `reveal with a spring keeps the old slide between its start and the stage edge`() {
        for ((p, frame) in frames(SlideTransitionV2.Reveal(EffectDirection8.RightToLeft, spring))) {
            val a = frame.slideA.layer.translationX
            assertTrue(a in -stage.width..0f, "at $p the old slide is at $a")
        }
    }
}
