package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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

    /** The author picks the target on the hub's last build step, so the pick is a change build. */
    @Test
    fun `return to hub follows the target picked on the last build step`() {
        val retarget = Build.Change(beat = 1, set = buildJsonObject { put("zoom", buildJsonObject { put("target", "b") }) })
        val hub = SlideSpec(
            id = "hub",
            beats = listOf(BeatSpec(), BeatSpec()),
            nodes = listOf(zoomNode("card", "a", 100.0).copy(builds = listOf(retarget)), zoomNode("toC", "c", 1000.0)),
            transition = TransitionSpec(type = TransitionType.Zoom, via = "card"),
        )
        val doc = deck().copy(slides = listOf(hub, SlideSpec(id = "b"), SlideSpec(id = "c"), SlideSpec(id = "a")))
        assertEquals(listOf("Card → Slide 2", "To c → Slide 3"), ZoomNavigationEdits.zoomNodes(doc, hub).map { ZoomNavigationEdits.zoomNodeLabel(doc, it) })
        val arriving = ZoomNavigationEdits.zoomNodes(doc, hub, arriving = true)
        assertEquals("Card → Slide 4", ZoomNavigationEdits.zoomNodeLabel(doc, arriving.first()), "a zoom out arrives on the first build step")

        val returning = ZoomNavigationEdits.setReturnToHub(doc, "hub", on = true)
        assertEquals(listOf("hub", "b", "hub-return", "c", "a"), returning.slides.map { it.id })
        assertEquals(TransitionSpec(type = TransitionType.Zoom, direction = "out", via = "card"), returning.slides[1].transition)
        assertTrue(ZoomNavigationEdits.returnsToHub(returning, "hub"))
        assertEquals(doc, ZoomNavigationEdits.setReturnToHub(returning, "hub", on = false))
    }

    @Test
    fun `a zoom changed to another type and back goes the same way`() {
        val zoomOut = TransitionSpec(type = TransitionType.Zoom, direction = "out", via = "toA")
        val intro = SlideSpec(id = "intro", transition = zoomOut)
        // The first slide of the section is a hub too, and its zoom node has the same id.
        val innerHub = SlideSpec(id = "a1", nodes = listOf(zoomNode("toA", "a2", 100.0)))
        val doc = ZoomNavigationEdits.setReturnToHub(deck(), "hub", on = true)
            .let { d -> d.copy(slides = listOf(intro) + d.slides.map { if (it.id == "a1") innerHub else it }) }
        val controller = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        for (slide in listOf("intro", "hub", "a2")) {
            for (other in listOf(TransitionType.Dissolve, TransitionType.Push, TransitionType.MagicMove)) {
                assertTrue(controller.updateTransitionType(slide, other))
                assertTrue(controller.updateTransitionType(slide, TransitionType.Zoom))
                assertEquals(doc.slides, controller.store.document.slides, "$slide through $other")
            }
        }
    }

    private fun zoomController(doc: DeckDocument) =
        DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))

    private fun DocumentTimelineController.transition(slide: String) =
        store.document.slides.first { it.id == slide }.transition

    /** [deck] with [slides] between the hub and the rest. */
    private fun deckWithAfterHub(vararg slides: SlideSpec) =
        deck().let { d -> d.copy(slides = d.slides.take(1) + slides.toList() + d.slides.drop(1)) }

    @Test
    fun `a zoom that turns around drops a zoom node the other slide does not have`() {
        val controller = zoomController(deck())
        assertTrue(controller.updateTransitionDirection("hub", "out"))
        assertEquals(TransitionSpec(type = TransitionType.Zoom, direction = "out"), controller.transition("hub"))
        controller.store.undo()
        assertEquals(deck().slides, controller.store.document.slides, "one undo restores the direction and the node")

        val returning = ZoomNavigationEdits.setReturnToHub(deck(), "hub", on = true)
        val back = zoomController(returning)
        assertTrue(back.updateTransitionDirection("a2", "in"))
        assertEquals(TransitionSpec(type = TransitionType.Zoom, direction = "in"), back.transition("a2"), "a2 has no zoom nodes")
        back.store.undo()
        assertEquals(returning.slides, back.store.document.slides)
    }

    @Test
    fun `a zoom that turns around looks at the next slide that plays`() {
        val withNode = SlideSpec(id = "other", nodes = listOf(zoomNode("toA", "b", 100.0)))
        val skippedOnly = zoomController(deckWithAfterHub(withNode.copy(skipped = true)))
        assertTrue(skippedOnly.updateTransitionDirection("hub", "out"))
        assertNull(skippedOnly.transition("hub")?.via, "the node is on a skipped slide")

        val afterSkipped = zoomController(deckWithAfterHub(SlideSpec(id = "extra", skipped = true), withNode))
        assertTrue(afterSkipped.updateTransitionDirection("hub", "out"))
        assertEquals("toA", afterSkipped.transition("hub")?.via)
    }

    @Test
    fun `a zoom that turns around keeps a zoom node that both slides have`() {
        // A return slide shows the nodes of its hub.
        val controller = zoomController(deckWithAfterHub(SlideSpec(id = "again", reprise = "hub")))
        assertTrue(controller.updateTransitionDirection("hub", "out"))
        assertEquals(zoomOut("toA"), controller.transition("hub"))
        assertTrue(controller.updateTransitionDirection("hub", "in"))
        assertEquals("toA", controller.transition("hub")?.via)
    }

    @Test
    fun `the same zoom direction again keeps the zoom node`() {
        val controller = zoomController(deck())
        // A zoom without a direction already goes in.
        assertTrue(controller.updateTransitionDirection("hub", "in"))
        assertEquals("toA", controller.transition("hub")?.via)

        // Even a node that does not exist stays: the lint check reports it.
        val unknown = deck().let { d -> d.copy(slides = d.slides.map { if (it.id == "a1") it.copy(transition = zoomOut("gone")) else it }) }
        val out = zoomController(unknown)
        out.updateTransitionDirection("a1", "out")
        assertEquals(unknown.slides, out.store.document.slides)
        assertFalse(out.store.canUndo, "nothing changed, so there is nothing to undo")
    }

    @Test
    fun `a zoom on the last slide keeps its node, because no slide follows`() {
        val doc = deck().let { d ->
            val last = SlideSpec(
                id = "end",
                nodes = listOf(zoomNode("toA", "a1", 100.0)),
                transition = TransitionSpec(type = TransitionType.Zoom, via = "toA"),
            )
            d.copy(slides = d.slides + last)
        }
        val controller = zoomController(doc)
        assertTrue(controller.updateTransitionDirection("end", "out"))
        assertEquals(zoomOut("toA"), controller.transition("end"))
    }

    @Test
    fun `other transition types keep all their fields when the direction changes`() {
        for (type in TransitionType.entries - TransitionType.Zoom) {
            val spec = TransitionSpec(type = type, direction = "in", durationMs = 700, color = "accent", via = "toA")
            val controller = zoomController(deck().let { d -> d.copy(slides = listOf(d.slides[0].copy(transition = spec)) + d.slides.drop(1)) })
            assertTrue(controller.updateTransitionDirection("hub", "out"), "$type")
            assertEquals(spec.copy(direction = "out"), controller.transition("hub"), "$type")
        }
    }

    @Test
    fun `a slide that leads to a return slide gets a zoom out`() {
        val doc = deck().let { d ->
            val skipped = SlideSpec(id = "extra", skipped = true)
            d.copy(slides = d.slides.take(3) + skipped + SlideSpec(id = "back", reprise = "hub") + d.slides.last())
        }
        val controller = DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
        fun picked(slide: String): String? {
            assertTrue(controller.updateTransitionType(slide, TransitionType.Zoom))
            return controller.store.document.slides.first { it.id == slide }.transition?.direction
        }
        assertEquals("out", picked("a2"))
        assertNull(picked("a1"), "the next slide is no hub")
        assertNull(picked("back"), "the return slide zooms into its next section")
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

    /** `hub` zooms into `a1`, a hub itself, which zooms into `x`. Then come `b`, the hub's other section, and `end`. */
    private fun nestedDeck() = deck().let { d ->
        val inner = SlideSpec(
            id = "a1",
            nodes = listOf(zoomNode("toX", "x", 100.0)),
            transition = TransitionSpec(type = TransitionType.Zoom, via = "toX"),
        )
        d.copy(slides = listOf(d.slides[0], inner, SlideSpec(id = "x"), SlideSpec(id = "b"), SlideSpec(id = "end")))
    }

    private fun zoomOut(via: String) = TransitionSpec(type = TransitionType.Zoom, direction = "out", via = via)

    @Test
    fun `a hub inside a section returns before the outer section ends, in either order`() {
        val innerOnly = ZoomNavigationEdits.setReturnToHub(nestedDeck(), "a1", on = true)
        assertEquals(listOf("hub", "a1", "x", "a1-return", "b", "end"), innerOnly.slides.map { it.id })
        val outerOnly = ZoomNavigationEdits.setReturnToHub(nestedDeck(), "hub", on = true)
        assertEquals(listOf("hub", "a1", "x", "hub-return", "b", "end"), outerOnly.slides.map { it.id })

        val both = ZoomNavigationEdits.setReturnToHub(innerOnly, "hub", on = true)
        assertEquals(listOf("hub", "a1", "x", "a1-return", "hub-return", "b", "end"), both.slides.map { it.id })
        assertEquals(zoomOut("toX"), both.slides[2].transition)
        assertEquals(zoomOut("toA"), both.slides[3].transition)
        assertEquals(both, ZoomNavigationEdits.setReturnToHub(outerOnly, "a1", on = true), "the outer return first")
    }

    @Test
    fun `turning off one of two nested returns keeps the other`() {
        val innerOnly = ZoomNavigationEdits.setReturnToHub(nestedDeck(), "a1", on = true)
        val outerOnly = ZoomNavigationEdits.setReturnToHub(nestedDeck(), "hub", on = true)
        val both = ZoomNavigationEdits.setReturnToHub(innerOnly, "hub", on = true)
        assertEquals(innerOnly, ZoomNavigationEdits.setReturnToHub(both, "hub", on = false))
        assertEquals(outerOnly, ZoomNavigationEdits.setReturnToHub(both, "a1", on = false))
    }

    @Test
    fun `turning a skipped inner return back on keeps the outer zoom-out`() {
        fun DeckDocument.skippingInnerReturn() =
            copy(slides = slides.map { if (it.id == "a1-return") it.copy(skipped = true) else it })
        val innerOnly = ZoomNavigationEdits.setReturnToHub(nestedDeck(), "a1", on = true)
        val both = ZoomNavigationEdits.setReturnToHub(innerOnly, "hub", on = true)
        assertEquals(both, ZoomNavigationEdits.setReturnToHub(both.skippingInnerReturn(), "a1", on = true))

        val outerLater = ZoomNavigationEdits.setReturnToHub(innerOnly.skippingInnerReturn(), "hub", on = true)
        assertEquals(both, ZoomNavigationEdits.setReturnToHub(outerLater, "a1", on = true), "the outer return came while it was skipped")
    }

    private fun DeckDocument.withSkipped(id: String, skipped: Boolean) =
        copy(slides = slides.map { if (it.id == id) it.copy(skipped = skipped) else it })

    @Test
    fun `adding or removing the inner return keeps the zoom-out of a skipped outer return`() {
        val outerOnly = ZoomNavigationEdits.setReturnToHub(nestedDeck(), "hub", on = true)
        val both = ZoomNavigationEdits.setReturnToHub(outerOnly, "a1", on = true)

        val added = ZoomNavigationEdits.setReturnToHub(outerOnly.withSkipped("hub-return", true), "a1", on = true)
        assertEquals(both, added.withSkipped("hub-return", false))
        val removed = ZoomNavigationEdits.setReturnToHub(both.withSkipped("hub-return", true), "a1", on = false)
        assertEquals(outerOnly, removed.withSkipped("hub-return", false))
    }

    @Test
    fun `removing the outer return keeps the zoom-out of a skipped inner return`() {
        val innerOnly = ZoomNavigationEdits.setReturnToHub(nestedDeck(), "a1", on = true)
        val both = ZoomNavigationEdits.setReturnToHub(innerOnly, "hub", on = true)
        val removed = ZoomNavigationEdits.setReturnToHub(both.withSkipped("a1-return", true), "hub", on = false)
        assertEquals(innerOnly, removed.withSkipped("a1-return", false))

        // Here the outer return came while the inner one was skipped, so the zoom-out is the outer one and goes too.
        val outerLater = ZoomNavigationEdits.setReturnToHub(innerOnly.withSkipped("a1-return", true), "hub", on = true)
        assertEquals(null, ZoomNavigationEdits.setReturnToHub(outerLater, "hub", on = false).slides[2].transition)
    }

    @Test
    fun `removing a skipped inner return keeps an outer zoom-out that came later`() {
        val outerOnly = ZoomNavigationEdits.setReturnToHub(nestedDeck(), "hub", on = true)
        val innerOnly = ZoomNavigationEdits.setReturnToHub(nestedDeck(), "a1", on = true)
        val outerLater = ZoomNavigationEdits.setReturnToHub(innerOnly.withSkipped("a1-return", true), "hub", on = true)
        assertEquals(outerOnly, ZoomNavigationEdits.setReturnToHub(outerLater, "a1", on = false))
    }

    /** [nestedDeck] with one more level: `x` is a hub as well, and zooms into `y`. */
    private fun deepDeck() = nestedDeck().let { d ->
        val innermost = SlideSpec(
            id = "x",
            nodes = listOf(zoomNode("toY", "y", 100.0)),
            transition = TransitionSpec(type = TransitionType.Zoom, via = "toY"),
        )
        d.copy(slides = d.slides.flatMap { if (it.id == "x") listOf(innermost, SlideSpec(id = "y")) else listOf(it) })
    }

    @Test
    fun `removing the outer return behind two skipped ones removes its zoom-out`() {
        val inner = ZoomNavigationEdits.setReturnToHub(ZoomNavigationEdits.setReturnToHub(deepDeck(), "x", on = true), "a1", on = true)
        val skipped = inner.withSkipped("x-return", true).withSkipped("a1-return", true)
        val outer = ZoomNavigationEdits.setReturnToHub(skipped, "hub", on = true)
        assertEquals(zoomOut("toA"), outer.slides.single { it.id == "y" }.transition)

        val removed = ZoomNavigationEdits.setReturnToHub(outer, "hub", on = false)
        assertNull(removed.slides.single { it.id == "y" }.transition)
        assertEquals(zoomOut("toX"), removed.slides.single { it.id == "x-return" }.transition, "the inner returns keep theirs")
    }

    @Test
    fun `a return added while the one inside it is skipped keeps the outer zoom-out`() {
        val hubs = listOf("hub", "a1", "x")
        val all = hubs.fold(deepDeck()) { d, hub -> ZoomNavigationEdits.setReturnToHub(d, hub, on = true) }
        val withoutMiddle = listOf("hub", "x").fold(deepDeck()) { d, hub -> ZoomNavigationEdits.setReturnToHub(d, hub, on = true) }
        val middle = ZoomNavigationEdits.setReturnToHub(withoutMiddle.withSkipped("x-return", true), "a1", on = true)
        assertEquals(zoomOut("toA"), middle.slides.single { it.id == "a1-return" }.transition)
        assertEquals(all, ZoomNavigationEdits.setReturnToHub(middle, "x", on = true))
        assertEquals(withoutMiddle, ZoomNavigationEdits.setReturnToHub(ZoomNavigationEdits.setReturnToHub(middle, "a1", on = false), "x", on = true))
    }

    /** [nestedDeck] with one more slide, `z`, after `x` in the section. */
    private fun nestedDeckWithLastSlide() = nestedDeck().let { d ->
        d.copy(slides = d.slides.flatMap { if (it.id == "x") listOf(it, SlideSpec(id = "z")) else listOf(it) })
    }

    @Test
    fun `changing the inner return while the last slide is skipped keeps the outer zoom-out of that slide`() {
        val outerOnly = ZoomNavigationEdits.setReturnToHub(nestedDeckWithLastSlide(), "hub", on = true)
        val both = ZoomNavigationEdits.setReturnToHub(outerOnly, "a1", on = true)

        val added = ZoomNavigationEdits.setReturnToHub(outerOnly.withSkipped("z", true), "a1", on = true)
        assertEquals(zoomOut("toX"), added.slides.single { it.id == "x" }.transition)
        assertEquals(zoomOut("toX"), added.slides.single { it.id == "z" }.transition)
        assertEquals(zoomOut("toA"), added.slides.single { it.id == "a1-return" }.transition)

        val removed = ZoomNavigationEdits.setReturnToHub(both.withSkipped("z", true), "a1", on = false)
        assertEquals(zoomOut("toA"), removed.slides.single { it.id == "x" }.transition)
        assertEquals(zoomOut("toA"), removed.slides.single { it.id == "z" }.transition)
    }

    @Test
    fun `in any order of edits, changing one of two nested returns never takes the zoom-out of the other`() =
        assertReturnsStayIndependent(nestedDeck(), listOf("hub" to "toA", "a1" to "toX"))

    @Test
    fun `in any order of edits, that is also true when the last slide of the section is skipped at times`() =
        assertReturnsStayIndependent(nestedDeckWithLastSlide(), listOf("hub" to "toA", "a1" to "toX"), skippedAtTimes = "z")

    @Test
    fun `in any order of edits, changing one of three nested returns never takes the zoom-out of another`() =
        assertReturnsStayIndependent(deepDeck(), listOf("hub" to "toA", "a1" to "toX", "x" to "toY"))

    /**
     * Turns the returns of [hubs], outermost first, on and off and skips them in every order, starting from
     * [start]. The slide [skippedAtTimes] is skipped and played as well.
     */
    private fun assertReturnsStayIndependent(start: DeckDocument, hubs: List<Pair<String, String>>, skippedAtTimes: String? = null) {
        /** True when the last playing slide before the return to [hub] zooms out through [via]. */
        fun DeckDocument.zoomsOutTo(hub: String, via: String): Boolean {
            val at = slides.indexOfFirst { it.reprise == hub }
            return at >= 0 && slides.take(at).last { !it.skipped }.transition == zoomOut(via)
        }

        /** This deck with every slide playing again. */
        fun DeckDocument.playingAll() = copy(slides = slides.map { it.copy(skipped = false) })

        val seen = mutableSetOf(start)
        var edge = seen.toList()
        while (edge.isNotEmpty()) {
            edge = edge.flatMap { doc ->
                val toggled = hubs.flatMapIndexed { level, (hub, via) ->
                    listOf(true, false).map { on ->
                        val next = ZoomNavigationEdits.setReturnToHub(doc, hub, on)
                        val what = "$hub ${if (on) "on" else "off"} in ${doc.slides.map { Triple(it.id, it.skipped, it.transition?.via) }}"
                        assertEquals(on, next.slides.any { it.reprise == hub && !it.skipped }, what)
                        if (on) assertTrue(next.zoomsOutTo(hub, via), what)
                        if (!on) assertTrue(next.slides.none { it.transition == zoomOut(via) }, "nothing leads to the removed return: $what")
                        hubs.forEachIndexed { otherLevel, (other, otherVia) ->
                            if (otherLevel == level) return@forEachIndexed
                            val otherIsSkipped = doc.slides.any { it.reprise == other && it.skipped }
                            if (!otherIsSkipped && doc.playingAll().zoomsOutTo(other, otherVia)) {
                                assertTrue(next.playingAll().zoomsOutTo(other, otherVia), "$other when all slides play again: $what")
                            }
                            if (!doc.zoomsOutTo(other, otherVia)) return@forEachIndexed
                            // A slide has room for one zoom-out, and while an inner return is skipped, the slide before it leads outward.
                            val takesTheOnlyPlace = otherLevel > level && otherIsSkipped
                            if (!takesTheOnlyPlace) assertTrue(next.zoomsOutTo(other, otherVia), "$other: $what")
                        }
                        next
                    }
                }
                val skipped = doc.slides.filter { it.reprise != null || it.id == skippedAtTimes }.map { doc.withSkipped(it.id, !it.skipped) }
                (toggled + skipped).filter { seen.add(it) }
            }
            assertTrue(seen.size < 5000, "the edits lead to a few decks only")
        }
        assertTrue(seen.size > 8, "the edits reach decks with every return")
    }

    @Test
    fun `nested hubs whose zoom elements have the same id keep both zoom-outs`() {
        fun DeckDocument.skippingInnerReturn() =
            copy(slides = slides.map { if (it.id == "a1-return") it.copy(skipped = true) else it })
        val sameIds = nestedDeck().let { d ->
            d.copy(
                slides = d.slides.map { slide ->
                    slide.copy(
                        nodes = slide.nodes.map { if (it.id == "toA" || it.id == "toX") it.copy(id = "card") else it },
                        transition = slide.transition?.copy(via = "card"),
                    )
                },
            )
        }
        val innerOnly = ZoomNavigationEdits.setReturnToHub(sameIds, "a1", on = true)
        val both = ZoomNavigationEdits.setReturnToHub(innerOnly, "hub", on = true)
        assertEquals(listOf(zoomOut("card"), zoomOut("card")), both.slides.slice(2..3).map { it.transition })
        assertEquals(both, ZoomNavigationEdits.setReturnToHub(both.skippingInnerReturn(), "a1", on = true))

        val outerLater = ZoomNavigationEdits.setReturnToHub(innerOnly.skippingInnerReturn(), "hub", on = true)
        assertEquals(both, ZoomNavigationEdits.setReturnToHub(outerLater, "a1", on = true), "the outer return came while it was skipped")
        val outerOnly = ZoomNavigationEdits.setReturnToHub(sameIds, "hub", on = true)
        assertEquals(outerOnly, ZoomNavigationEdits.setReturnToHub(outerLater, "a1", on = false))
    }

    @Test
    fun `three nested hubs whose zoom elements have the same id keep the inner zoom-outs`() {
        val sameIds = deepDeck().let { d ->
            d.copy(
                slides = d.slides.map { slide ->
                    slide.copy(
                        nodes = slide.nodes.map { if (it.id in setOf("toA", "toX", "toY")) it.copy(id = "card") else it },
                        transition = slide.transition?.copy(via = "card"),
                    )
                },
            )
        }
        val inner = ZoomNavigationEdits.setReturnToHub(ZoomNavigationEdits.setReturnToHub(sameIds, "x", on = true), "a1", on = true)
        val skipped = inner.withSkipped("x-return", true).withSkipped("a1-return", true)
        val outer = ZoomNavigationEdits.setReturnToHub(skipped, "hub", on = true)
        assertEquals(zoomOut("card"), outer.slides.single { it.id == "y" }.transition)

        val removed = ZoomNavigationEdits.setReturnToHub(outer, "hub", on = false)
        assertNull(removed.slides.single { it.id == "y" }.transition, "nothing leads to the removed return")
        assertEquals(zoomOut("card"), removed.slides.single { it.id == "x-return" }.transition, "the inner returns keep theirs")
    }

    @Test
    fun `a hub whose section has ended does not cut the section of a later hub short`() {
        val later = SlideSpec(
            id = "hub2",
            nodes = listOf(zoomNode("toC", "c", 100.0)),
            transition = TransitionSpec(type = TransitionType.Zoom, via = "toC"),
        )
        // `b` is a target of `hub` too, but `hub2` comes after the return to `hub`.
        val doc = ZoomNavigationEdits.setReturnToHub(deck(), "hub", on = true).let { d ->
            d.copy(slides = d.slides.dropLast(1) + later + SlideSpec(id = "c") + d.slides.last())
        }
        assertEquals(listOf("hub", "a1", "a2", "hub-return", "hub2", "c", "b"), doc.slides.map { it.id })

        val returning = ZoomNavigationEdits.setReturnToHub(doc, "hub2", on = true)
        assertEquals(listOf("hub", "a1", "a2", "hub-return", "hub2", "c", "b", "hub2-return"), returning.slides.map { it.id })
        assertTrue(ZoomNavigationEdits.returnsToHub(returning, "hub2"))
        assertEquals(returning, ZoomNavigationEdits.setReturnToHub(returning, "hub2", on = true))
        assertEquals(doc, ZoomNavigationEdits.setReturnToHub(returning, "hub2", on = false))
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
    fun `turning a skipped return on again keeps the timing of the zoom-out`() {
        val on = ZoomNavigationEdits.setReturnToHub(deck(), "hub", on = true)
        val slower = on.copy(
            slides = on.slides.map { slide ->
                val zoomOut = slide.transition?.takeIf { it.direction == "out" }
                if (zoomOut == null) slide else slide.copy(transition = zoomOut.copy(durationMs = 1500))
            },
        )
        assertEquals(1, slower.slides.count { it.transition?.durationMs == 1500 })
        assertEquals(slower, ZoomNavigationEdits.setReturnToHub(slower.withSkipped("hub-return", true), "hub", on = true))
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
