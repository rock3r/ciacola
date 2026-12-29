package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertTrue

/** In a Magic Move, a group that leaves does not cover its own child, which travels to the next slide. */
class LeavingGroupOrderTest {

    private fun box(id: String, x: Double, y: Double, size: Double, color: String) = NodeSpec(
        id = id,
        frame = FrameSpec(x, y, size, size),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
    )

    /** A blue card at 200, 40 with the red photo in its middle. */
    private val card = NodeSpec(
        id = "card",
        frame = FrameSpec(200.0, 40.0, 160.0, 160.0),
        stack = ContainerPayload(surface = SurfaceSpec(fill = Fill.Solid("#0000FF")), children = listOf(box("photo", 40.0, 40.0, 80.0, "#FF0000"))),
    )

    /** On the next slide the photo is the first element, so it draws below the title. */
    private fun nearTheStart(title: NodeSpec, card: NodeSpec = this.card): RenderedFrame =
        nearTheStart(from = listOf(title, card), to = listOf(box("photo", 240.0, 80.0, 80.0, "#FF0000"), title))

    private fun nearTheStart(from: List<NodeSpec>, to: List<NodeSpec>): RenderedFrame {
        val black = Fill.Solid("#000000")
        val transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear)
        val doc = DeckDocument(
            id = "leaving-group",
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

    @Test
    fun `a leaving card does not cover its photo`() {
        val frame = nearTheStart(title = box("title", 20.0, 20.0, 60.0, "#00FF00"))
        assertColorNear(frame.pixelColor(280, 120), 255, 0, 0, 4, "the photo shows")
        assertTrue(frame.pixelRgba(210, 50)[2] > 200, "the card is still fading")
    }

    @Test
    fun `a leaving card still covers what it covered before`() {
        val frame = nearTheStart(title = box("title", 170.0, 20.0, 60.0, "#00FF00"))
        val corner = frame.pixelRgba(215, 60)
        assertTrue(corner[2] > 200 && corner[1] < 60, "the card is above the title (${corner.toList()})")
    }

    @Test
    fun `a leaving card still covers a stroke that reaches it`() {
        // The frame ends at 190, before the card. The stroke of 40 reaches 210, below the edge of the card.
        val title = box("title", 130.0, 20.0, 60.0, "#00FF00").let {
            it.copy(shape = it.shape!!.copy(stroke = StrokeSpec(color = "#00FF00", width = 40.0)))
        }
        val edge = nearTheStart(title).pixelRgba(205, 60)
        assertTrue(edge[2] > 200 && edge[1] < 60, "the card is above the stroke (${edge.toList()})")
    }

    @Test
    fun `a text away from the card does not hold it back`() {
        fun title(height: Double?) = NodeSpec(
            id = "title",
            frame = FrameSpec(20.0, 20.0, 100.0, height),
            text = TextPayload(RichTextValue.Plain("Title"), size = 24.0),
        )
        assertColorNear(nearTheStart(title(height = 40.0)).pixelColor(280, 120), 255, 0, 0, 4, "the photo shows")
        val unknownHeight = nearTheStart(title(height = null)).pixelRgba(280, 120)
        assertTrue(unknownHeight[2] > 200, "a text of unknown height keeps the card where it was")
    }

    /** A panel that ends at 190, before the card, with one green child. */
    private fun panelWith(child: NodeSpec) =
        NodeSpec(id = "title", frame = FrameSpec(130.0, 20.0, 60.0, 60.0), stack = ContainerPayload(children = listOf(child)))

    @Test
    fun `a leaving card still covers a thick path of a panel next to it`() {
        // The path runs along the right edge of the panel. Its stroke of 40 reaches 210, below the edge of the card.
        val path = NodeSpec(
            id = "path",
            frame = FrameSpec(0.0, 0.0, 60.0, 60.0),
            shape = ShapePayload(geometry = ShapeGeometry.Path("M 0 0 L 60 0 L 60 60"), stroke = StrokeSpec(color = "#00FF00", width = 40.0)),
        )
        val edge = nearTheStart(panelWith(path)).pixelRgba(205, 60)
        assertTrue(edge[2] > 200 && edge[1] < 60, "the card is above the path (${edge.toList()})")
    }

    @Test
    fun `a panel whose children stay inside does not hold the card back`() {
        val frame = nearTheStart(panelWith(box("dot", 10.0, 10.0, 30.0, "#00FF00")))
        assertColorNear(frame.pixelColor(280, 120), 255, 0, 0, 4, "the photo shows")
    }

    /** A green child of [w] x 40 that its container places. */
    private fun placedByContainer(id: String, w: Double) = box(id, 0.0, 0.0, 40.0, "#00FF00").copy(frame = FrameSpec(w = w, h = 40.0))

    @Test
    fun `a leaving card still covers children that are too large for a panel next to it`() {
        // Each panel is 60 wide and ends at 190. What is in it reaches 210, below the edge of the card.
        val wide = ContainerPayload(children = listOf(placedByContainer("wide", 100.0)))
        val two = ContainerPayload(children = listOf(placedByContainer("one", 50.0), placedByContainer("two", 50.0)))
        val panel = NodeSpec(id = "title", frame = FrameSpec(130.0, 20.0, 60.0, 60.0))
        val panels = listOf(
            "stack" to panel.copy(stack = wide),
            "stack, centred" to panel.copy(stack = ContainerPayload(children = wide.children.map { it.copy(align = "center") })),
            "column" to panel.copy(column = wide),
            "row" to panel.copy(row = two),
        )
        for ((name, title) in panels) {
            val edge = nearTheStart(title).pixelRgba(205, 50)
            assertTrue(edge[2] > 200 && edge[1] in 10..60, "$name: the card is above the child (${edge.toList()})")
        }
    }

    @Test
    fun `a leaving card still covers a child that has no room left in a row next to it`() {
        // The empty stack takes the 60 of the row, so the box of 50 has its middle on the edge of the row, at 190.
        val filler = NodeSpec(id = "filler", stack = ContainerPayload())
        val row = NodeSpec(
            id = "title",
            frame = FrameSpec(130.0, 20.0, 60.0, 60.0),
            row = ContainerPayload(children = listOf(filler, placedByContainer("one", 50.0))),
        )
        val edge = nearTheStart(row).pixelRgba(205, 50)
        assertTrue(edge[2] > 200 && edge[1] in 10..60, "the card is above the child (${edge.toList()})")
    }

    @Test
    fun `a leaving card still covers a line without a stroke of its own`() {
        // The frame ends at 200, where the card starts. The default stroke of 4 reaches 201.5.
        val line = NodeSpec(id = "title", frame = FrameSpec(199.0, 20.0, 1.0, 100.0), shape = ShapePayload(geometry = ShapeGeometry.Line))
        val frame = nearTheStart(line)
        val above = frame.pixelRgba(200, 30)
        assertTrue(above.take(3).sum() > 200, "the line shows above the card (${above.toList()})")
        val edge = frame.pixelRgba(200, 80)
        assertTrue(edge[2] > 200 && edge[0] < 60 && edge[1] < 60, "the card is above the line (${edge.toList()})")
    }

    @Test
    fun `a panel with children that fit does not hold the card back`() {
        val panel = NodeSpec(id = "title", frame = FrameSpec(130.0, 20.0, 60.0, 60.0))
        val small = listOf(placedByContainer("one", 25.0), placedByContainer("two", 25.0))
        val panels = listOf(
            panel.copy(stack = ContainerPayload(children = small)),
            panel.copy(row = ContainerPayload(children = small, gap = 5.0)),
            panel.copy(column = ContainerPayload(children = small.take(1))),
            // The stack gets the room that the box leaves.
            panel.copy(row = ContainerPayload(children = small.take(1) + NodeSpec(id = "rest", stack = ContainerPayload()))),
        )
        for (title in panels) {
            assertColorNear(nearTheStart(title).pixelColor(280, 120), 255, 0, 0, 4, "the photo shows with ${title.kind}")
        }
    }

    private fun cardWith(vararg children: NodeSpec) = card.copy(stack = card.stack!!.copy(children = card.children + children))

    /** The transition to the next slide with a title that is away from the card. */
    private fun leaving(card: NodeSpec) = nearTheStart(title = box("title", 20.0, 20.0, 60.0, "#00FF00"), card = card)

    @Test
    fun `what covers the photo in the card still covers it`() {
        val caption = box("caption", 60.0, 60.0, 40.0, "#00FF00")
        val inGroup = NodeSpec(id = "group", frame = FrameSpec(0.0, 0.0, 160.0, 160.0), stack = ContainerPayload(children = listOf(caption)))
        for ((name, content) in listOf("caption" to caption, "caption in a group" to inGroup)) {
            val frame = leaving(cardWith(content))
            val middle = frame.pixelRgba(280, 120)
            assertTrue(middle[1] > 200 && middle[0] < 60, "the $name is above the photo (${middle.toList()})")
            assertColorNear(frame.pixelColor(250, 90), 255, 0, 0, 4, "the card does not cover the photo next to the $name")
        }
    }

    @Test
    fun `a caption over the photo still covers it when only the photo stays`() {
        val caption = box("caption", 60.0, 60.0, 40.0, "#00FF00")
        val frame = nearTheStart(from = listOf(cardWith(caption)), to = listOf(box("photo", 240.0, 80.0, 80.0, "#FF0000")))
        val middle = frame.pixelRgba(280, 120)
        assertTrue(middle[1] > 200 && middle[0] < 60, "the caption is above the photo (${middle.toList()})")
        assertColorNear(frame.pixelColor(250, 90), 255, 0, 0, 4, "the photo shows next to the caption")
        assertTrue(frame.pixelRgba(210, 50)[2] > 200, "the card is still fading")
    }

    @Test
    fun `a text of unknown height over the photo does not hide the photo`() {
        val text = NodeSpec(id = "text", frame = FrameSpec(40.0, 20.0, 80.0), text = TextPayload(RichTextValue.Plain("Text"), size = 12.0))
        assertColorNear(leaving(cardWith(text)).pixelColor(280, 120), 255, 0, 0, 4, "the photo shows")
    }

    @Test
    fun `content of the card that does not cover the photo does not hold it back`() {
        val below = NodeSpec(id = "text", frame = FrameSpec(40.0, 125.0, 80.0), text = TextPayload(RichTextValue.Plain("Text"), size = 12.0))
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(0.0, 0.0, 160.0, 160.0),
            stack = ContainerPayload(children = listOf(box("corner", 0.0, 0.0, 30.0, "#00FF00"))),
        )
        assertColorNear(leaving(cardWith(below, group)).pixelColor(280, 120), 255, 0, 0, 4, "the photo shows")
        val behind = card.copy(stack = card.stack!!.copy(children = listOf(box("behind", 30.0, 30.0, 100.0, "#00FF00")) + card.children))
        assertColorNear(leaving(behind).pixelColor(280, 120), 255, 0, 0, 4, "the photo shows above what was behind it")
    }

    @Test
    fun `an image in the card does not hold it back`() {
        val image = NodeSpec(id = "image", frame = FrameSpec(5.0, 5.0, 20.0, 20.0), image = ImagePayload(src = "missing.png"))
        val withImage = card.copy(stack = card.stack!!.copy(children = card.children + image))
        val frame = nearTheStart(title = box("title", 20.0, 20.0, 60.0, "#00FF00"), card = withImage)
        assertColorNear(frame.pixelColor(280, 120), 255, 0, 0, 4, "the photo shows")
    }
}
