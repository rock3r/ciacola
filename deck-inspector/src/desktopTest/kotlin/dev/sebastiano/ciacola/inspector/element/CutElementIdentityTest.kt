package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveElementSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomPayload
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * An element that is cut and pasted back on its slide is still the same element: its id, match key, place
 * and Magic Move settings stay.
 */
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

    private fun DocumentElementInspectorController.places() =
        store.document.slides.first().nodes.associate { it.id to (it.frame?.x to it.frame?.y) }

    @Test
    fun aCutElementComesBackToItsPlaceOnEveryStep() {
        val moving = box("title").copy(
            builds = listOf(Build.Change(beat = 1, set = buildJsonObject { putJsonObject("frame") { put("x", 500.0) } })),
        )
        val doc = DeckDocument(id = "cut-place", slides = listOf(SlideSpec(id = "a", beats = List(2) { BeatSpec() }, nodes = listOf(moving))))
        val c = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("a", 0) }
        c.cut("title")
        c.paste()
        assertEquals(doc, c.store.document)

        c.paste()
        c.paste()
        val places = mapOf("title" to (100.0 to 100.0), "title-copy" to (124.0 to 124.0), "title-copy-2" to (148.0 to 148.0))
        assertEquals<Map<String, Pair<Double?, Double?>>>(places, c.places(), "the next pastes are copies, each one a step further")
    }

    @Test
    fun aPasteGoesToTheOldPlaceAgainWhenTheLastOneIsUndone() {
        val c = controller(box("title"))
        c.cut("title")
        c.paste()
        c.store.undo()
        c.paste()
        assertEquals(listOf(100.0 to 100.0), c.places().values.toList())
        c.paste()
        assertEquals(listOf(100.0 to 100.0, 124.0 to 124.0), c.places().values.toList(), "the place is taken again")
    }

    @Test
    fun aCutElementComesBackItselfAgainWhenItsPasteIsUndone() {
        val move = TransitionSpec(type = TransitionType.MagicMove, elements = mapOf("title" to MagicMoveElementSpec(durationMs = 900)))
        val doc = DeckDocument(
            id = "cut-undo",
            slides = listOf(SlideSpec(id = "before", transition = move), SlideSpec(id = "a", nodes = listOf(box("title", match = "headline")))),
        )
        val c = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("a", 0) }
        c.cut("title")
        repeat(2) {
            c.paste()
            assertEquals(doc, c.store.document)
            c.store.undo()
        }
        c.paste()
        c.paste()
        assertEquals(mapOf("title" to "headline", "title-copy" to null), c.matches(), "the element is back, so the next paste is a copy")
    }

    @Test
    fun aPasteIsStillACopyWhenTheElementThatCameBackHasAnotherId() {
        val c = controller(box("title", match = "headline"))
        c.cut("title")
        c.paste()
        assertTrue(c.store.edit("Rename") { doc ->
            doc.copy(slides = doc.slides.map { slide -> slide.copy(nodes = slide.nodes.map { it.copy(id = "heading") }) })
        })
        c.paste()
        c.store.undo()
        c.paste()
        assertEquals(mapOf("heading" to "headline", "title-copy" to null), c.matches())
    }

    @Test
    fun aCutElementComesBackWithItsMagicMoveSettings() {
        val move = TransitionSpec(
            type = TransitionType.MagicMove,
            stagger = Stagger(manual = mapOf("title" to 200)),
            elements = mapOf("title" to MagicMoveElementSpec(durationMs = 900)),
        )
        val leaving = TransitionSpec(type = TransitionType.MagicMove, stagger = Stagger(manual = mapOf("title" to 150)))
        val doc = DeckDocument(
            id = "cut-move",
            slides = listOf(
                SlideSpec(id = "before", transition = move),
                SlideSpec(id = "a", nodes = listOf(box("title")), transition = leaving),
                SlideSpec(id = "after"),
            ),
        )
        val c = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("a", 0) }
        c.cut("title")
        assertEquals(emptyMap(), c.store.document.slides[0].transition!!.elements, "the cut takes the settings from the transition")
        c.paste()
        assertEquals(doc, c.store.document)

        c.selectLocation("after", 0)
        c.paste()
        assertEquals(doc.slides.map { it.transition }, c.store.document.slides.map { it.transition }, "a copy takes none along")
    }

    @Test
    fun zoomsFlyThroughACutCardAgainWhenItComesBack() {
        val card = NodeSpec(id = "card", frame = FrameSpec(x = 100.0, y = 100.0, w = 480.0, h = 270.0), zoom = ZoomPayload(target = "detail"))
        val zoomIn = TransitionSpec(type = TransitionType.Zoom, via = "card")
        val zoomOut = zoomIn.copy(direction = "out")
        val doc = DeckDocument(
            id = "cut-card",
            slides = listOf(
                SlideSpec(id = "hub", nodes = listOf(card), transition = zoomIn),
                SlideSpec(id = "detail", transition = zoomOut),
                SlideSpec(id = "back", reprise = "hub"),
                SlideSpec(id = "otherHub", nodes = listOf(card), transition = zoomIn),
                SlideSpec(id = "end"),
            ),
        )
        val c = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("hub", 0) }
        c.cut("card")
        val withoutCard = listOf(zoomIn.copy(via = null), zoomOut.copy(via = null), null, zoomIn, null)
        assertEquals(withoutCard, c.store.document.slides.map { it.transition }, "the card on the other slide stays")
        c.paste()
        assertEquals(doc, c.store.document)
    }

    @Test
    fun aPasteAfterUndoingTheCutIsACopy() {
        val c = controller(box("title", match = "headline"))
        c.cut("title")
        c.store.undo()
        c.paste()
        assertEquals(mapOf("title" to "headline", "title-copy" to null), c.matches())
        assertEquals(124.0 to 124.0, c.places()["title-copy"], "a copy does not cover its original")
    }

    @Test
    fun aCutElementPastedOnAnotherSlideKeepsItsIdAndMatchKey() {
        val c = controller(box("title", match = "headline"))
        c.cut("title")
        c.selectLocation("b", 0)
        c.paste()
        assertEquals(mapOf<String, String?>("title" to "headline"), c.matches("b"))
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
