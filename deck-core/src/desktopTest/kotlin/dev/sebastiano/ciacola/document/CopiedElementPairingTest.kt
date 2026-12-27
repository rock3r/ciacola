package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals

/** Which new elements Magic Move pairs by itself: those of a duplicated slide, and those pasted from another slide. */
class CopiedElementPairingTest {
    private fun box(id: String, match: String? = null, children: List<NodeSpec>? = null) = NodeSpec(
        id = id,
        match = match,
        frame = FrameSpec(x = 100.0, y = 100.0, w = 80.0, h = 80.0),
        shape = if (children == null) ShapePayload(geometry = ShapeGeometry.Rect) else null,
        stack = children?.let { ContainerPayload(children = it) },
    )

    private fun deck(vararg slides: Pair<String, List<NodeSpec>>) =
        DeckDocument(id = "pairs", slides = slides.map { (id, nodes) -> SlideSpec(id = id, nodes = nodes) })

    private fun DeckDocument.pairs(from: String, to: String): List<Pair<String, String>> =
        CrossSlideGeometry.matchCrossSlidePairs(slides.first { it.id == from }, slides.first { it.id == to }).pairs.map { it.fromNode.id to it.toNode.id }

    private fun DeckDocument.paste(from: String, to: String, vararg ids: String, reserved: Set<String> = emptySet()) =
        DeckStructureEdits.insertCopiedNodes(this, to, slides.first { it.id == from }.nodes.filter { it.id in ids }, sourceSlideId = from, reservedIds = reserved)

    @Test
    fun `new elements on two slides do not pair`() {
        for (kind in InsertElementKind.entries) {
            val (first, a) = DeckStructureEdits.insertNode(deck("s1" to emptyList(), "s2" to emptyList()), "s1", kind, imageSrc = "a.png")
            val (second, b) = DeckStructureEdits.insertNode(first, "s2", kind, imageSrc = "a.png")
            assertEquals(emptyList(), second.pairs("s1", "s2"), "$kind: $a and $b")
        }
    }

    @Test
    fun `copies made on their own slides do not pair`() {
        val doc = deck("s1" to listOf(box("title")), "s2" to listOf(box("title")))
        val (first, _) = DeckStructureEdits.duplicateNodes(doc, "s1", listOf("title"))
        val (duplicated, _) = DeckStructureEdits.duplicateNodes(first, "s2", listOf("title"))
        assertEquals(listOf("title" to "title"), duplicated.pairs("s1", "s2"))
        val pasted = first.paste("s2", "s2", "title").first
        assertEquals(listOf("title" to "title"), pasted.pairs("s1", "s2"))
    }

    @Test
    fun `an element pasted on another slide pairs with its original`() {
        val nodes = listOf(box("title"), box("logo", match = "brand"), box("group", children = listOf(box("inner"))))
        val (pasted, ids) = deck("s1" to nodes, "s2" to emptyList()).paste("s1", "s2", "title", "logo", "group")
        assertEquals(listOf("title", "logo", "group"), ids)
        assertEquals(nodes, pasted.slides[1].nodes)
        assertEquals(listOf("title" to "title", "logo" to "logo", "group" to "group"), pasted.pairs("s1", "s2"))
    }

    @Test
    fun `only the first of two pastes on another slide pairs`() {
        val doc = deck("s1" to listOf(box("title"), box("logo", match = "brand")), "s2" to emptyList())
        val twice = doc.paste("s1", "s2", "title", "logo").first.paste("s1", "s2", "title", "logo").first
        assertEquals(listOf("title", "logo", "title-copy", "logo-copy"), twice.slides[1].nodes.map { it.id })
        assertEquals(listOf(null, "brand", null, null), twice.slides[1].nodes.map { it.match })
        assertEquals(listOf("title" to "title", "logo" to "logo"), twice.pairs("s1", "s2"))
    }

    @Test
    fun `a pasted element with a match key pairs also when its id is taken`() {
        val doc = deck("s1" to listOf(box("logo", match = "brand")), "s2" to listOf(box("logo")))
        val (pasted, ids) = doc.paste("s1", "s2", "logo")
        assertEquals(listOf("logo-copy"), ids)
        assertEquals(listOf("logo" to "logo-copy"), pasted.pairs("s1", "s2"))
    }

    @Test
    fun `a pasted element does not take an id that a comment on the slide names`() {
        val (_, ids) = deck("s1" to listOf(box("title")), "s2" to emptyList()).paste("s1", "s2", "title", reserved = setOf("title"))
        assertEquals(listOf("title-copy"), ids)
    }

    @Test
    fun `the elements of a duplicated slide pair with the original and with the next slide`() {
        val nodes = listOf(box("title"), box("logo", match = "brand"))
        val (after, copy) = DeckSlideEdits.duplicateSlide(deck("s1" to nodes, "s2" to nodes), "s1")
        val all = listOf("title" to "title", "logo" to "logo")
        assertEquals(all, after.pairs("s1", copy))
        assertEquals(all, after.pairs(copy, "s2"))
    }
}
