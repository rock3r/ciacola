package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertTrue

/** In a Magic Move, an element that travels into a new group stays below what the group draws over it. */
class ArrivingGroupOrderTest {

    private fun box(id: String, x: Double, y: Double, size: Double, color: String) = NodeSpec(
        id = id,
        frame = FrameSpec(x, y, size, size),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
    )

    private val photo = box("photo", 40.0, 40.0, 80.0, "#FF0000")

    /** In the middle of the photo, on stage from 260, 100 to 300, 140. */
    private val caption = box("caption", 60.0, 60.0, 40.0, "#00FF00")

    /** A blue card at 200, 40 that holds [children]. */
    private fun card(vararg children: NodeSpec) = NodeSpec(
        id = "card",
        frame = FrameSpec(200.0, 40.0, 160.0, 160.0),
        stack = ContainerPayload(surface = SurfaceSpec(fill = Fill.Solid("#0000FF")), children = children.toList()),
    )

    /** The photo is directly on the first slide, with [others], already where the [card] of the next slide shows it. */
    private fun arriving(card: NodeSpec, progress: Float, vararg others: NodeSpec, enter: String? = null): RenderedFrame {
        val black = Fill.Solid("#000000")
        val transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear, unmatchedEnter = enter)
        val doc = DeckDocument(
            id = "arriving-group",
            stage = compactStage(400, 240),
            slides = listOf(
                SlideSpec(id = "a", background = black, transition = transition, nodes = listOf(photo.copy(frame = FrameSpec(240.0, 80.0, 80.0, 80.0))) + others),
                SlideSpec(id = "b", background = black, nodes = listOf(card)),
            ),
        )
        return DocumentStageHarness(doc).use { h ->
            h.settle(4)
            h.seekSegment(h.crossFromStateIndex(0), progress)
        }
    }

    @Test
    fun `a caption fades in above the photo that travels into its card`() {
        val frame = arriving(card(photo, caption), progress = 0.9f)
        val middle = frame.pixelRgba(280, 120)
        assertTrue(middle[1] > 150 && middle[0] < 100, "the caption is above the photo (${middle.toList()})")
        assertColorNear(frame.pixelColor(250, 90), 255, 0, 0, 4, "the card does not cover the photo")
    }

    @Test
    fun `a rounded card still cuts a caption in its corner`() {
        val corner = box("caption", 100.0, 100.0, 60.0, "#00FF00")
        val rounded = card(photo, corner).let { it.copy(stack = it.stack!!.copy(surface = it.stack!!.surface!!.copy(cornerRadius = 40.0))) }
        val frame = arriving(rounded, progress = 0.9f)
        val overPhoto = frame.pixelRgba(310, 150)
        assertTrue(overPhoto[1] > 150 && overPhoto[0] < 100, "the caption is above the photo (${overPhoto.toList()})")
        assertColorNear(frame.pixelColor(356, 196), 0, 0, 0, 4, "the corner of the card is empty")
    }

    @Test
    fun `a caption next to the photo fades as a part of the card`() {
        val corner = box("caption", 0.0, 0.0, 30.0, "#00FF00")
        val pixel = arriving(card(photo, corner), progress = 0.5f).pixelRgba(215, 55)
        assertTrue(pixel[1] in 20..235 && pixel[2] < 5, "the card does not shine through the caption (${pixel.toList()})")
    }

    @Test
    fun `content between two travelling elements stays between them`() {
        val second = box("second", 70.0, 70.0, 20.0, "#FFFFFF")
        val group = card(photo, caption, second)
        val frame = arriving(group, progress = 0.9f, second.copy(frame = FrameSpec(270.0, 110.0, 20.0, 20.0)))
        assertColorNear(frame.pixelColor(280, 120), 255, 255, 255, 4, "the second element is above the caption")
        val around = frame.pixelRgba(265, 105)
        assertTrue(around[1] > 150 && around[0] < 100, "the caption is above the photo (${around.toList()})")
    }

    @Test
    fun `what covers the caption moves up with it`() {
        // The label starts at the right edge of the photo, on the caption.
        val wide = caption.copy(frame = FrameSpec(100.0, 60.0, 50.0, 40.0))
        val label = box("label", 125.0, 70.0, 20.0, "#FFFFFF")
        val pixel = arriving(card(photo, wide, label), progress = 0.9f).pixelRgba(335, 120)
        assertTrue(pixel.take(3).all { it > 150 }, "the label is above the caption (${pixel.toList()})")
    }

    @Test
    fun `the caption zooms in with its card above the photo`() {
        val frame = arriving(card(photo, caption), progress = 0.9f, enter = "zoom")
        val middle = frame.pixelRgba(280, 120)
        assertTrue(middle[1] > 100 && middle[0] < 150, "the caption is above the photo (${middle.toList()})")
    }

    @Test
    fun `a panel over the photo keeps its caption above an element that travels into the panel`() {
        // The white panel covers the middle of the photo, from 250, 90 to 310, 150 on stage.
        val dot = box("dot", 10.0, 10.0, 40.0, "#FF00FF")
        // From 270 to 308, so it ends outside the dot, on the panel.
        val label = box("label", 20.0, 20.0, 20.0, "#00FF00").copy(frame = FrameSpec(20.0, 20.0, 38.0, 20.0))
        val panel = NodeSpec(
            id = "panel",
            frame = FrameSpec(50.0, 50.0, 60.0, 60.0),
            stack = ContainerPayload(surface = SurfaceSpec(fill = Fill.Solid("#FFFFFF")), children = listOf(dot, label)),
        )
        fun at(progress: Float) = arriving(card(photo, panel), progress, dot.copy(frame = FrameSpec(260.0, 100.0, 40.0, 40.0)))

        val frame = at(0.9f)
        val middle = frame.pixelRgba(280, 120)
        assertTrue(middle[1] > 150 && middle[0] < 100, "the caption is above the dot (${middle.toList()})")
        assertColorNear(frame.pixelColor(265, 105), 255, 0, 255, 4, "the panel does not cover the dot")
        // Half faded, a second copy of the panel or the caption would show as a stronger colour.
        val half = at(0.5f)
        assertColorNear(half.pixelColor(254, 94), 255, 128, 128, 6, "the panel draws one time over the photo")
        assertColorNear(half.pixelColor(304, 120), 128, 192, 64, 6, "the caption draws one time over the panel")
    }
}
