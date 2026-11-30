package dev.sebastiano.ciacola.effects.v2

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.render.DocumentColorResolver
import dev.sebastiano.ciacola.document.render.resolveDeckTheme
import dev.sebastiano.ciacola.document.render.toSlideTransitionV2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The `scale` (zoom) slide transition: composition, stacking, reduced motion and deck mapping. */
class ScaleTransitionTest {

    private val size = Size(1920f, 1080f)
    private val linear = CurveV2.Preset("linear")

    @Test
    fun `zooming in grows the incoming slide from its centre and lands at rest`() {
        val t = SlideTransitionV2.Scale(outward = false, center = Offset(0.25f, 0.75f), curve = linear)
        val mid = composeSlideTransition(t, 0.5f, size)
        assertEquals(0.6f, mid.slideB.layer.scaleX, 1e-4f)
        assertEquals(TransformOrigin(0.25f, 0.75f), mid.slideB.layer.transformOrigin)
        assertTrue(mid.slideB.layer.alpha in 0.5f..1f)
        assertFalse(mid.outgoingAboveIncoming)
        val end = composeSlideTransition(t, 1f, size)
        assertTrue(end.slideB.layer.isIdentity)
        assertEquals(0f, composeSlideTransition(t, 0f, size).slideB.layer.alpha)
    }

    @Test
    fun `zooming out shrinks the outgoing slide over the incoming one`() {
        val t = SlideTransitionV2.Scale(outward = true, curve = linear)
        val mid = composeSlideTransition(t, 0.5f, size)
        assertTrue(mid.outgoingAboveIncoming)
        assertEquals(0.6f, mid.slideA.layer.scaleX, 1e-4f)
        assertTrue(mid.slideB.layer.isIdentity)
        assertTrue(t.stacksOutgoingAboveIncoming())
        assertEquals(0f, composeSlideTransition(t, 1f, size).slideA.layer.alpha)
    }

    @Test
    fun `reduced motion dissolves instead of zooming`() {
        val c = composeSlideTransition(SlideTransitionV2.Scale(), 0.5f, size, reducedMotion = true)
        assertEquals(1f, c.slideB.layer.scaleX)
        assertTrue(c.slideB.layer.alpha in 0.01f..0.99f)
    }

    @Test
    fun `the deck format maps direction and centre`() {
        val resolver = DocumentColorResolver(themeSpec = null, baseTheme = resolveDeckTheme(DeckDocument(id = "scale", slides = emptyList()), null))
        val out = assertIs<SlideTransitionV2.Scale>(
            TransitionSpec(type = TransitionType.Scale, direction = "out", center = Vec2(0.1, 0.2)).toSlideTransitionV2(resolver),
        )
        assertTrue(out.outward)
        assertEquals(Offset(0.1f, 0.2f), out.center)
        assertFalse(assertIs<SlideTransitionV2.Scale>(TransitionSpec(type = TransitionType.Scale).toSlideTransitionV2(resolver)).outward)
    }
}
