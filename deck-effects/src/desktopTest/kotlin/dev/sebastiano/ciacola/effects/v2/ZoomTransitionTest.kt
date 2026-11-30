package dev.sebastiano.ciacola.effects.v2

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.document.render.zoomContentRect
import dev.sebastiano.ciacola.document.render.zoomContentRectOnStage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The zoom navigation transition: hub and section transforms, reversal and determinism. */
class ZoomTransitionTest {

    private val stage = Size(1920f, 1080f)
    private val rect = Rect(160f, 300f, 160f + 480f, 300f + 270f)
    private val linear = CurveV2.Preset("linear")

    /** Where [layer] puts the stage point ([x], [y]) with a top-left transform origin. */
    private fun map(layer: LayerState, x: Float, y: Float) = (x * layer.scaleX + layer.translationX) to (y * layer.scaleY + layer.translationY)

    @Test
    fun `the thumbnail rect grows to fill the stage on the way in`() {
        val t = SlideTransitionV2.Zoom(rect = rect, curve = linear)
        val mid = composeSlideTransition(t, 0.5f, stage)
        val hub = mid.slideA.layer
        val section = mid.slideB.layer
        // At the midpoint the thumbnail rect sits halfway between its frame and the stage.
        val (l, top) = map(hub, rect.left, rect.top)
        val (r, _) = map(hub, rect.right, rect.bottom)
        assertEquals(80f, l, 0.01f)
        assertEquals(150f, top, 0.01f)
        assertEquals(80f + (480f + 1920f) / 2f, r, 0.01f)
        // The section exactly covers that rect.
        assertEquals(l to top, map(section, 0f, 0f))
        assertEquals(r, map(section, stage.width, 0f).first, 0.01f)
        assertTrue(section.alpha == 1f)
        assertTrue(composeSlideTransition(t, 1f, stage).slideB.layer.isIdentity)
        val start = composeSlideTransition(t, 0f, stage)
        assertEquals(1f, start.slideA.layer.scaleX, 1e-4f)
        assertTrue(!start.outgoingAboveIncoming)
    }

    @Test
    fun `zooming out mirrors zooming in with the slides swapped`() {
        val inward = SlideTransitionV2.Zoom(rect = rect, outward = false, curve = linear)
        val outward = SlideTransitionV2.Zoom(rect = rect, outward = true, curve = linear)
        for (p in listOf(0.2f, 0.5f, 0.8f)) {
            val a = composeSlideTransition(inward, 1f - p, stage)
            val b = composeSlideTransition(outward, p, stage)
            assertEquals(a.slideA.layer, b.slideB.layer, "hub at $p")
            assertEquals(a.slideB.layer, b.slideA.layer, "section at $p")
        }
        assertTrue(composeSlideTransition(outward, 0.5f, stage).outgoingAboveIncoming)
        assertTrue(composeSlideTransition(outward, 1f, stage).slideB.layer.isIdentity)
    }

    @Test
    fun `zoom is pure in progress, dissolves under reduced motion and without a rect`() {
        val t = SlideTransitionV2.Zoom(rect = rect)
        val ps = (0..20).map { it / 20f }
        assertEquals(ps.map { composeSlideTransition(t, it, stage) }, ps.reversed().map { composeSlideTransition(t, it, stage) }.reversed())
        val reduced = composeSlideTransition(t, 0.5f, stage, reducedMotion = true)
        assertEquals(1f, reduced.slideA.layer.scaleX)
        val empty = composeSlideTransition(SlideTransitionV2.Zoom(rect = Rect.Zero), 0.5f, stage)
        assertEquals(1f, empty.slideA.layer.scaleX)
    }

    @Test
    fun `the thumbnail keeps the stage aspect inside its frame`() {
        val wide = zoomContentRect(Size(600f, 270f), stage)
        assertEquals(480f, wide.width, 0.01f)
        assertEquals(60f, wide.left, 0.01f)
        val node = NodeSpec(id = "z", frame = FrameSpec(100.0, 200.0, 480.0, 270.0), zoom = ZoomPayload(target = "t"))
        assertEquals(Rect(100f, 200f, 580f, 470f), zoomContentRectOnStage(node, stage))
    }
}
