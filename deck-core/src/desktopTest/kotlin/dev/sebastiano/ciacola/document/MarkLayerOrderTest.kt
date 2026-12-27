package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Where a new mark goes among the elements of its slide, so that no fill hides it. */
class MarkLayerOrderTest {

    private val filled = SurfaceSpec(fill = Fill.Solid("#FFFFFF"))

    private fun text(surface: SurfaceSpec? = null, builds: List<Build> = emptyList()) =
        NodeSpec(id = "t", text = TextPayload(RichTextValue.Plain("Hello world"), surface = surface), builds = builds)

    private fun shape(id: String) = NodeSpec(id = id, shape = ShapePayload(geometry = ShapeGeometry.Rect))

    /** [top] between two other elements. */
    private fun deck(top: NodeSpec) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "d",
        slides = listOf(SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(shape("below"), top, shape("above")))),
    )

    private fun DeckDocument.plus(style: String): DeckDocument = assertNotNull(MarkEdits.addMark(this, "s", "t", style)).first

    private fun DeckDocument.order() = slides.single().nodes.map { it.id }

    private fun assertOverFill(top: NodeSpec, what: String) =
        assertEquals(listOf("below", top.id, "t-highlight", "above"), deck(top).plus(MarkStyles.HIGHLIGHTER).order(), what)

    private fun assertUnderText(top: NodeSpec, what: String) =
        assertEquals(listOf("below", "t-highlight", top.id, "above"), deck(top).plus(MarkStyles.HIGHLIGHTER).order(), what)

    @Test
    fun `a highlighter goes over a text or a container that has a fill`() {
        assertOverFill(text(filled), "text")
        assertOverFill(NodeSpec(id = "c", stack = ContainerPayload(children = listOf(text()), surface = filled)), "stack")
        assertOverFill(NodeSpec(id = "c", row = ContainerPayload(children = listOf(text()), surface = filled)), "row")
        assertOverFill(NodeSpec(id = "c", column = ContainerPayload(children = listOf(text()), surface = filled)), "column")
        val inner = NodeSpec(id = "inner", column = ContainerPayload(children = listOf(text()), surface = filled))
        assertOverFill(NodeSpec(id = "c", stack = ContainerPayload(children = listOf(inner))), "inner container")
        assertOverFill(NodeSpec(id = "c", stack = ContainerPayload(children = listOf(text(filled)))), "text in a plain container")
    }

    @Test
    fun `a highlighter goes over a fill that a later step adds`() {
        fun fillOnStepOne(payload: String) = Build.Change(
            beat = 1,
            set = buildJsonObject { putJsonObject(payload) { putJsonObject("surface") { put("fill", "#FFFFFF") } } },
        )
        assertOverFill(text(builds = listOf(fillOnStepOne("text"))), "text")
        val container = NodeSpec(id = "c", stack = ContainerPayload(children = listOf(text())), builds = listOf(fillOnStepOne("stack")))
        assertOverFill(container, "container")
    }

    private fun card(x: Double, fill: Fill? = Fill.Solid("#FFFFFF"), builds: List<Build> = emptyList()) = NodeSpec(
        id = "card",
        frame = FrameSpec(x, 0.0, 300.0, 200.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = fill),
        builds = builds,
    )

    private fun groupOf(vararg children: NodeSpec) =
        NodeSpec(id = "g", frame = FrameSpec(100.0, 100.0, 900.0, 200.0), stack = ContainerPayload(children = children.toList()))

    @Test
    fun `a highlighter goes over a filled shape that is behind the text in a group`() {
        val label = text().copy(frame = FrameSpec(20.0, 20.0, 200.0, 60.0))
        assertOverFill(groupOf(card(0.0), label), "shape")
        assertOverFill(groupOf(groupOf(card(0.0)).copy(id = "inner", frame = FrameSpec(0.0, 0.0, 300.0, 200.0)), label), "shape in an inner group")
        val fillLater = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("shape") { put("fill", "#FFFFFF") } })
        assertOverFill(groupOf(card(0.0, fill = null, builds = listOf(fillLater)), label), "a fill on a later step")
    }

    @Test
    fun `a highlighter stays under a grouped text when no fill is behind it`() {
        val label = text().copy(frame = FrameSpec(20.0, 20.0, 200.0, 60.0))
        assertUnderText(groupOf(card(400.0), label), "a shape next to the text")
        assertUnderText(groupOf(label, card(0.0)), "a shape in front of the text")
        assertUnderText(groupOf(card(0.0, fill = null), label), "a shape without a fill")
    }

    @Test
    fun `a highlighter stays under a text that no fill is behind`() {
        assertUnderText(text(), "text")
        assertUnderText(text(SurfaceSpec(padding = PaddingSpec(8.0, 8.0, 8.0, 8.0))), "a surface without a fill")
        assertUnderText(NodeSpec(id = "c", stack = ContainerPayload(children = listOf(text()))), "container")
        val sibling = NodeSpec(id = "sibling", stack = ContainerPayload(surface = filled))
        assertUnderText(NodeSpec(id = "c", row = ContainerPayload(children = listOf(sibling, text()))), "a filled container without the text")
    }

    @Test
    fun `an underline goes over the highlighter of a filled text, whichever comes first`() {
        val expected = listOf("below", "t", "t-highlight", "t-underline", "above")
        assertEquals(expected, deck(text(filled)).plus(MarkStyles.HIGHLIGHTER).plus(MarkStyles.UNDERLINE).order())
        assertEquals(expected, deck(text(filled)).plus(MarkStyles.UNDERLINE).plus(MarkStyles.HIGHLIGHTER).order())
    }

    @Test
    fun `an underline goes over the highlighter of its text when another text in the container has one too`() {
        val other = NodeSpec(id = "u", text = TextPayload(RichTextValue.Plain("Other words")))
        val container = NodeSpec(id = "c", stack = ContainerPayload(children = listOf(text(), other), surface = filled))
        val highlighted = assertNotNull(MarkEdits.addMark(deck(container).plus(MarkStyles.HIGHLIGHTER), "s", "u", MarkStyles.HIGHLIGHTER)).first
        assertEquals(listOf("below", "c", "u-highlight", "t-highlight", "above"), highlighted.order())
        assertEquals(listOf("below", "c", "u-highlight", "t-highlight", "t-underline", "above"), highlighted.plus(MarkStyles.UNDERLINE).order())
    }

    @Test
    fun `an underline goes under a shape that lies between its text and a highlighter`() {
        val doc = deck(text(filled)).plus(MarkStyles.HIGHLIGHTER)
        val slide = doc.slides.single()
        val moved = doc.copy(slides = listOf(slide.copy(nodes = slide.nodes.filter { it.id != "t-highlight" } + slide.nodes.first { it.id == "t-highlight" })))
        assertEquals(listOf("below", "t", "t-underline", "above", "t-highlight"), moved.plus(MarkStyles.UNDERLINE).order())
    }
}
