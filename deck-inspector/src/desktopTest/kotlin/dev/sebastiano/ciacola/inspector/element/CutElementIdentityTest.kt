package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An element that is cut and pasted back on its slide is still the same element: its id and match key stay. */
class CutElementIdentityTest {

    @AfterTest
    fun tearDown() = DocumentElementArrangeOps.clearNodeClipboardForTests()

    private fun box(id: String, match: String? = null) = NodeSpec(
        id = id,
        match = match,
        frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 80.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    private fun controller(vararg nodes: NodeSpec): DocumentElementInspectorController {
        val doc = DeckDocument(id = "cut-identity", slides = listOf(SlideSpec(id = "a", nodes = nodes.toList()), SlideSpec(id = "b")))
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("a", 0) }
    }

    /** The match key of each element on [slideId], also of those inside another one, by element id. */
    private fun DocumentElementInspectorController.matches(slideId: String = "a"): Map<String, String?> {
        fun all(nodes: List<NodeSpec>): List<NodeSpec> = nodes.flatMap { listOf(it) + all(it.children) }
        return all(store.document.slides.first { it.id == slideId }.nodes).associate { it.id to it.match }
    }

    private fun DocumentElementInspectorController.cut(id: String) =
        assertTrue(DocumentElementArrangeOps.cutSelectedNodes(this, setOf(id)))

    private fun DocumentElementInspectorController.paste() = assertTrue(DocumentElementArrangeOps.pasteNodes(this))

    @Test
    fun aCutElementComesBackWithItsIdAndMatchKey() {
        val c = controller(box("title", match = "headline"))
        c.cut("title")
        c.paste()
        assertEquals(mapOf<String, String?>("title" to "headline"), c.matches())

        c.paste()
        assertEquals(mapOf("title" to "headline", "title-copy" to null), c.matches(), "the next paste is a copy")
    }

    @Test
    fun theElementsInsideACutContainerKeepTheirIdsToo() {
        val card = NodeSpec(
            id = "card",
            frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 300.0),
            stack = ContainerPayload(children = listOf(box("photo", match = "picture"), box("label"))),
        )
        val c = controller(card)
        c.cut("card")
        c.paste()
        assertEquals(mapOf("card" to null, "photo" to "picture", "label" to null), c.matches())
    }

    @Test
    fun aPasteAfterUndoingTheCutIsACopy() {
        val c = controller(box("title", match = "headline"))
        c.cut("title")
        c.store.undo()
        c.paste()
        assertEquals(mapOf("title" to "headline", "title-copy" to null), c.matches())
    }

    @Test
    fun aCutElementPastedOnAnotherSlideIsANewElement() {
        val c = controller(box("title", match = "headline"))
        c.cut("title")
        c.selectLocation("b", 0)
        c.paste()
        assertEquals(mapOf<String, String?>("title-copy" to null), c.matches("b"))
    }

    @Test
    fun aCopiedElementKeepsNoMatchKeyWhenItsSourceIsGone() {
        val c = controller(box("title-copy", match = "headline"))
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(c, setOf("title-copy")))
        assertTrue(DocumentElementArrangeOps.deleteSelectedNodes(c, setOf("title-copy")))
        c.paste()
        assertEquals(mapOf<String, String?>("title-copy" to null), c.matches(), "a copy does not keep the match key")
    }
}
