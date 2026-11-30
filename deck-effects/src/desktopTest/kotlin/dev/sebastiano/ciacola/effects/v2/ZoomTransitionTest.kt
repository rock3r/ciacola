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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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

    @Test
    fun `the zoom rect follows the via node as the hub is shown`() {
        val node = dev.sebastiano.ciacola.document.NodeSpec(
            id = "toT",
            frame = dev.sebastiano.ciacola.document.FrameSpec(100.0, 100.0, 480.0, 270.0),
            zoom = dev.sebastiano.ciacola.document.ZoomPayload(target = "t"),
            builds = listOf(
                dev.sebastiano.ciacola.document.Build.Change(
                    beat = 1,
                    set = kotlinx.serialization.json.buildJsonObject {
                        put("frame", kotlinx.serialization.json.buildJsonObject { put("x", kotlinx.serialization.json.JsonPrimitive(900)) })
                    },
                ),
            ),
        )
        val hub = dev.sebastiano.ciacola.document.SlideSpec(
            id = "hub",
            beats = listOf(dev.sebastiano.ciacola.document.BeatSpec(), dev.sebastiano.ciacola.document.BeatSpec()),
            nodes = listOf(node),
        )
        val t = dev.sebastiano.ciacola.document.SlideSpec(id = "t")
        val stage = Size(1920f, 1080f)
        // Zooming in, the hub leaves at its last beat, where the change has moved the node.
        val zIn = dev.sebastiano.ciacola.document.TransitionSpec(type = dev.sebastiano.ciacola.document.TransitionType.Zoom, via = "toT")
        assertEquals(900f, assertNotNull(dev.sebastiano.ciacola.document.render.zoomTransitionRect(zIn, hub, t, stage)).left, 1e-3f)
        // Zooming out into the hub, it arrives at its first beat, before the change.
        val zOut = zIn.copy(direction = "out")
        assertEquals(100f, assertNotNull(dev.sebastiano.ciacola.document.render.zoomTransitionRect(zOut, t, hub, stage)).left, 1e-3f)
    }

    @Test
    fun `the zoom rect follows the node's offset and scale, and gives up on rotation`() {
        fun node(offset: dev.sebastiano.ciacola.document.Vec2? = null, scale: Double? = null, rotation: Double = 0.0) =
            dev.sebastiano.ciacola.document.NodeSpec(
                id = "toT",
                frame = dev.sebastiano.ciacola.document.FrameSpec(100.0, 100.0, 480.0, 270.0),
                offset = offset,
                scale = scale?.let { dev.sebastiano.ciacola.document.ScaleValue.Uniform(it) },
                rotation = rotation,
                zoom = dev.sebastiano.ciacola.document.ZoomPayload(target = "t"),
            )
        val stage = Size(1920f, 1080f)
        val moved = assertNotNull(dev.sebastiano.ciacola.document.render.zoomContentRectShown(node(offset = dev.sebastiano.ciacola.document.Vec2(100.0, -20.0)), stage))
        assertEquals(200f, moved.left, 1e-3f)
        assertEquals(80f, moved.top, 1e-3f)
        // Scaled about its centre (340, 235) by 2: 960 x 540, centred there.
        val scaled = assertNotNull(dev.sebastiano.ciacola.document.render.zoomContentRectShown(node(scale = 2.0), stage))
        assertEquals(960f, scaled.width, 1e-3f)
        assertEquals(340f - 480f, scaled.left, 1e-3f)
        assertEquals(235f - 270f, scaled.top, 1e-3f)
        assertNull(dev.sebastiano.ciacola.document.render.zoomContentRectShown(node(rotation = 15.0), stage))
        assertNull(dev.sebastiano.ciacola.document.render.zoomContentRectShown(node(scale = -1.0), stage))
    }
}
