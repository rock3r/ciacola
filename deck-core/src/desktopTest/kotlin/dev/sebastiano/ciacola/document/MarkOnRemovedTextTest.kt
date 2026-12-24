package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A mark or connector that a later step moves to an element that is not there keeps what it had before. */
class MarkOnRemovedTextTest {

    private fun text(id: String) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 600.0, 80.0),
        text = TextPayload(value = RichTextValue.Plain("Some text to mark in $id")),
    )

    private fun change(beat: Int, payload: String, vararg fields: Pair<String, Any>) = Build.Change(
        beat = beat,
        set = JsonObject(
            mapOf(
                payload to JsonObject(
                    fields.associate { (key, value) -> key to if (value is Int) JsonPrimitive(value) else JsonPrimitive(value.toString()) },
                ),
            ),
        ),
    )

    private fun mark(vararg builds: Build) =
        NodeSpec(id = "m", mark = MarkPayload(anchor = "a", start = 0, end = 4), builds = builds.toList())

    private fun deck(vararg nodes: NodeSpec) = DeckDocument(
        id = "marks",
        slides = listOf(
            SlideSpec(id = "s", beats = List(4) { BeatSpec() }, nodes = nodes.toList()),
            SlideSpec(id = "other", beats = List(4) { BeatSpec() }),
        ),
    )

    private fun marksPerStep(node: NodeSpec): List<Triple<String, Int, Int?>> = (0..3).map { beat ->
        JsonMergePatch.resolveNodeAtBeat(node, beat).mark!!.let { Triple(it.anchor, it.start, it.end) }
    }

    private fun markAfterDeleting(id: String, document: DeckDocument): NodeSpec =
        DeckStructureEdits.deleteNode(document, "s", id, removeReferences = true).slides.first().nodes.single { it.id == "m" }

    @Test
    fun `deleting a text a later step moves a mark to leaves the mark on its words`() {
        val doc = deck(
            text("a"),
            text("b"),
            mark(change(1, "mark", "anchor" to "b", "start" to 5, "end" to 9, "color" to "#FF0000"), change(2, "mark", "start" to 10, "end" to 12)),
        )
        val mark = markAfterDeleting("b", doc)
        assertEquals(List(4) { Triple("a", 0, 4) }, marksPerStep(mark))
        assertEquals("#FF0000", JsonMergePatch.resolveNodeAtBeat(mark, 1).mark!!.color, "the rest of the change stays")
    }

    @Test
    fun `a mark that moves on to a text that stays keeps its range there`() {
        val doc = deck(
            text("a"),
            text("b"),
            text("c"),
            mark(change(1, "mark", "anchor" to "b", "start" to 5, "end" to 9), change(2, "mark", "anchor" to "c")),
        )
        val before = marksPerStep(doc.slides.first().nodes.last())
        assertEquals(Triple("c", 5, 9), before[2])
        assertEquals(listOf(before[0], before[0], before[2], before[3]), marksPerStep(markAfterDeleting("b", doc)))
    }

    @Test
    fun `a pasted mark and connector stay where they were on a step that names an element left behind`() {
        val link = NodeSpec(id = "link", connector = ConnectorPayload(from = "a", to = "b"), builds = listOf(change(1, "connector", "to" to "c")))
        val doc = deck(text("a"), text("b"), text("c"), mark(change(1, "mark", "anchor" to "c", "start" to 5, "end" to 9)), link)
        val copied = doc.slides.first().nodes.filter { it.id != "c" }
        val (pasted, _) = DeckStructureEdits.insertCopiedNodes(doc, "other", copied)
        val nodes = pasted.slides.last().nodes
        val a = nodes[0].id
        val b = nodes[1].id
        assertEquals(List(4) { Triple(a, 0, 4) }, marksPerStep(nodes.single { it.mark != null }))
        val pastedLink = nodes.single { it.connector != null }
        val ends = (0..3).map { beat -> JsonMergePatch.resolveNodeAtBeat(pastedLink, beat).connector!!.let { it.from to it.to } }
        assertEquals(List(4) { a to b }, ends)
    }
}
