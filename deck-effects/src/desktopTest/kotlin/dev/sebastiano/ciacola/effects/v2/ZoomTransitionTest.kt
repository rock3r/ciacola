package dev.sebastiano.ciacola.effects.v2

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.document.render.withoutUnusableZoom
import dev.sebastiano.ciacola.document.render.zoomContentRect
import dev.sebastiano.ciacola.document.render.toSlideTransitionV2
import dev.sebastiano.ciacola.document.render.zoomContentRectOnStage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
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
    fun `zoom is pure in progress and dissolves under reduced motion`() {
        val t = SlideTransitionV2.Zoom(rect = rect)
        val ps = (0..20).map { it / 20f }
        assertEquals(ps.map { composeSlideTransition(t, it, stage) }, ps.reversed().map { composeSlideTransition(t, it, stage) }.reversed())
        val reduced = composeSlideTransition(t, 0.5f, stage, reducedMotion = true)
        assertEquals(1f, reduced.slideA.layer.scaleX)
    }

    @Test
    fun `zoom without a rect flies through the middle of the stage`() {
        val empty = SlideTransitionV2.Zoom(rect = Rect.Zero)
        val mid = composeSlideTransition(empty, 0.5f, stage)
        // The outgoing slide grows around the centre, so it is a zoom and not a dissolve.
        assertTrue(mid.slideA.layer.scaleX > 1.5f, "${mid.slideA.layer}")
        assertEquals(mid.slideA.layer.scaleX, mid.slideA.layer.scaleY, 0.001f)
        val centred = SlideTransitionV2.Zoom(
            rect = Rect(stage.width * 0.4f, stage.height * 0.4f, stage.width * 0.6f, stage.height * 0.6f),
        )
        for (p in listOf(0.1f, 0.5f, 0.9f)) {
            assertEquals(composeSlideTransition(centred, p, stage), composeSlideTransition(empty, p, stage), "at $p")
        }
        assertTrue(composeSlideTransition(empty, 1f, stage).slideB.layer.isIdentity)
    }

    @Test
    fun `a zoom transition without via zooms, and an unresolved via dissolves`() {
        val doc = dev.sebastiano.ciacola.document.DeckDocument(id = "zoom", slides = emptyList())
        val colors = dev.sebastiano.ciacola.document.render.DocumentColorResolver(
            themeSpec = null,
            baseTheme = dev.sebastiano.ciacola.document.render.resolveDeckTheme(doc, null),
        )
        val plain = dev.sebastiano.ciacola.document.TransitionSpec(type = dev.sebastiano.ciacola.document.TransitionType.Zoom)
        assertIs<SlideTransitionV2.Zoom>(plain.toSlideTransitionV2(colors))
        assertIs<SlideTransitionV2.Dissolve>(plain.copy(via = "missing").toSlideTransitionV2(colors))
        // A named thumbnail with an empty frame cannot be flown through either: it dissolves too.
        val flat = Rect(100f, 100f, 100f, 300f)
        assertIs<SlideTransitionV2.Dissolve>(plain.copy(via = "flat").toSlideTransitionV2(colors, zoomRect = flat))
        assertIs<SlideTransitionV2.Zoom>(plain.copy(via = "ok").toSlideTransitionV2(colors, zoomRect = Rect(0f, 0f, 480f, 270f)))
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

    @Test
    fun `a non-uniformly stretched thumbnail keeps the section on it through the flight`() {
        // 480 x 270 scaled X 2, Y 1: the thumbnail shows the section stretched to 960 x 270.
        val wide = Rect(160f, 300f, 160f + 960f, 300f + 270f)
        val t = SlideTransitionV2.Zoom(rect = wide, curve = linear)
        for (p in listOf(0.001f, 0.25f, 0.5f, 0.75f)) {
            val c = composeSlideTransition(t, p, stage)
            val hubTopLeft = map(c.slideA.layer, wide.left, wide.top)
            val hubBottomRight = map(c.slideA.layer, wide.right, wide.bottom)
            // The section covers exactly the rect the hub's thumbnail occupies, on both axes.
            assertEquals(hubTopLeft.first, map(c.slideB.layer, 0f, 0f).first, 0.01f, "left at $p")
            assertEquals(hubTopLeft.second, map(c.slideB.layer, 0f, 0f).second, 0.01f, "top at $p")
            assertEquals(hubBottomRight.first, map(c.slideB.layer, stage.width, stage.height).first, 0.01f, "right at $p")
            assertEquals(hubBottomRight.second, map(c.slideB.layer, stage.width, stage.height).second, 0.01f, "bottom at $p")
        }
        // At the start the section sits on the stretched thumbnail itself.
        val start = composeSlideTransition(t, 0.001f, stage).slideB.layer
        assertEquals(270f, stage.height * start.scaleY, 1f)
        assertEquals(960f, stage.width * start.scaleX, 2f)
    }

    @Test
    fun `a nested via node gives no flight rect`() {
        val inner = dev.sebastiano.ciacola.document.NodeSpec(
            id = "toT",
            frame = dev.sebastiano.ciacola.document.FrameSpec(10.0, 10.0, 480.0, 270.0),
            zoom = dev.sebastiano.ciacola.document.ZoomPayload(target = "t"),
        )
        val hub = dev.sebastiano.ciacola.document.SlideSpec(
            id = "hub",
            nodes = listOf(
                dev.sebastiano.ciacola.document.NodeSpec(
                    id = "group",
                    frame = dev.sebastiano.ciacola.document.FrameSpec(800.0, 400.0, 600.0, 400.0),
                    stack = dev.sebastiano.ciacola.document.ContainerPayload(children = listOf(inner)),
                ),
            ),
        )
        val zoom = dev.sebastiano.ciacola.document.TransitionSpec(type = dev.sebastiano.ciacola.document.TransitionType.Zoom, via = "toT")
        assertNull(dev.sebastiano.ciacola.document.render.zoomTransitionRect(zoom, hub, dev.sebastiano.ciacola.document.SlideSpec(id = "t"), stage))
    }

    @Test
    fun `a via node that has exited by the shown beat gives no flight rect`() {
        val node = dev.sebastiano.ciacola.document.NodeSpec(
            id = "toT",
            frame = dev.sebastiano.ciacola.document.FrameSpec(100.0, 100.0, 480.0, 270.0),
            zoom = dev.sebastiano.ciacola.document.ZoomPayload(target = "t"),
            builds = listOf(dev.sebastiano.ciacola.document.Build.Exit(beat = 1, effect = "dissolve")),
        )
        val hub = dev.sebastiano.ciacola.document.SlideSpec(
            id = "hub",
            beats = listOf(dev.sebastiano.ciacola.document.BeatSpec(), dev.sebastiano.ciacola.document.BeatSpec()),
            nodes = listOf(node),
        )
        val zoom = dev.sebastiano.ciacola.document.TransitionSpec(type = dev.sebastiano.ciacola.document.TransitionType.Zoom, via = "toT")
        val t = dev.sebastiano.ciacola.document.SlideSpec(id = "t")
        assertNull(dev.sebastiano.ciacola.document.render.zoomTransitionRect(zoom, hub, t, stage), "gone at the hub's last beat")
        // Zooming back out into the hub, it is still there on the first beat.
        assertNotNull(dev.sebastiano.ciacola.document.render.zoomTransitionRect(zoom.copy(direction = "out"), t, hub, stage))
    }

    @Test
    fun `zooming out to a hub whose via node enters with a build dissolves`() {
        val node = dev.sebastiano.ciacola.document.NodeSpec(
            id = "toT",
            frame = dev.sebastiano.ciacola.document.FrameSpec(100.0, 100.0, 480.0, 270.0),
            zoom = dev.sebastiano.ciacola.document.ZoomPayload(target = "t"),
            builds = listOf(dev.sebastiano.ciacola.document.Build.Enter(beat = 0, effect = "dissolve")),
        )
        val hub = dev.sebastiano.ciacola.document.SlideSpec(id = "hub", nodes = listOf(node))
        val t = dev.sebastiano.ciacola.document.SlideSpec(id = "t")
        val out = dev.sebastiano.ciacola.document.TransitionSpec(type = dev.sebastiano.ciacola.document.TransitionType.Zoom, direction = "out", via = "toT")
        // The hub is still arriving, where the node has not entered.
        assertNull(dev.sebastiano.ciacola.document.render.zoomTransitionRect(out, t, hub, stage))
        // Zooming in from the same hub, it has long entered.
        assertNotNull(dev.sebastiano.ciacola.document.render.zoomTransitionRect(out.copy(direction = null), hub, t, stage))
    }

    @Test
    fun `a zoom out that dissolves shows the slide that arrives on top`() {
        val via = NodeSpec(id = "toT", frame = FrameSpec(100.0, 100.0, 480.0, 270.0), zoom = ZoomPayload(target = "t"))
        val section = SlideSpec(id = "t")
        val clock = DeckClock(DocSegment.Cross("t", "hub"), 0.5f, 300f)
        val out = TransitionSpec(type = TransitionType.Zoom, direction = "out", via = "toT")
        fun hubIsOnTop(node: NodeSpec): Boolean {
            val hub = SlideSpec(id = "hub", nodes = listOf(node))
            val document = DeckDocument(format = 1, id = "zoom", title = "Zoom", slides = listOf(hub, section))
            fun z(index: Int, id: String) =
                CrossSlideGeometry.sceneZIndex(index, id, clock) { out.withoutUnusableZoom(section, clock, document) }
            return z(0, "hub") > z(1, "t")
        }
        assertTrue(hubIsOnTop(via.copy(rotation = 15.0)), "a rotated via node")
        assertTrue(hubIsOnTop(via.copy(id = "other")), "a missing via node")
        assertFalse(hubIsOnTop(via), "a real zoom out keeps the section on top")
    }
}
