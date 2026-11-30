package dev.sebastiano.ciacola.effects.v2

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.render.DocumentColorResolver
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.document.render.toSlideTransitionV2
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The `flip` and `cube` slide transitions: turns, backface hiding, determinism and deck mapping. */
class FlipCubeTransitionTest {

    private val size = Size(1920f, 1080f)
    private val linear = CurveV2.Preset("linear")
    private val samples = (0..40).map { it / 40f }

    @Test
    fun `a flip shows one face at a time and never its back`() {
        for (direction in listOf(EffectDirection8.RightToLeft, EffectDirection8.LeftToRight, EffectDirection8.BottomToTop, EffectDirection8.TopToBottom)) {
            val t = SlideTransitionV2.Flip(direction, linear)
            for (p in samples) {
                val c = composeSlideTransition(t, p, size)
                assertTrue(!(c.slideA.visible && c.slideB.visible), "$direction p=$p shows both faces")
                for (layer in listOf(c.slideA, c.slideB).filter { it.visible }.map { it.layer }) {
                    assertTrue(abs(layer.rotationX) <= 90f && abs(layer.rotationY) <= 90f, "$direction p=$p shows a back: $layer")
                }
            }
            assertTrue(composeSlideTransition(t, 1f, size).slideB.layer.isIdentity)
            assertTrue(composeSlideTransition(t, 0f, size).slideA.layer.isIdentity)
        }
        val quarter = composeSlideTransition(SlideTransitionV2.Flip(EffectDirection8.RightToLeft, linear), 0.25f, size)
        assertEquals(-45f, quarter.slideA.layer.rotationY, 1e-3f)
        val vertical = composeSlideTransition(SlideTransitionV2.Flip(EffectDirection8.BottomToTop, linear), 0.75f, size)
        assertEquals(0f, vertical.slideB.layer.rotationY)
        assertEquals(45f, abs(vertical.slideB.layer.rotationX), 1e-3f)
    }

    @Test
    fun `cube faces pivot about the edge they share`() {
        val t = SlideTransitionV2.Cube(EffectDirection8.RightToLeft, linear)
        val c = composeSlideTransition(t, 0.25f, size)
        assertEquals(TransformOrigin(1f, 0.5f), c.slideA.layer.transformOrigin)
        assertEquals(TransformOrigin(0f, 0.5f), c.slideB.layer.transformOrigin)
        // A's right edge and B's left edge ride the push together.
        assertEquals(size.width + c.slideA.layer.translationX, c.slideB.layer.translationX, 1e-2f)
        assertEquals(-22.5f, c.slideA.layer.rotationY, 1e-3f)
        assertEquals(67.5f, c.slideB.layer.rotationY, 1e-3f)
        val up = composeSlideTransition(SlideTransitionV2.Cube(EffectDirection8.BottomToTop, linear), 0.5f, size)
        assertEquals(TransformOrigin(0.5f, 0f), up.slideA.layer.transformOrigin)
        assertEquals(size.height + up.slideA.layer.translationY, up.slideB.layer.translationY, 1e-2f)
        assertTrue(composeSlideTransition(t, 1f, size).slideB.layer.isIdentity)
    }

    @Test
    fun `3d transitions are pure in progress and dissolve under reduced motion`() {
        for (t in listOf(SlideTransitionV2.Flip(), SlideTransitionV2.Cube(EffectDirection8.TopToBottom))) {
            val forward = samples.map { composeSlideTransition(t, it, size) }
            val backward = samples.reversed().map { composeSlideTransition(t, it, size) }.reversed()
            assertEquals(forward, backward)
            val reduced = composeSlideTransition(t, 0.5f, size, reducedMotion = true)
            assertEquals(0f, reduced.slideB.layer.rotationX + reduced.slideB.layer.rotationY)
            assertTrue(reduced.slideB.layer.alpha in 0.01f..0.99f)
        }
    }

    @Test
    fun `the deck format maps flip and cube directions`() {
        val resolver = DocumentColorResolver(themeSpec = null, baseTheme = resolveDeckTheme(DeckDocument(id = "3d", slides = emptyList()), null))
        val flip = assertIs<SlideTransitionV2.Flip>(TransitionSpec(type = TransitionType.Flip, direction = "up").toSlideTransitionV2(resolver))
        assertEquals(EffectDirection8.BottomToTop, flip.direction)
        val cube = assertIs<SlideTransitionV2.Cube>(TransitionSpec(type = TransitionType.Cube).toSlideTransitionV2(resolver))
        assertEquals(EffectDirection8.RightToLeft, cube.direction)
        assertFalse(cube.stacksOutgoingAboveIncoming())
    }
}
