package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveNodeMotion
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ReturnSlideEdits
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenDeclaration
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TrackHandle
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.UnmatchedMotion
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

    private fun textNode(id: String, x: Double) =
        NodeSpec(id = id, frame = FrameSpec(x, 100.0, 300.0, 60.0), text = TextPayload(RichTextValue.Plain("Agenda title")))

    /** A hub, a section slide that shares the hub's "head" and moves back to it, and the return slide. */
    private fun magicMoveDeck() = deck().copy(
        slides = listOf(
            SlideSpec(id = "hub", nodes = listOf(textNode("head", 100.0))),
            SlideSpec(id = "a", nodes = listOf(textNode("head", 700.0)), transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600)),
            SlideSpec(id = "back", reprise = "hub"),
        ),
    )

    @Test
    fun `a Magic Move into a return slide shows its shared element as a move`() {
        val controller = DocumentTimelineController(store = DeckDocumentStore(magicMoveDeck(), initialLoad = DeckLoadState.Loaded))
        val kinds = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
            .filter { it.fromSlideId == "a" && it.nodeId == "head" }
            .map { it.trackPlan.kind }
        assertEquals(listOf(TrackKind.TransitionMove), kinds)
    }

    @Test
    fun `a path of a Magic Move into a return slide starts from the straight move to the hub's element`() {
        assertEquals(-600.0 to 0.0, MagicMovePathPresets.displacement(magicMoveDeck(), "a", "back", "head"))
    }

    @Test
    fun `an element on a return slide has the name it has on the hub`() {
        val controller = DocumentTimelineController(store = DeckDocumentStore(magicMoveDeck(), initialLoad = DeckLoadState.Loaded))
        assertEquals(stageNodeName(controller, "hub", "head"), stageNodeName(controller, "back", "head"))
    }

    @Test
    fun `a return slide has no bar or time for a specimen track, which it shows finished`() {
        val specimens = DeckSpecimenRegistry(
            listOf(
                SpecimenDeclaration(
                    id = "grower",
                    label = "Grower",
                    params = emptyList(),
                    tracks = listOf(TrackHandle(name = "grow", beat = 0, durationMs = 300)),
                    loops = emptyList(),
                    content = {},
                ),
            ),
        )
        val grower = NodeSpec(id = "g", frame = FrameSpec(0.0, 0.0, 100.0, 100.0), specimen = SpecimenPayload(ref = "grower"))
        val deck = deck().copy(slides = listOf(SlideSpec(id = "hub", nodes = listOf(grower)), SlideSpec(id = "back", reprise = "hub")))
        val snapshot = DocumentTimelineController(
            store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded),
            specimens = specimens,
        ).snapshot
        val bars = snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SpecimenTrackBar>()
        assertEquals(listOf("hub"), bars.map { it.slideId })
        assertEquals(listOf(300, 0), listOf("hub", "back").map { snapshot.beatHeader(it, 0)?.segmentMs })
    }

    @Test
    fun `an element that arrives on a return slide with its own delay goes where its bar is dragged`() {
        val late = textNode("late", 100.0).copy(magicMove = MagicMoveNodeMotion(enter = UnmatchedMotion(delayMs = 400)))
        val deck = magicMoveDeck().let { it.copy(slides = listOf(it.slides[0].copy(nodes = it.slides[0].nodes + late)) + it.slides.drop(1)) }
        val controller = DocumentTimelineController(store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
        fun bar() = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
            .single { it.fromSlideId == "a" && it.nodeId == "late" }
        assertEquals(400, bar().trackPlan.startMs)
        assertEquals(0, controller.plannedTransitionNodeDelayMs("a", "back", "late"), "the element's own delay is not part of its stagger")

        assertTrue(controller.dragTrackBarStart(bar(), 600))
        assertEquals(600, bar().trackPlan.startMs)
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

    @Test
    fun `an edit of an element that arrives on a return slide changes that slide only`() {
        val late = textNode("late", 100.0).copy(
            magicMove = MagicMoveNodeMotion(enter = UnmatchedMotion(durationMs = 400, curve = Curve.Spring(damping = 0.7, stiffness = 300.0))),
        )
        val plain = textNode("plain", 500.0)
        val deck = magicMoveDeck().let { it.copy(slides = listOf(it.slides[0].copy(nodes = it.slides[0].nodes + late + plain)) + it.slides.drop(1)) }
        val controller = DocumentTimelineController(store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
        fun bar(id: String) = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
            .single { it.fromSlideId == "a" && it.nodeId == id }
        fun motion(id: String) = MagicMoveUnmatchedEdits.motion(controller.store.document, bar(id))
        val hubBefore = deck.slides[0]
        val plainDuration = bar("plain").trackPlan.durationMs

        assertTrue(MagicMoveUnmatchedEdits.setCurve(controller, bar("late"), Curve.EaseOut, useActiveGesture = false))
        assertTrue(controller.resizeTrackBarDuration(bar("late"), 900))
        assertEquals(900, bar("late").trackPlan.durationMs)
        assertEquals(UnmatchedMotion(durationMs = 900, curve = Curve.EaseOut), motion("late"))
        assertEquals(plainDuration, bar("plain").trackPlan.durationMs, "the other element keeps its duration")
        assertEquals(hubBefore, controller.store.document.slides[0])

        assertTrue(MagicMoveUnmatchedEdits.resetToTransition(controller, bar("late")))
        assertEquals(null, motion("late"), "the hub's own motion does not come back")
        assertEquals(plainDuration, bar("late").trackPlan.durationMs)
        assertEquals(hubBefore, controller.store.document.slides[0])

        // The motion of the hub again: the return slide has nothing left to store.
        val asOnHub = ReturnSlideEdits.setMagicMove(controller.store.document, "back", "late", late.magicMove)
        assertEquals(emptyMap(), asOnHub.slides.last().overrides)
    }
}
