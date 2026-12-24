package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Bring Forward and Send Backward pass the elements that the current build does not show. */
class LayerOrderSkipsHiddenTest {

    private fun box(id: String, enter: Int? = null) = NodeSpec(
        id = id,
        frame = FrameSpec(10.0, 10.0, 50.0, 50.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = listOfNotNull(enter?.let { Build.Enter(beat = it, effect = "fade") }),
    )

    private fun controller(vararg nodes: NodeSpec, select: Set<String>): DocumentElementInspectorController {
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())
        val store = DeckDocumentStore(DeckDocument(id = "layers", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNodes(select)
        }
    }

    private val DocumentElementInspectorController.order: List<String> get() = store.document.slides.single().nodes.map { it.id }

    @Test
    fun `one press passes the hidden elements and the next shown one`() {
        val c = controller(box("a"), box("later", enter = 1), box("b"), box("c"), select = setOf("a"))
        assertTrue(DocumentElementArrangeOps.bringSelectedNodesForward(c))
        assertEquals(listOf("later", "b", "a", "c"), c.order)

        val back = controller(box("c"), box("a"), box("later", enter = 1), box("b"), select = setOf("b"))
        assertTrue(DocumentElementArrangeOps.sendSelectedNodesBackward(back))
        assertEquals(listOf("c", "b", "a", "later"), back.order)
    }

    @Test
    fun `the elements inside a container pass hidden siblings too`() {
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(0.0, 0.0, 200.0, 200.0),
            stack = ContainerPayload(children = listOf(box("a"), box("later", enter = 1), box("b"))),
        )
        val c = controller(group, select = setOf("a"))
        assertTrue(DocumentElementArrangeOps.bringSelectedNodesForward(c))
        assertEquals(listOf("later", "b", "a"), c.store.document.slides.single().nodes.single().children.map { it.id })
    }

    @Test
    fun `with only hidden elements in front it is off, but Bring to Front still works`() {
        val c = controller(box("a"), box("b"), box("later", enter = 1), select = setOf("b"))
        assertFalse(DocumentElementArrangeOps.canBringSelectedNodesForward(c))
        assertFalse(DocumentElementArrangeOps.bringSelectedNodesForward(c))
        assertFalse(c.store.canUndo)
        assertTrue(DocumentElementArrangeOps.canBringSelectedNodesToFront(c))
        assertTrue(DocumentElementArrangeOps.bringSelectedNodesToFront(c))
        assertEquals(listOf("a", "later", "b"), c.order)

        c.selectLocation("s1", 1)
        c.selectNodes(setOf("b"))
        assertTrue(DocumentElementArrangeOps.canSendSelectedNodesBackward(c), "the element is shown on this build")
    }

    @Test
    fun `several selected elements keep their order`() {
        val c = controller(box("a"), box("later", enter = 1), box("b"), box("c"), box("d"), select = setOf("a", "b"))
        assertTrue(DocumentElementArrangeOps.bringSelectedNodesForward(c))
        assertEquals(listOf("later", "c", "a", "b", "d"), c.order)

        val atTheFront = controller(box("a"), box("later", enter = 1), box("b"), select = setOf("a", "b"))
        assertFalse(DocumentElementArrangeOps.canBringSelectedNodesForward(atTheFront), "one never passes the other")
    }

    @Test
    fun `a hidden element still moves past every sibling`() {
        val c = controller(box("later", enter = 1), box("last", enter = 1), box("a"), select = setOf("later"))
        assertTrue(DocumentElementArrangeOps.bringSelectedNodesForward(c))
        assertEquals(listOf("last", "later", "a"), c.order)
    }

    @Test
    fun `an element hidden with its container still moves past every sibling`() {
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(0.0, 0.0, 200.0, 200.0),
            stack = ContainerPayload(children = listOf(box("a"), box("later", enter = 1))),
            builds = listOf(Build.Enter(beat = 1, effect = "fade")),
        )
        val c = controller(group, select = setOf("a"))
        assertTrue(DocumentElementArrangeOps.bringSelectedNodesForward(c))
        assertEquals(listOf("later", "a"), c.store.document.slides.single().nodes.single().children.map { it.id })
    }

    @Test
    fun `a loupe whose lens is hidden is not skipped, because its children stay on the slide`() {
        val loupe = NodeSpec(
            id = "loupe",
            frame = FrameSpec(0.0, 0.0, 200.0, 200.0),
            loupe = LoupePayload(children = listOf(box("inside")), target = "inside"),
            builds = listOf(Build.Enter(beat = 1, effect = "fade")),
        )
        val c = controller(box("a"), loupe, box("b"), select = setOf("a"))
        assertTrue(DocumentElementArrangeOps.bringSelectedNodesForward(c))
        assertEquals(listOf("loupe", "a", "b"), c.order)
    }
}
