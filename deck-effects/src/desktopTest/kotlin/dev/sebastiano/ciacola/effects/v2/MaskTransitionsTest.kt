package dev.sebastiano.ciacola.effects.v2

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asSkiaPath
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.WipeShape
import dev.sebastiano.ciacola.document.render.DocumentColorResolver
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.document.render.toSlideTransitionV2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `split` and the `wipe` mask shapes: mask geometry, composition and mapping from the deck format. */
class MaskTransitionsTest {

    private val size = Size(1920f, 1080f)

    private fun inside(clip: EffectClip.Mask, x: Float, y: Float): Boolean =
        LayerEffects.buildMaskClipPath(size, clip).asSkiaPath().contains(x, y)

    private fun mask(shape: MaskShape, f: Float, vararg extra: Pair<String, Any>): EffectClip.Mask {
        val m = extra.toMap()
        return EffectClip.Mask(
            shape = shape,
            fraction = f,
            vertical = m["vertical"] as? Boolean ?: true,
            reverse = m["reverse"] as? Boolean ?: false,
            count = m["count"] as? Int ?: 8,
            keepInside = m["keepInside"] as? Boolean ?: true,
            center = m["center"] as? Offset ?: Offset(0.5f, 0.5f),
        )
    }

    @Test
    fun `shapes grow from the centre and cover everything at the end`() {
        for (shape in listOf(MaskShape.Circle, MaskShape.Diamond, MaskShape.Plus)) {
            assertFalse(inside(mask(shape, 0f), 960f, 540f), "$shape at 0")
            assertTrue(inside(mask(shape, 0.2f), 960f, 540f), "$shape centre")
            assertFalse(inside(mask(shape, 0.2f), 5f, 5f), "$shape corner early")
            for ((x, y) in listOf(1f to 1f, 1919f to 1f, 1f to 1079f, 1919f to 1079f)) {
                assertTrue(inside(mask(shape, 0.999f), x, y), "$shape corner $x,$y near the end")
            }
        }
        // A diamond reaches along the axes before the corners.
        val diamond = mask(MaskShape.Diamond, 0.5f)
        assertTrue(inside(diamond, 960f + 700f, 540f))
        assertFalse(inside(diamond, 960f + 600f, 540f + 500f))
        // The plus has arms but not the diagonals.
        val plus = mask(MaskShape.Plus, 0.4f)
        assertTrue(inside(plus, 960f + 700f, 540f))
        assertFalse(inside(plus, 960f + 500f, 540f + 400f))
        // An off-centre circle grows from its centre.
        val corner = mask(MaskShape.Circle, 0.1f, "center" to Offset(0f, 0f))
        assertTrue(inside(corner, 20f, 20f))
        assertFalse(inside(corner, 960f, 540f))
    }

    @Test
    fun `bars reveal every bar from its leading edge`() {
        val bars = mask(MaskShape.Bars, 0.5f, "count" to 4)
        // Four 480 px bars, each half revealed from its left edge.
        assertTrue(inside(bars, 10f, 540f))
        assertFalse(inside(bars, 300f, 540f))
        assertTrue(inside(bars, 490f, 540f))
        assertFalse(inside(bars, 780f, 540f))
        val reversed = mask(MaskShape.Bars, 0.5f, "count" to 4, "reverse" to true)
        assertFalse(inside(reversed, 10f, 540f))
        assertTrue(inside(reversed, 470f, 540f))
        val horizontal = mask(MaskShape.Bars, 0.5f, "count" to 4, "vertical" to false)
        assertTrue(inside(horizontal, 960f, 10f))
        assertFalse(inside(horizontal, 960f, 200f))
    }

    @Test
    fun `split opens from the seam or closes in to it`() {
        val out = composeSlideTransition(SlideTransitionV2.Split(vertical = true, outward = true, curve = CurveV2.Preset("linear")), 0.25f, size)
        val outMask = assertIs<EffectClip.Mask>(out.slideB.layer.clip)
        assertEquals(0.25f, outMask.fraction, 1e-4f)
        assertTrue(inside(outMask, 960f, 540f) && !inside(outMask, 100f, 540f))

        val inward = composeSlideTransition(SlideTransitionV2.Split(vertical = false, outward = false, curve = CurveV2.Preset("linear")), 0.25f, size)
        val inMask = assertIs<EffectClip.Mask>(inward.slideB.layer.clip)
        assertFalse(inMask.keepInside)
        // B arrives at the top and bottom edges first; the middle still shows A.
        assertTrue(inside(inMask, 960f, 20f))
        assertFalse(inside(inMask, 960f, 540f))

        for (p in listOf(0f, 1f)) {
            val ends = composeSlideTransition(SlideTransitionV2.Split(), p, size)
            assertEquals(EffectClip.None, ends.slideB.layer.clip)
        }
    }

    @Test
    fun `reduced motion turns the new transitions into a dissolve`() {
        for (t in listOf(SlideTransitionV2.Split(), SlideTransitionV2.Wipe(shape = MaskShape.Diamond))) {
            val c = composeSlideTransition(t, 0.5f, size, reducedMotion = true)
            assertEquals(EffectClip.None, c.slideB.layer.clip)
            assertTrue(c.slideB.layer.alpha in 0.01f..0.99f)
        }
    }

    /** The inspector shows `Out` for each of these. */
    @Test
    fun `every spelling of a closing iris closes`() {
        val doc = dev.sebastiano.ciacola.document.DeckDocument(id = "masks", slides = emptyList())
        val resolver = DocumentColorResolver(themeSpec = null, baseTheme = resolveDeckTheme(doc, null))
        for (direction in listOf("out", "toCenter", "to-center", "to_center", "To Center")) {
            val spec = TransitionSpec(type = TransitionType.Iris, direction = direction)
            assertEquals(IrisDirection.Out, assertIs<SlideTransitionV2.Iris>(spec.toSlideTransitionV2(resolver)).direction, direction)
        }
    }

    @Test
    fun `the deck format maps onto the compositor`() {
        val doc = dev.sebastiano.ciacola.document.DeckDocument(id = "masks", slides = emptyList())
        val resolver = DocumentColorResolver(themeSpec = null, baseTheme = resolveDeckTheme(doc, null))
        val split = assertIs<SlideTransitionV2.Split>(TransitionSpec(type = TransitionType.Split, direction = "horizontalIn").toSlideTransitionV2(resolver))
        assertFalse(split.vertical)
        assertFalse(split.outward)
        val defaults = assertIs<SlideTransitionV2.Split>(TransitionSpec(type = TransitionType.Split).toSlideTransitionV2(resolver))
        assertTrue(defaults.vertical && defaults.outward)

        val bars = assertIs<SlideTransitionV2.Wipe>(
            TransitionSpec(type = TransitionType.Wipe, shape = WipeShape.Bars, count = 99, direction = "up").toSlideTransitionV2(resolver),
        )
        assertEquals(MaskShape.Bars, bars.shape)
        assertEquals(40, bars.count)
        val barsClip = assertIs<EffectClip.Mask>(composeSlideTransition(bars, 0.5f, size).slideB.layer.clip)
        assertFalse(barsClip.vertical)

        val circle = assertIs<SlideTransitionV2.Wipe>(
            TransitionSpec(type = TransitionType.Wipe, shape = WipeShape.Circle, center = Vec2(0.2, 0.8)).toSlideTransitionV2(resolver),
        )
        assertEquals(Offset(0.2f, 0.8f), circle.center)
        val edge = assertIs<SlideTransitionV2.Wipe>(TransitionSpec(type = TransitionType.Wipe, shape = WipeShape.Edge).toSlideTransitionV2(resolver))
        assertNull(edge.shape)
        assertIs<EffectClip.Wipe>(composeSlideTransition(edge, 0.5f, size).slideB.layer.clip)
    }
}
