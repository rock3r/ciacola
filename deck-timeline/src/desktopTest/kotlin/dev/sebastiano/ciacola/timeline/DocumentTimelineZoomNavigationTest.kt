package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Animate inspector's zoom controls: the node to fly through and "Return to hub". */
class DocumentTimelineZoomNavigationTest {

    private fun zoomNode(id: String, target: String, x: Double) =
        NodeSpec(id = id, frame = FrameSpec(x, 300.0, 480.0, 270.0), zoom = ZoomPayload(target = target))

    private fun deck() = DeckDocument(
        id = "zoom",
        title = "Zoom",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "hub",
                title = "Agenda",
                nodes = listOf(zoomNode("toA", "a1", 100.0), zoomNode("toB", "b", 1000.0)),
                transition = TransitionSpec(type = TransitionType.Zoom, via = "toA"),
            ),
            SlideSpec(id = "a1"),
            SlideSpec(id = "a2"),
            SlideSpec(id = "b"),
        ),
    )

    @Test
    fun `return to hub adds a reprise the section zooms out into, and undoes`() {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        assertFalse(ZoomNavigationEdits.returnsToHub(store.document, "hub"))

        assertTrue(controller.setReturnToHub("hub", on = true))
        val doc = store.document
        assertEquals(listOf("hub", "a1", "a2", "hub-return", "b"), doc.slides.map { it.id })
        assertEquals("hub", doc.slides[3].reprise)
        assertEquals("Agenda (return)", doc.slides[3].title)
        assertEquals(TransitionSpec(type = TransitionType.Zoom, direction = "out", via = "toA"), doc.slides[2].transition)
        assertTrue(ZoomNavigationEdits.returnsToHub(doc, "hub"))
        // The reprise is itself a hub: it zooms through the same nodes.
        assertEquals(listOf("toA", "toB"), ZoomNavigationEdits.zoomNodes(doc, doc.slides[3]).map { it.id })
        assertEquals("hub", ZoomNavigationEdits.hubIdOf(doc.slides[3]))
        val codes = DeckDocumentCodec.validate(doc).map { it.code }
        assertTrue(codes.none { it.startsWith("ZOOM_") || it.startsWith("REPRISE_") }, "$codes")
        // Turning it on again is a no-op.
        assertEquals(doc, ZoomNavigationEdits.setReturnToHub(doc, "hub", on = true))

        store.undo()
        assertEquals(deck().slides, store.document.slides)
    }

    @Test
    fun `the zoom node picker names the target slide, never its id`() {
        val doc = deck().let { d -> d.copy(slides = d.slides.map { if (it.id == "a1") it.copy(title = "Shaders") else it }) }
        val hub = doc.slides.first()
        val labels = ZoomNavigationEdits.zoomNodes(doc, hub).map { ZoomNavigationEdits.zoomNodeLabel(doc, it) }
        // A titled target shows its position and title; an untitled one its position (#180).
        assertEquals(listOf("To a → 2 · Shaders", "To b → Slide 4"), labels)
    }

    @Test
    fun `the zoom node picker numbers the target slide as the timeline does, without skipped slides`() {
        fun labels(skipped: String): List<String> {
            val doc = deck().let { d ->
                d.copy(slides = d.slides.map { it.copy(title = if (it.id == "a1") "Shaders" else it.title, skipped = it.id == skipped) })
            }
            return ZoomNavigationEdits.zoomNodes(doc, doc.slides.first()).map { ZoomNavigationEdits.zoomNodeLabel(doc, it) }
        }
        assertEquals(listOf("To a → 2 · Shaders", "To b → Slide 3"), labels(skipped = "a2"))
        assertEquals(listOf("To a → Shaders", "To b → Slide 3"), labels(skipped = "a1"), "a skipped slide has no number")
    }

    @Test
    fun `turning return off removes the reprise and the zoom out`() {
        val on = ZoomNavigationEdits.setReturnToHub(deck(), "hub", on = true)
        val off = ZoomNavigationEdits.setReturnToHub(on, "hub", on = false)
        assertEquals(deck().slides.map { it.id }, off.slides.map { it.id })
        assertNull(off.slides.first { it.id == "a2" }.transition)
        // Off when there is no return leaves the deck alone, as does a slide without a zoom in.
        assertEquals(deck(), ZoomNavigationEdits.setReturnToHub(deck(), "hub", on = false))
        assertEquals(deck(), ZoomNavigationEdits.setReturnToHub(deck(), "a1", on = true))
    }

    @Test
    fun `reprise ids never collide and via edits go through the store`() {
        val taken = deck().let { d -> d.copy(slides = d.slides + SlideSpec(id = "hub-return")) }
        val on = ZoomNavigationEdits.setReturnToHub(taken, "hub", on = true)
        assertEquals("hub", on.slides.single { it.id == "hub-return-2" }.reprise)

        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        assertTrue(controller.setTransitionVia("hub", "toB"))
        assertEquals("toB", store.document.slides.first().transition?.via)
        store.undo()
        assertEquals("toA", store.document.slides.first().transition?.via)
    }

    @Test
    fun `the zoom-out goes on the section's last playing slide, skipping skipped ones`() {
        val d = deck().let { d -> d.copy(slides = d.slides.map { if (it.id == "a2") it.copy(skipped = true) else it }) }
        val on = ZoomNavigationEdits.setReturnToHub(d, "hub", on = true)
        assertEquals(listOf("hub", "a1", "a2", "hub-return", "b"), on.slides.map { it.id }, "the reprise still follows the whole section")
        assertEquals(TransitionSpec(type = TransitionType.Zoom, direction = "out", via = "toA"), on.slides.first { it.id == "a1" }.transition)
        assertNull(on.slides.first { it.id == "a2" }.transition, "a skipped slide never carries the zoom-out")
        assertTrue(ZoomNavigationEdits.returnsToHub(on, "hub"))
        val codes = DeckDocumentCodec.validate(on).map { it.code }
        assertTrue(codes.none { it.startsWith("ZOOM_") || it.startsWith("REPRISE_") }, "$codes")
        // Turning it off clears the zoom-out where it was put.
        val off = ZoomNavigationEdits.setReturnToHub(on, "hub", on = false)
        assertNull(off.slides.first { it.id == "a1" }.transition)
        assertEquals(d.slides.map { it.id }, off.slides.map { it.id })
    }

    @Test
    fun `a fully skipped section cannot return, and a skipped reprise is turned back on`() {
        val allSkipped = deck().let { d -> d.copy(slides = d.slides.map { if (it.id == "a1" || it.id == "a2") it.copy(skipped = true) else it }) }
        assertEquals(allSkipped, ZoomNavigationEdits.setReturnToHub(allSkipped, "hub", on = true))
        val on = ZoomNavigationEdits.setReturnToHub(deck(), "hub", on = true)
        val repriseSkipped = on.copy(slides = on.slides.map { if (it.id == "hub-return") it.copy(skipped = true) else it })
        assertFalse(ZoomNavigationEdits.returnsToHub(repriseSkipped, "hub"))
        val back = ZoomNavigationEdits.setReturnToHub(repriseSkipped, "hub", on = true)
        assertEquals(on.slides, back.slides, "the skipped reprise plays again rather than being doubled")
    }

    @Test
    fun `a return slide has the one step the stage shows, takes no more, and keeps the ones in the file`() {
        val written = listOf(BeatSpec(notes = "First"), BeatSpec(notes = "Never on stage"))
        val on = ZoomNavigationEdits.setReturnToHub(deck(), "hub", on = true)
        val doc = on.copy(slides = on.slides.map { if (it.id == "hub-return") it.copy(beats = written) else it })
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)

        val steps = controller.snapshot.snapshot.stateSpans.filter { it.isHold }.groupBy({ it.sceneIndex }, { it.frameIndex })
        assertEquals(List(5) { listOf(0) }, steps.toSortedMap().values.toList())

        fun addAfter(slideId: String) = beatTickMenuEntries(controller, slideId, beatIndex = 0)
            .filterIsInstance<CiacolaContextMenuEntry.Action>().single { it.label == "Add Build Step After" }
        assertTrue(addAfter("hub").enabled)
        assertFalse(addAfter("hub-return").enabled)
        assertFalse(controller.insertBeat("hub-return", 1))
        assertEquals(written, store.document.slides.first { it.id == "hub-return" }.beats)
    }
}
