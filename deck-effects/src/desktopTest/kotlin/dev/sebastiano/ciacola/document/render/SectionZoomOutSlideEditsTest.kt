package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSlideEdits
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.ZoomPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The zoom out of a section plays from the slide that ends it, after any slide operation. */
class SectionZoomOutSlideEditsTest {

    private val push = TransitionSpec(type = TransitionType.Push, direction = "left", durationMs = 450)
    private val magicMove = TransitionSpec(type = TransitionType.MagicMove, durationMs = 640)

    private fun zoomOut(via: String, durationMs: Int) =
        TransitionSpec(type = TransitionType.Zoom, direction = "out", via = via, durationMs = durationMs)

    private val outOfA = zoomOut("toA", 910)
    private val outOfB = zoomOut("toB", 820)

    private fun card(id: String, target: String, x: Double) =
        NodeSpec(id = id, frame = FrameSpec(x, 100.0, 480.0, 270.0), zoom = ZoomPayload(target = target))

    /** hub → a1, a2, a3 → back (zooms into b1) → b1, b2 → back2 → end. */
    private fun deck(intoA3: TransitionSpec? = null, intoB2: TransitionSpec? = null, lastOfA: TransitionSpec? = outOfA) = DeckDocument(
        format = 1,
        id = "sections",
        slides = listOf(
            SlideSpec(
                id = "hub",
                nodes = listOf(card("toA", "a1", 100.0), card("toB", "b1", 1000.0)),
                transition = TransitionSpec(type = TransitionType.Zoom, via = "toA"),
            ),
            SlideSpec(id = "a1"),
            SlideSpec(id = "a2", transition = intoA3),
            SlideSpec(id = "a3", transition = lastOfA),
            SlideSpec(id = "back", reprise = "hub", transition = TransitionSpec(type = TransitionType.Zoom, via = "toB")),
            SlideSpec(id = "b1", transition = intoB2),
            SlideSpec(id = "b2", transition = outOfB),
            SlideSpec(id = "back2", reprise = "hub"),
            SlideSpec(id = "end"),
        ),
    )

    private fun DeckDocument.transitionOf(id: String) = slides.single { it.id == id }.transition

    private fun DeckDocument.zoomIssues() = DeckDocumentCodec.validate(this).filter { it.code.startsWith("ZOOM_") }

    /** Checks that [from] plays right before [returnId] and that the stage draws [expected] between them, not a dissolve. */
    private fun DeckDocument.assertZoomsOut(from: String, returnId: String = "back", expected: TransitionSpec = outOfA) {
        val drawn = ZoomNavigation.resolveReprises(this)
        val playing = drawn.slides.filterNot { it.skipped }
        val last = playing[playing.indexOfFirst { it.id == returnId } - 1]
        assertEquals(from, last.id, "the slide that plays before $returnId")
        val clock = DeckClock(DocSegment.Cross(last.id, returnId), 0.5f, 300f)
        assertEquals(expected, last.transition?.withoutUnusableZoom(last, clock, drawn), "what plays from $from into $returnId")
        assertEquals(emptyList(), zoomIssues())
    }

    private fun move(document: DeckDocument, id: String, anchor: String, after: Boolean) =
        DeckSlideEdits.moveSlideNextTo(document, id, anchor, after)

    /** Guard: the deck of these tests zooms out as it is. */
    @Test
    fun `the section zooms out before any edit`() {
        deck().assertZoomsOut("a3")
        deck().assertZoomsOut("b2", "back2", outOfB)
    }

    @Test
    fun `a slide inserted at the end of a section zooms out, in one undo step`() {
        val before = deck()
        val store = DeckDocumentStore(before, initialLoad = DeckLoadState.Loaded)
        var id = ""
        assertTrue(store.edit("Insert slide") { doc -> DeckStructureEdits.insertSlide(doc, "a3").also { id = it.second }.first })
        store.document.assertZoomsOut(id)
        assertNull(store.document.transitionOf("a3"))
        store.undo()
        assertEquals(before, store.document)
    }

    @Test
    fun `the copy of the last slide zooms out and the original does not`() {
        val (after, copy) = DeckSlideEdits.duplicateSlide(deck(), "a3")
        after.assertZoomsOut(copy)
        assertNull(after.transitionOf("a3"))
    }

    @Test
    fun `the copy of a hub or a return slide zooms into the section and the original does not`() {
        for ((id, section) in listOf("hub" to "a1", "back" to "b1")) {
            val before = deck()
            val (after, copy) = DeckSlideEdits.duplicateSlide(before, id)
            assertNull(after.transitionOf(id), "$id leads to its copy, not into $section")
            assertEquals(before.transitionOf(id), after.transitionOf(copy))
            assertEquals(emptyList(), after.zoomIssues())
        }
    }

    private fun DeckDocument.hubsOfReturns() = slides.filter { it.reprise != null }.associate { it.id to it.reprise }

    private fun DeckDocument.nodesOn(id: String) = ZoomNavigation.resolveReprises(this).slides.single { it.id == id }.nodes

    @Test
    fun `the returns after a duplicated hub follow the copy, in one undo step`() {
        val override = buildJsonObject { put("opacity", 0.4) }
        val sections = deck().let { doc ->
            doc.copy(
                slides = doc.slides.map { if (it.id == "back") it.copy(overrides = mapOf("toA" to override)) else it },
                loopPeriodsMs = mapOf("back/toA/spin" to 900L),
            )
        }
        val oneSection = sections.copy(
            slides = sections.slides.filterNot { it.id in setOf("b2", "back2") }.map { if (it.id == "back") it.copy(transition = null) else it },
        )
        for (before in listOf(oneSection, sections)) {
            val store = DeckDocumentStore(before, initialLoad = DeckLoadState.Loaded)
            var copy = ""
            assertTrue(store.edit("Duplicate slide") { doc -> DeckSlideEdits.duplicateSlide(doc, "hub").also { copy = it.second }.first })
            val after = store.document
            assertEquals(before.hubsOfReturns().mapValues { copy }, after.hubsOfReturns())
            assertEquals(DeckDocumentCodec.validate(before), DeckDocumentCodec.validate(after))
            assertEquals(before.nodesOn("back"), after.nodesOn("back"), "the return slide keeps its own changes")
            assertEquals(before.loopPeriodsMs, after.loopPeriodsMs)
            after.assertZoomsOut("a3")
            store.undo()
            assertEquals(before, store.document)
        }
    }

    @Test
    fun `a return before the duplicated hub stays with the original`() {
        val early = SlideSpec(id = "early", reprise = "hub")
        val before = deck().let { it.copy(slides = listOf(early) + it.slides) }
        val (after, copy) = DeckSlideEdits.duplicateSlide(before, "hub")
        assertEquals(mapOf("early" to "hub", "back" to copy, "back2" to copy), after.hubsOfReturns())
    }

    @Test
    fun `the returns stay returns when the original of a duplicated hub is deleted`() {
        val (duplicated, copy) = DeckSlideEdits.duplicateSlide(deck(), "hub")
        val after = DeckSlideEdits.deleteSlide(duplicated, "hub").first
        assertEquals(mapOf("back" to copy, "back2" to copy), after.hubsOfReturns())
        after.assertZoomsOut("a3")
    }

    @Test
    fun `a hub duplicated twice leaves the returns with the slide that opens the section`() {
        val (once, first) = DeckSlideEdits.duplicateSlide(deck(), "hub")
        val (fromOriginal, _) = DeckSlideEdits.duplicateSlide(once, "hub")
        val (fromCopy, second) = DeckSlideEdits.duplicateSlide(once, first)
        for ((after, opens) in listOf(fromOriginal to first, fromCopy to second)) {
            assertEquals(mapOf("back" to opens, "back2" to opens), after.hubsOfReturns())
            after.assertZoomsOut("a3")
        }
    }

    @Test
    fun `a skipped return follows the copy of the hub too`() {
        val skipped = deck().let { doc -> doc.copy(slides = doc.slides.map { if (it.reprise != null) it.copy(skipped = true) else it }) }
        val duplicated = DeckSlideEdits.duplicateSlide(skipped, "hub").first
        val after = listOf("back", "back2").fold(duplicated) { doc, id -> DeckSlideEdits.setSkipped(doc, id, false) }
        assertEquals(emptyList(), after.zoomIssues())
    }

    @Test
    fun `after deleting the last slide the one before zooms out`() {
        val (after, report) = DeckSlideEdits.deleteSlide(deck(intoA3 = magicMove), "a3")
        after.assertZoomsOut("a2")
        assertNull(report.relinkedMagicMove, "the Magic Move into the deleted slide does not play into the hub")
    }

    @Test
    fun `skipping the last slide hands the zoom out over and unskipping puts everything back`() {
        for (own in listOf(null, magicMove)) {
            val before = deck(intoA3 = own)
            val skipped = DeckSlideEdits.setSkipped(before, "a3", true)
            skipped.assertZoomsOut("a2")
            assertEquals(before, DeckSlideEdits.setSkipped(skipped, "a3", false), "$own")
        }
    }

    @Test
    fun `slides of a section skipped one by one zoom out again in any order`() {
        val sections = listOf("a1", "a2", "a3")
        var allSkipped = deck()
        for (id in sections.reversed()) allSkipped = DeckSlideEdits.setSkipped(allSkipped, id, true)
        for (order in listOf(listOf("a1", "a2", "a3"), listOf("a3", "a1", "a2"), listOf("a2", "a3", "a1"))) {
            var doc = allSkipped
            for ((step, id) in order.withIndex()) {
                doc = DeckSlideEdits.setSkipped(doc, id, false)
                val last = order.take(step + 1).max()
                val drawn = ZoomNavigation.resolveReprises(doc)
                val slide = drawn.slides.single { it.id == last }
                val clock = DeckClock(DocSegment.Cross(last, "back"), 0.5f, 300f)
                assertEquals(outOfA, slide.transition?.withoutUnusableZoom(slide, clock, drawn), "$order after $id")
            }
            assertEquals(deck(), doc, "$order")
        }
    }

    @Test
    fun `moving the last slide up hands the zoom out over and moving it back restores both transitions`() {
        for (own in listOf(null, push)) {
            val before = deck(intoA3 = own)
            val moved = DeckSlideEdits.moveSlideBy(before, "a3", -1)!!
            moved.assertZoomsOut("a2")
            assertEquals(own, moved.transitionOf("a3"))
            assertEquals(before, DeckSlideEdits.moveSlideBy(moved, "a3", 1), "$own")
        }
    }

    @Test
    fun `a slide moved into the end of a section zooms out and moving it away restores the old one`() {
        val before = deck()
        val moved = move(before, "end", "a3", after = true)
        moved.assertZoomsOut("end")
        assertNull(moved.transitionOf("a3"))
        assertEquals(before, move(moved, "end", "back2", after = true))
    }

    @Test
    fun `a slide moved from the end of one section to the end of another leaves both zooming out`() {
        val before = deck(intoA3 = magicMove, intoB2 = push)
        val moved = move(before, "a3", "b2", after = true)
        moved.assertZoomsOut("a2")
        moved.assertZoomsOut("a3", "back2", outOfB)
        assertEquals(before, move(moved, "a3", "a2", after = true))
    }

    @Test
    fun `two slides deleted one after the other leave the first one zooming out`() {
        val once = DeckSlideEdits.deleteSlide(deck(), "a3").first
        DeckSlideEdits.deleteSlide(once, "a2").first.assertZoomsOut("a1")
    }

    /** Guard: only a zoom out that was there moves. */
    @Test
    fun `a section that leaves with another transition gets no zoom out`() {
        for (own in listOf(null, push)) {
            val before = deck(lastOfA = own)
            val (inserted, id) = DeckStructureEdits.insertSlide(before, "a3")
            assertNull(inserted.transitionOf(id))
            assertEquals(own, inserted.transitionOf("a3"))
            assertEquals(before.transitionOf("a2"), DeckSlideEdits.setSkipped(before, "a3", true).transitionOf("a2"))
            assertEquals(own, DeckSlideEdits.moveSlideBy(before, "a3", -1)!!.transitionOf("a3"))
        }
    }

    /** Guard: slides that are not at the end of a section keep their transitions. */
    @Test
    fun `an edit in the middle of a section changes no transition`() {
        val before = deck(intoA3 = push)
        val inserted = DeckStructureEdits.insertSlide(before, "a1").first
        val skipped = DeckSlideEdits.setSkipped(before, "a2", true)
        val deleted = DeckSlideEdits.deleteSlide(before, "a2").first
        for (after in listOf(inserted, skipped, deleted)) {
            for (slide in after.slides) {
                assertEquals(before.slides.firstOrNull { it.id == slide.id }?.transition, slide.transition, slide.id)
            }
        }
    }

    /** Guard: a hub or return slide that is deleted, moved or skipped leaves every other transition alone. */
    @Test
    fun `editing the hub or a return slide moves no zoom out`() {
        val before = deck(intoA3 = push)
        val edits = listOf(
            DeckSlideEdits.deleteSlide(before, "hub").first,
            DeckSlideEdits.deleteSlide(before, "back").first,
            move(before, "hub", "a3", after = true),
            move(before, "back", "a2", after = true),
            DeckSlideEdits.setSkipped(before, "back", true),
        )
        for (after in edits) {
            for (slide in after.slides) assertEquals(before.transitionOf(slide.id), slide.transition, slide.id)
        }
    }
}
