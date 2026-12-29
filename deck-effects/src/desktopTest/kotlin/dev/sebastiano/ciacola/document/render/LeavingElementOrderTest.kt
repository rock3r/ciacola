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

/** In a Magic Move, an element that leaves keeps its place in the order when others go into or out of a group. */
class LeavingElementOrderTest {

    private fun box(id: String, x: Double, y: Double, size: Double, color: String) = NodeSpec(
        id = id,
        frame = FrameSpec(x, y, size, size),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
    )

    /** The start of the Magic Move from a slide with [from] to a slide with [to]. */
    private fun nearTheStart(from: List<NodeSpec>, to: List<NodeSpec>): RenderedFrame {
        val black = Fill.Solid("#000000")
        val transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear)
        val doc = DeckDocument(
            id = "leaving-element",
            stage = compactStage(400, 240),
            slides = listOf(
                SlideSpec(id = "a", background = black, transition = transition, nodes = from),
                SlideSpec(id = "b", background = black, nodes = to),
            ),
        )
        return DocumentStageHarness(doc).use { h ->
            h.settle(4)
            h.seekSegment(h.crossFromStateIndex(0), 0.1f)
        }
    }

    private val photo = box("photo", 40.0, 40.0, 80.0, "#FF0000")
    private val label = box("label", 80.0, 80.0, 80.0, "#00FF00")
    private val title = box("title", 120.0, 120.0, 80.0, "#0000FF")

    /** A group at 20, 20 that holds the photo at its place on the slide. */
    private val group = NodeSpec(
        id = "group",
        frame = FrameSpec(20.0, 20.0, 120.0, 120.0),
        stack = ContainerPayload(children = listOf(box("photo", 20.0, 20.0, 80.0, "#FF0000"))),
    )

    @Test
    fun `a leaving element stays below what covered it when the element under it goes into a group`() {
        val frame = nearTheStart(from = listOf(photo, label, title), to = listOf(group, title))
        assertColorNear(frame.pixelColor(140, 140), 0, 0, 255, 4, "the title is above the label")
        val overPhoto = frame.pixelRgba(100, 100)
        assertTrue(overPhoto[1] > 200 && overPhoto[0] < 60, "the label is above the photo (${overPhoto.toList()})")
    }

    @Test
    fun `a leaving element stays above a title that the next slide draws over the new group`() {
        val frame = nearTheStart(from = listOf(title, photo, label), to = listOf(group, title))
        val overTitle = frame.pixelRgba(140, 140)
        assertTrue(overTitle[1] > 200 && overTitle[2] < 60, "the label is above the title (${overTitle.toList()})")
    }

    @Test
    fun `two leaving elements keep their order when the elements under them change places in a new group`() {
        val card = box("card", 60.0, 60.0, 60.0, "#FFFFFF")
        val upperLabel = box("upper", 100.0, 100.0, 80.0, "#0000FF")
        val cardThenPhoto = group.copy(
            stack = ContainerPayload(
                children = listOf(box("card", 40.0, 40.0, 60.0, "#FFFFFF"), box("photo", 20.0, 20.0, 80.0, "#FF0000")),
            ),
        )
        val frame = nearTheStart(from = listOf(photo, label, card, upperLabel), to = listOf(cardThenPhoto))
        val overBoth = frame.pixelRgba(130, 130)
        assertTrue(overBoth[2] > 200 && overBoth[1] < 60, "the upper label is above the lower one (${overBoth.toList()})")
    }

    @Test
    fun `a leaving element stays above an element that comes out of a leaving card`() {
        val card = group.copy(id = "card", stack = group.stack!!.copy(surface = SurfaceSpec(fill = Fill.Solid("#0000FF"))))
        val frame = nearTheStart(from = listOf(card, label), to = listOf(photo))
        val overPhoto = frame.pixelRgba(100, 100)
        assertTrue(overPhoto[1] > 200 && overPhoto[0] < 60, "the label is above the photo (${overPhoto.toList()})")
        assertColorNear(frame.pixelColor(60, 60), 255, 0, 0, 4, "the photo is above its card")
    }
}
