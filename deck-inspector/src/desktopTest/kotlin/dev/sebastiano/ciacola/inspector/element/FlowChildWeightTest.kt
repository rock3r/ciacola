package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which size the weight of a child sets, and what the W and H fields say about it. */
class FlowChildWeightTest {

    private fun child(id: String, weight: Double?, frame: FrameSpec? = null) = NodeSpec(id = id, weight = weight, frame = frame)

    private val inner = NodeSpec(id = "column", weight = 1.0, column = ContainerPayload(children = listOf(child("deep", 1.0))))
    private val children = listOf(child("a", 1.0), child("own", 2.0, FrameSpec(w = 300.0)), child("zero", 0.0), child("plain", null), inner)

    private val slide = SlideSpec(
        id = "s1",
        nodes = listOf(
            NodeSpec(id = "row", weight = 1.0, row = ContainerPayload(children = children)),
            NodeSpec(id = "stack", stack = ContainerPayload(children = listOf(child("stacked", 1.0)))),
        ),
    )

    private val controller = DocumentElementInspectorController(
        DeckDocumentStore(DeckDocument(id = "weights", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded),
    ).apply { selectLocation("s1", 0) }

    private fun field(side: WeightedSide, vararg ids: String): SizeField {
        val targets = ids.map { id ->
            val node = assertNotNull(DocumentElementArrangeOps.findAncestorChain(slide.nodes, id)).last()
            EditTarget(id, node, node)
        }
        return controller.sizeFieldOf(targets, side)
    }

    @Test
    fun `the weight sets the size along the direct parent only`() {
        fun side(id: String) = weightedSideOf(slide, id, beat = 0)
        assertEquals(WeightedSide.Width, side("a"))
        assertEquals(WeightedSide.Width, side("column"))
        assertEquals(WeightedSide.Height, side("deep"))
        for (id in listOf("row", "zero", "plain", "stacked", "gone")) assertNull(side(id), id)
    }

    @Test
    fun `a disabled field says why`() {
        assertEquals("Width is set by the weight in the parent row", field(WeightedSide.Width, "a", "column").tooltip)
        assertFalse(field(WeightedSide.Width, "a").enabled)
        assertEquals("Height is set by the weight in the parent column", field(WeightedSide.Height, "deep").tooltip)
        assertTrue(field(WeightedSide.Height, "a").enabled)
        assertNull(field(WeightedSide.Height, "a").tooltip)
    }

    @Test
    fun `a field edits the elements whose size it can change`() {
        fun ids(field: SizeField) = field.targets.map { it.id }
        val own = field(WeightedSide.Width, "a", "own")
        assertEquals(listOf("own"), ids(own))
        assertTrue(own.enabled && own.resetClears)
        val mixed = field(WeightedSide.Width, "a", "own", "plain")
        assertEquals(listOf("own", "plain"), ids(mixed))
        assertTrue(mixed.enabled)
        assertFalse(mixed.resetClears, "Reset never takes away the only size of an element")
    }
}
