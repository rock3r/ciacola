package dev.sebastiano.ciacola.effects.v2

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.TransformOrigin
import dev.bnorm.storyboard.easel.export.OffscreenSceneThread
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
        // Going up, A leaves by its top and B arrives from below: they share A's bottom and B's top.
        val up = composeSlideTransition(SlideTransitionV2.Cube(EffectDirection8.BottomToTop, linear), 0.5f, size)
        assertEquals(TransformOrigin(0.5f, 1f), up.slideA.layer.transformOrigin)
        assertEquals(TransformOrigin(0.5f, 0f), up.slideB.layer.transformOrigin)
        assertEquals(size.height + up.slideA.layer.translationY, up.slideB.layer.translationY, 1e-2f)
        val down = composeSlideTransition(SlideTransitionV2.Cube(EffectDirection8.TopToBottom, linear), 0.5f, size)
        assertEquals(TransformOrigin(0.5f, 0f), down.slideA.layer.transformOrigin)
        assertEquals(TransformOrigin(0.5f, 1f), down.slideB.layer.transformOrigin)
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

    /**
     * Renders both cube faces through [slideLayerTransform] (A red, B blue, on transparent) and
     * returns the colour class along the centre line in the direction of travel: 'A', 'B' or '.'.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun cubeLine(direction: EffectDirection8, p: Float): String = OffscreenSceneThread.invokeAndWait {
        val w = 320
        val h = 200
        val comp = composeSlideTransition(SlideTransitionV2.Cube(direction, linear), p, Size(w.toFloat(), h.toFloat()))
        val scene = ImageComposeScene(width = w, height = h, density = Density(1f)) {
            Box(Modifier.fillMaxSize()) {
                for (slot in comp.drawOrder) {
                    val face = if (slot == SlideSlot.OutgoingA) comp.slideA else comp.slideB
                    if (!face.visible) continue
                    Box(
                        Modifier.fillMaxSize().zIndex(face.zIndex).slideLayerTransform(face.layer)
                            .background(if (slot == SlideSlot.OutgoingA) Color.Red else Color.Blue),
                    )
                }
            }
        }
        try {
            scene.render(0L)
            val pixels = scene.render(16_000_000L).toComposeImageBitmap().toPixelMap()
            val vertical = direction == EffectDirection8.BottomToTop || direction == EffectDirection8.TopToBottom
            val n = if (vertical) h else w
            buildString {
                for (i in 0 until n) {
                    val c = if (vertical) pixels[w / 2, i] else pixels[i, h / 2]
                    append(
                        when {
                            c.alpha < 0.5f -> '.'
                            c.red > c.blue -> 'A'
                            else -> 'B'
                        },
                    )
                }
            }
        } finally {
            scene.close()
        }
    }

    @Test
    fun `cube faces stay joined along their shared edge in every direction`() {
        for (direction in listOf(EffectDirection8.RightToLeft, EffectDirection8.LeftToRight, EffectDirection8.BottomToTop, EffectDirection8.TopToBottom)) {
            for (p in listOf(0.25f, 0.5f, 0.75f)) {
                val line = cubeLine(direction, p)
                val a = line.indexOf('A')..line.lastIndexOf('A')
                val b = line.indexOf('B')..line.lastIndexOf('B')
                assertTrue(!a.isEmpty() && !b.isEmpty(), "$direction p=$p shows both faces: $line")
                // Whichever face leads, the gap between the two runs is at most an anti-aliased pixel.
                val gap = if (a.last < b.first) b.first - a.last - 1 else a.first - b.last - 1
                assertTrue(gap <= 1, "$direction p=$p leaves a ${gap}px gap between the faces: $line")
            }
        }
    }

    // Offscreen scenes run on the AWT event thread, where Compose runs its layout-rect callbacks.
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `cube faces turn away from the viewer, so their far edges are narrower`(): Unit = OffscreenSceneThread.invokeAndWait {
        val w = 320
        val h = 200
        for (d in listOf(EffectDirection8.RightToLeft, EffectDirection8.LeftToRight, EffectDirection8.BottomToTop, EffectDirection8.TopToBottom)) {
            val comp = composeSlideTransition(SlideTransitionV2.Cube(d, linear), 0.5f, Size(w.toFloat(), h.toFloat()))
            val scene = ImageComposeScene(width = w, height = h, density = Density(1f)) {
                Box(Modifier.fillMaxSize()) {
                    for (slot in comp.drawOrder) {
                        val face = if (slot == SlideSlot.OutgoingA) comp.slideA else comp.slideB
                        if (!face.visible) continue
                        Box(Modifier.fillMaxSize().zIndex(face.zIndex).slideLayerTransform(face.layer).background(Color.Red))
                    }
                }
            }
            val px = try {
                scene.render(16_000_000L).toComposeImageBitmap().toPixelMap()
            } finally {
                scene.close()
            }
            val vertical = d == EffectDirection8.BottomToTop || d == EffectDirection8.TopToBottom
            // Coverage across the face at a line along the travel axis: near the shared edge in the
            // middle of the stage, and near the stage's two outer edges where the faces recede.
            fun across(i: Int) = if (vertical) (0 until w).count { px[it, i].alpha > 0.5f } else (0 until h).count { px[i, it].alpha > 0.5f }
            val n = if (vertical) h else w
            val shared = across(n / 2 - 5)
            for (far in listOf(across(5), across(n - 6))) {
                assertTrue(far < shared - 10, "$d: a far edge ($far px) should be narrower than the shared edge ($shared px)")
            }
        }
    }
}
