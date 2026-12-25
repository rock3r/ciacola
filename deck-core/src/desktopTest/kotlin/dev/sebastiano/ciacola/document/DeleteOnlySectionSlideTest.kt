package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Deleting the only slide of a section: the hub's card must not show the hub's own return slide. */
class DeleteOnlySectionSlideTest {

    private fun card(target: String) = NodeSpec(
        id = "to-$target",
        frame = FrameSpec(100.0, 100.0, 480.0, 270.0),
        zoom = ZoomPayload(target = target),
    )

    private fun zoomIn(target: String) = TransitionSpec(type = TransitionType.Zoom, via = "to-$target")

    private fun zoomOut(target: String) = zoomIn(target).copy(direction = "out")

    private fun hub(vararg targets: String) =
        SlideSpec(id = "hub", nodes = targets.map(::card), transition = zoomIn(targets.first()))

    private fun deck(vararg slides: SlideSpec) = DeckDocument(id = "sections", slides = slides.toList())

    private fun DeckDocument.without(slideId: String) = DeckSlideEdits.deleteSlide(this, slideId).first

    private fun DeckDocument.cardTargets() = slides.single { it.id == "hub" }.nodes.associate { it.id to it.zoom?.target }

    private fun DeckDocument.zoomIssues() =
        mutableListOf<DocumentIssue>().also { ZoomNavigationValidation.validate(this, it) }.map { it.code }.filter { it.startsWith("ZOOM_TARGET") }

    private val a = SlideSpec(id = "a", transition = zoomOut("a"))
    private val back = SlideSpec(id = "back", reprise = "hub")

    @Test
    fun `the card shows the slide after the return, and lint says that the zoom lands elsewhere`() {
        val before = deck(hub("a"), a, back, SlideSpec(id = "b"))
        assertEquals(emptyList(), before.zoomIssues())

        val (after, report) = DeckSlideEdits.deleteSlide(before, "a")
        assertEquals(mapOf<String, String?>("to-a" to "b"), after.cardTargets())
        assertEquals(listOf("hub/to-a"), report.retargetedZooms)
        assertEquals(listOf("ZOOM_TARGET_MISMATCH"), after.zoomIssues())
    }

    @Test
    fun `with several sections the card skips each return to the hub`() {
        val deck = deck(
            hub("a", "b"),
            a,
            back.copy(transition = zoomIn("b")),
            SlideSpec(id = "b", transition = zoomOut("b")),
            SlideSpec(id = "back-2", reprise = "hub"),
            SlideSpec(id = "c"),
        )
        assertEquals(mapOf<String, String?>("to-a" to "b", "to-b" to "b"), deck.without("a").cardTargets())
        assertEquals(mapOf<String, String?>("to-a" to "a", "to-b" to "c"), deck.without("b").cardTargets())
    }

    @Test
    fun `a card in the overrides of a return slide skips the other returns to the same hub`() {
        val patch: JsonObject = buildJsonObject { putJsonObject("zoom") { put("target", "b") } }
        val deck = deck(
            hub("a"),
            a,
            back.copy(overrides = mapOf("to-a" to patch)),
            SlideSpec(id = "b"),
            SlideSpec(id = "back-2", reprise = "hub"),
            SlideSpec(id = "c"),
        )
        val override = deck.without("b").slides.single { it.id == "back" }.overrides.getValue("to-a")
        assertEquals("c", override.getValue("zoom").jsonObject.getValue("target").jsonPrimitive.content)
    }

    @Test
    fun `another hub's return slide can still take the place of the deleted slide`() {
        val outer = SlideSpec(id = "outer", nodes = listOf(card("a")))
        val deck = deck(SlideSpec(id = "hub", nodes = listOf(card("outer"))), outer, a, back, SlideSpec(id = "b"))
        val target = deck.without("a").slides.single { it.id == "outer" }.nodes.single().zoom?.target
        assertEquals("back", target)
    }

    @Test
    fun `with no slide after the return the card shows the return`() {
        val after = deck(hub("a"), a, back).without("a")
        assertEquals(mapOf<String, String?>("to-a" to "back"), after.cardTargets())
        assertEquals(emptyList(), after.zoomIssues())
    }

    @Test
    fun `a slide that plays goes before a skipped one, and a skipped one before the return`() {
        val skipped = SlideSpec(id = "skipped", skipped = true)
        val playing = deck(hub("a"), a, back, skipped, SlideSpec(id = "b"))
        assertEquals(mapOf<String, String?>("to-a" to "b"), playing.without("a").cardTargets())

        val onlySkipped = deck(hub("a"), a, back, skipped).without("a")
        assertEquals(mapOf<String, String?>("to-a" to "skipped"), onlySkipped.cardTargets())
        assertTrue("ZOOM_TARGET_UNKNOWN" in onlySkipped.zoomIssues(), "the author hears about the skipped slide")
    }

    @Test
    fun `a skipped return changes nothing`() {
        val after = deck(hub("a"), a, back.copy(skipped = true), SlideSpec(id = "b")).without("a")
        assertEquals(mapOf<String, String?>("to-a" to "b"), after.cardTargets())
        assertEquals(emptyList(), after.zoomIssues())
    }
}
