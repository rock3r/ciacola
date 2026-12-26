package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A mark is an element of its own, but to the author it is a part of its text: cut, copy and duplicate take it along. */
class CopiedTextMarksTest {

    @AfterTest
    fun tearDown() = DocumentElementArrangeOps.clearNodeClipboardForTests()

    private fun text(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 40.0),
        text = TextPayload(RichTextValue.Plain("Hello world")),
        builds = builds.toList(),
    )

    private fun mark(id: String, on: String, style: String? = null, vararg builds: Build) =
        NodeSpec(id = id, mark = MarkPayload(anchor = on, start = 0, end = 5, style = style), builds = builds.toList())

    private fun moveTo(text: String) =
        Build.Change(beat = 1, set = buildJsonObject { putJsonObject("mark") { put("anchor", text) } })

    private val box = NodeSpec(
        id = "box",
        frame = FrameSpec(x = 0.0, y = 0.0, w = 50.0, h = 50.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    /** A highlight behind the text, with a box between them, and an underline over the text. */
    private val marked = arrayOf(mark("glow", "t"), box, text("t"), mark("line", "t", "underline"))

    private fun controller(vararg nodes: NodeSpec): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "copied-marks",
            title = "Copied marks",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList()),
                SlideSpec(id = "s2", beats = listOf(BeatSpec(), BeatSpec())),
            ),
        )
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("s1", 0) }
    }

    private fun DocumentElementInspectorController.select(vararg ids: String) = selectNodes(ids.toSet(), primaryId = ids.first())

    private fun DocumentElementInspectorController.copy(vararg ids: String) {
        select(*ids)
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(this))
    }

    private fun DocumentElementInspectorController.cut(vararg ids: String) {
        select(*ids)
        assertTrue(DocumentElementArrangeOps.cutSelectedNodes(this))
    }

    private fun DocumentElementInspectorController.duplicate(vararg ids: String) {
        select(*ids)
        assertTrue(DocumentElementArrangeOps.duplicateSelectedNodes(this))
    }

    private fun DocumentElementInspectorController.pasteOn(slideId: String, at: Offset? = null) {
        selectLocation(slideId, 0)
        assertTrue(DocumentElementArrangeOps.pasteNodes(this, at))
    }

    private fun DocumentElementInspectorController.nodes(slideId: String = "s1") = store.document.slides.first { it.id == slideId }.nodes

    /** The style of each mark and the text it is on, on [step], in paint order. */
    private fun List<NodeSpec>.marksAt(step: Int = 0): List<Pair<String?, String>> =
        mapNotNull { JsonMergePatch.resolveNodeAtBeat(it, step).mark }.map { it.style to it.anchor }

    /** What each element is, in paint order. */
    private fun List<NodeSpec>.kinds(): List<String> = map { node ->
        when {
            node.mark != null -> node.mark?.style ?: "highlight"
            node.text != null -> "text"
            else -> "other"
        }
    }

    @Test
    fun `a text cut and pasted on its slide has its marks as before`() {
        val c = controller(mark("glow", "t"), text("t"), mark("line", "t", "underline"))
        val before = c.nodes()
        c.cut("t")
        assertEquals(emptyList(), c.nodes())
        c.pasteOn("s1")
        fun String.original() = removeSuffix("-copy")
        val pasted = c.nodes().map { node ->
            node.copy(
                id = node.id.original(),
                frame = node.frame?.let { it.copy(x = it.x!! - 24.0, y = it.y!! - 24.0) },
                mark = node.mark?.let { it.copy(anchor = it.anchor.original()) },
            )
        }
        assertEquals(before, pasted)
    }

    @Test
    fun `a text pasted on another slide has its marks in the same paint order`() {
        for (isCut in listOf(false, true)) {
            val c = controller(*marked)
            if (isCut) c.cut("t") else c.copy("t")
            assertEquals(if (isCut) listOf("other") else listOf("highlight", "other", "text", "underline"), c.nodes().kinds())
            c.pasteOn("s2")
            val nodes = c.nodes("s2")
            assertEquals(listOf("highlight", "text", "underline"), nodes.kinds())
            assertEquals(listOf(null to nodes[1].id, "underline" to nodes[1].id), nodes.marksAt())
        }
    }

    @Test
    fun `each paste has marks on its own text`() {
        val c = controller(mark("glow", "t"), text("t"))
        c.copy("t")
        c.pasteOn("s1")
        c.pasteOn("s1")
        val texts = c.nodes().filter { it.text != null }.map { it.id }
        assertEquals(3, texts.size)
        assertEquals(texts, c.nodes().marksAt().map { it.second })
    }

    @Test
    fun `a duplicate has its marks in the same paint order`() {
        val c = controller(*marked)
        val before = c.nodes()
        c.duplicate("t")
        val copies = c.nodes().filter { node -> before.none { it.id == node.id } }
        assertEquals(listOf("highlight", "text", "underline"), copies.kinds())
        assertEquals(listOf(null to copies[1].id, "underline" to copies[1].id), copies.marksAt())
        assertEquals(before, c.nodes() - copies.toSet(), "the originals stay as they were")
        c.store.undo()
        assertEquals(before, c.nodes(), "one undo step")
    }

    @Test
    fun `the marks on a text in a container go with the container and with the text`() {
        val stack = NodeSpec(
            id = "card",
            frame = FrameSpec(x = 300.0, y = 200.0, w = 400.0, h = 300.0),
            stack = ContainerPayload(children = listOf(text("t"))),
        )
        for (id in listOf("card", "t")) {
            val c = controller(mark("glow", "t"), stack)
            c.copy(id)
            c.pasteOn("s2")
            val (glow, pasted) = c.nodes("s2").also { assertEquals(2, it.size, id) }
            val text = pasted.children.singleOrNull() ?: pasted
            assertEquals(text.id, glow.mark?.anchor, id)

            c.selectLocation("s1", 0)
            c.duplicate(id)
            assertEquals(2, c.nodes().marksAt().distinct().size, "duplicate of $id")
        }
    }

    @Test
    fun `a mark that is selected with its text is copied once`() {
        val c = controller(mark("glow", "t"), text("t"))
        c.copy("t", "glow")
        c.pasteOn("s2")
        assertEquals(listOf("highlight", "text"), c.nodes("s2").kinds())
        assertEquals(c.nodes("s2").map { it.id }.toSet(), c.selectedNodeIds, "the author selected both")
        assertEquals("Paste 2 elements", c.store.undoLabel)
        c.selectLocation("s1", 0)
        c.duplicate("t", "glow")
        assertEquals(listOf("highlight", "highlight", "text", "text"), c.nodes().kinds())
        assertEquals(2, c.selectedNodeIds.size)
    }

    @Test
    fun `only the copy of the text is selected and named`() {
        val c = controller(*marked)
        fun assertOnlyTextSelected(slideId: String, command: String) {
            assertEquals(3, c.selectedAmong(slideId).second, "$command makes the text and its two marks")
            assertEquals(listOf("text"), c.selectedAmong(slideId).first.kinds(), command)
            assertEquals(1, c.selectedNodeIds.size, command)
        }
        c.select("t")
        val name = c.displayNameOf("t")
        c.duplicate("t")
        assertOnlyTextSelected("s1", "Duplicate")
        assertEquals("Duplicate $name", c.store.undoLabel)
        c.store.undo()

        c.cut("t")
        assertEquals("Cut $name", c.store.undoLabel)
        c.pasteOn("s2")
        assertOnlyTextSelected("s2", "Paste")
        assertEquals("Paste element", c.store.undoLabel)
    }

    /** The selected elements of [slideId], and how many of its elements are not from the first slide as it was. */
    private fun DocumentElementInspectorController.selectedAmong(slideId: String): Pair<List<NodeSpec>, Int> {
        val originals = marked.map { it.id }.toSet()
        val nodes = nodes(slideId)
        return nodes.filter { it.id in selectedNodeIds } to nodes.count { slideId != "s1" || it.id !in originals }
    }

    @Test
    fun `a mark still draws after its text comes in`() {
        fun deck() = controller(
            mark("glow", "t", null, Build.Enter(beat = 1, effect = "draw", durationMs = 200, after = "t")),
            text("t", Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)),
        )
        fun DocumentElementInspectorController.starts(slideId: String): Map<String, Int> {
            val isMark = nodes(slideId).associate { it.id to (it.mark != null) }
            return SegmentPlanner.planSegment(store.document, slideId, 1).tracks
                .associate { (if (isMark[it.nodeId] == true) "mark" else "text") to it.startMs }
        }
        val expected = mapOf("mark" to 300, "text" to 0)
        val c = deck()
        assertEquals(expected, c.starts("s1"))
        c.copy("t")
        c.pasteOn("s2")
        assertEquals(expected, c.starts("s2"))
        val (glow, text) = c.nodes("s2")
        assertEquals(text.id, glow.builds.single().after)

        val d = deck()
        d.selectLocation("s1", 1) // Duplicate leaves a text alone on a step that does not show it.
        d.duplicate("t")
        val copy = d.nodes().single { it.mark != null && it.id != "glow" }
        assertEquals(copy.mark?.anchor, copy.builds.single().after)
    }

    @Test
    fun `a mark gets no place of its own and does not move the paste`() {
        val c = controller(mark("glow", "t"), text("t"))
        // The stage measures a mark over the words it covers.
        c.stageBoundsProvider = { mapOf("t" to Rect(100f, 100f, 300f, 140f), "glow" to Rect(90f, 90f, 160f, 150f))[it] }
        c.copy("t")
        c.pasteOn("s2", at = Offset(500f, 300f))
        val (glow, text) = c.nodes("s2")
        assertEquals(FrameSpec(x = 400.0, y = 280.0, w = 200.0, h = 40.0), text.frame)
        assertNull(glow.frame)
        assertNull(glow.offset)
        c.selectLocation("s1", 0)
        c.duplicate("t")
        assertTrue(c.nodes().filter { it.mark != null }.also { assertEquals(2, it.size) }.all { it.frame == null && it.offset == null })
    }

    @Test
    fun `a copied mark does not go on to a text that was not copied`() {
        val c = controller(text("a"), text("b"), mark("glow", "a", null, moveTo("b")))
        c.duplicate("a")
        val copy = c.nodes().single { it.id in c.selectedNodeIds }.id
        assertEquals(setOf("a", copy), c.nodes().marksAt(0).map { it.second }.toSet())
        assertEquals(setOf("b", copy), c.nodes().marksAt(1).map { it.second }.toSet())
    }

    @Test
    fun `a mark that moves between two texts is cut and pasted with both`() {
        val c = controller(text("a"), text("b"), mark("glow", "a", null, moveTo("b")))
        c.cut("a", "b")
        assertEquals(emptyList(), c.nodes())
        c.pasteOn("s2")
        val (a, b) = c.nodes("s2")
        assertEquals(listOf(null to a.id), c.nodes("s2").marksAt(0))
        assertEquals(listOf(null to b.id), c.nodes("s2").marksAt(1))
    }

    @Test
    fun `a text cut away from a mark that moves on comes back with one mark`() {
        val c = controller(text("a"), text("b"), mark("glow", "a", null, moveTo("b")))
        c.cut("a")
        c.pasteOn("s1")
        val pasted = c.selectedNodeIds.single()
        assertEquals(1, c.nodes().marksAt(0).count { it.second == pasted })
        assertEquals(1, c.nodes().marksAt(1).count { it.second == "b" })
    }
}
