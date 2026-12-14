package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The author's `name` for a node (#167): shown in place of the content name, set and cleared in one edit. */
class NodeNameTest {

    private fun doc(vararg nodes: NodeSpec) = DeckDocument(
        id = "d",
        title = "d",
        slides = listOf(SlideSpec(id = "s1", nodes = nodes.toList())),
    )

    private val title = NodeSpec(id = "title", text = TextPayload(value = RichTextValue.Plain("Hello world")))
    private val group = NodeSpec(
        id = "grp",
        stack = ContainerPayload(children = listOf(NodeSpec(id = "inner", shape = ShapePayload(geometry = ShapeGeometry.Rect)))),
    )

    @Test
    fun theAuthorsNameComesBeforeTheContentNameAndABlankOneIsIgnored() {
        assertEquals("Hello world", nodeDisplayName(title))
        assertEquals("Greeting", nodeDisplayName(title.copy(name = "  Greeting ")))
        assertEquals("Hello world", nodeDisplayName(title.copy(name = "   ")))
        assertEquals("Hello world", contentDisplayName(title.copy(name = "Greeting")))
    }

    @Test
    fun setNodeNameTrimsReachesNestedNodesAndClearsOnBlank() {
        val start = doc(title, group)
        val named = DeckStructureEdits.setNodeName(start, "s1", "inner", "  Backdrop ")
        val inner = named.slides.single().nodes[1].children.single()
        assertEquals("Backdrop", inner.name)

        val cleared = DeckStructureEdits.setNodeName(named, "s1", "inner", " ")
        assertNull(cleared.slides.single().nodes[1].children.single().name)

        assertSame(start, DeckStructureEdits.setNodeName(start, "s1", "title", null), "no change returns the document itself")
        assertSame(start, DeckStructureEdits.setNodeName(start, "s1", "missing", "X"))
        assertSame(start, DeckStructureEdits.setNodeName(start, "nope", "title", "X"))
    }

    @Test
    fun aNamePrintsRightAfterTheIdAndLoadsBack() {
        val named = DeckStructureEdits.setNodeName(doc(title), "s1", "title", "Greeting")
        val printed = CanonicalJson.print(named)
        assertTrue(Regex("\"id\": \"title\",\\s*\"name\": \"Greeting\"").containsMatchIn(printed), printed)
        assertTrue("\"name\"" !in CanonicalJson.print(doc(title)), "no name, no key")
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed))
        assertEquals("Greeting", decoded.document.slides.single().nodes.single().name)
    }
}
