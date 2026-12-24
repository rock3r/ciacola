package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/** A glass lens that reaches past its loupe's frame fades whole, instead of being cut at the frame. */
class LoupeFadeClipTest {

    /**
     * A loupe at stage x 300..500 with its target at the right edge. The flat red lens covers
     * x 440..540, so its right part is outside the frame.
     */
    private fun loupe(opacity: Double = 1.0, frame: FrameSpec = FrameSpec(300.0, 150.0, 200.0, 200.0)) = NodeSpec(
        id = "lens",
        frame = frame,
        opacity = opacity,
        loupe = LoupePayload(
            mode = LoupeModes.GLASS,
            target = "target",
            zoom = 2.0,
            size = 100.0,
            thickness = 0.0,
            lensFill = Fill.Solid("#FF0000"),
            children = listOf(
                NodeSpec(
                    id = "target",
                    frame = FrameSpec(180.0, 90.0, 20.0, 20.0),
                    shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
                ),
            ),
        ),
    )

    private fun slide(id: String, vararg nodes: NodeSpec) =
        SlideSpec(id = id, background = Fill.Solid("#000000"), nodes = nodes.toList())

    private fun doc(vararg slides: SlideSpec) =
        DeckDocument(id = "loupe-fade-clip", stage = compactStage(1000, 500), slides = slides.toList())

    private fun assertLensFadesWhole(frame: RenderedFrame, label: String) {
        val inside = frame.pixelRgba(455, 250)[0]
        val outside = frame.pixelRgba(525, 250)[0]
        assertTrue(inside in 11..234, "$label: the lens is mid-fade (red $inside)")
        assertTrue(abs(outside - inside) <= 8, "$label: the lens outside the frame fades like the rest ($outside vs $inside)")
    }

    @Test
    fun `a translucent glass loupe keeps its lens outside the frame`() {
        DocumentStageHarness(doc(slide("a", loupe(opacity = 0.5)))).use { h ->
            assertLensFadesWhole(h.settle(6), "loupe opacity")
        }
    }

    @Test
    fun `a translucent container keeps the lens of a glass loupe inside it`() {
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(300.0, 150.0, 200.0, 200.0),
            opacity = 0.5,
            stack = ContainerPayload(children = listOf(loupe(frame = FrameSpec(0.0, 0.0, 200.0, 200.0)))),
        )
        DocumentStageHarness(doc(slide("a", group))).use { h ->
            assertLensFadesWhole(h.settle(6), "container opacity")
        }
    }

    @Test
    fun `a translucent glass loupe keeps its lens while its container leaves with a magic move`() {
        // The container is large enough for the whole lens, so only the loupe's own fade could cut it.
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(100.0, 50.0, 800.0, 400.0),
            stack = ContainerPayload(children = listOf(loupe(opacity = 0.8, frame = FrameSpec(200.0, 100.0, 200.0, 200.0)))),
        )
        assertFadesWholeInMove(group, null, "leaving container")
    }

    private val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear)

    private fun assertFadesWholeInMove(from: NodeSpec, to: NodeSpec?, label: String) {
        val next = if (to == null) slide("b") else slide("b", to)
        DocumentStageHarness(doc(slide("a", from).copy(transition = move), next)).use { h ->
            h.settle(6)
            assertLensFadesWhole(h.seekSegment(h.crossFromStateIndex(0), 0.25f), label)
        }
    }

    @Test
    fun `a glass loupe that is only on the outgoing slide keeps its lens during a magic move`() {
        assertFadesWholeInMove(loupe(), null, "leaving loupe")
    }

    @Test
    fun `a translucent glass loupe on both slides keeps its lens during a magic move`() {
        assertFadesWholeInMove(loupe(opacity = 0.5), loupe(opacity = 0.5), "travelling loupe")
    }

    @Test
    fun `a translucent glass loupe is as strong during a magic move as on its slides`() {
        fun group(child: NodeSpec) =
            NodeSpec(id = "group", frame = FrameSpec(0.0, 0.0, 1000.0, 500.0), stack = ContainerPayload(children = listOf(child)))
        for ((label, node) in listOf("on the slide" to loupe(opacity = 0.5), "in a container" to group(loupe(opacity = 0.5)))) {
            DocumentStageHarness(doc(slide("a", node).copy(transition = move), slide("b", node))).use { h ->
                val still = h.settle(6).pixelRgba(455, 250)[0]
                val moving = h.seekSegment(h.crossFromStateIndex(0), 0.5f).pixelRgba(455, 250)[0]
                assertTrue(abs(moving - still) <= 8, "$label: red $moving in the move, $still at rest")
            }
        }
    }

    @Test
    fun `a glass loupe that leaves a travelling container keeps its lens during a magic move`() {
        fun group(vararg children: NodeSpec) = NodeSpec(
            id = "group",
            frame = FrameSpec(100.0, 50.0, 800.0, 400.0),
            stack = ContainerPayload(children = children.toList()),
        )
        assertFadesWholeInMove(group(loupe(frame = FrameSpec(200.0, 100.0, 200.0, 200.0))), group(), "leaving child")
    }
}
