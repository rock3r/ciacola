package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** A negative padding is drawn as none, so the place of an element inside it has to be found the same way. */
class DrawnPaddingTest {

    private fun slide(padding: PaddingSpec?, surfacePadding: PaddingSpec? = null): SlideSpec {
        val dot = NodeSpec(id = "dot", frame = FrameSpec(30.0, 10.0, 60.0, 60.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))
        val stack = ContainerPayload(children = listOf(dot), padding = padding, surface = surfacePadding?.let { SurfaceSpec(padding = it) })
        return SlideSpec(id = "s", nodes = listOf(NodeSpec(id = "box", frame = FrameSpec(100.0, 50.0, 400.0, 300.0), stack = stack)))
    }

    private fun place(slide: SlideSpec) = assertIs<DocumentTransformResult.Determined>(CrossSlideGeometry.computeDocumentTransform(slide, "dot"))

    @Test
    fun `a side counts as 0 when the padding of the container and of its card are negative together`() {
        assertEquals(PaddingSpec(0.0), PaddingSpec(-5.0).drawn())
        assertEquals(
            PaddingSpec(left = 20.0, right = 4.0),
            drawnContainerPadding(PaddingSpec(left = -20.0, top = -20.0, right = 4.0), PaddingSpec(left = 40.0, top = 10.0)),
        )
        assertEquals(PaddingSpec(0.0), drawnContainerPadding(null, null))
    }

    @Test
    fun `Magic Move finds an element inside a negative padding where it is drawn`() {
        val none = place(slide(padding = null))
        assertEquals(none, place(slide(PaddingSpec(-20.0))))
        assertEquals(none, place(slide(PaddingSpec(-20.0), surfacePadding = PaddingSpec(5.0))))
    }

    @Test
    fun `an element stays where it is drawn when its group with a negative padding goes`() {
        val document = DeckDocument(id = "groups", slides = listOf(slide(PaddingSpec(-20.0))))
        val (ungrouped, _) = assertNotNull(NodeGroupEdits.ungroup(document, "s", setOf("box")))
        assertEquals(FrameSpec(130.0, 60.0, 60.0, 60.0), ungrouped.slides.single().nodes.single().frame)
    }
}
