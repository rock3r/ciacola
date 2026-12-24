package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** A new element can get the id of a deleted one. It must not take over the settings of that element. */
class DeletedElementSettingsTest {

    private fun box(id: String, x: Double = 0.0) = NodeSpec(
        id = id,
        frame = FrameSpec(x, 0.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    private val own = MagicMoveElementSpec(durationMs = 2_000, path = "M 0 0 L 50 90")

    private fun magicMove(vararg delays: Pair<String, Int>) = TransitionSpec(
        type = TransitionType.MagicMove,
        durationMs = 500,
        stagger = Stagger(manual = mapOf(*delays)).takeIf { delays.isNotEmpty() },
        elements = mapOf("one" to own, "two" to own),
        text = mapOf("one" to TextMorphSpec(), "two" to TextMorphSpec()),
    )

    private fun deck(vararg slides: SlideSpec) = DeckDocument(id = "deleted-settings", slides = slides.toList())

    private fun slide(id: String, transition: TransitionSpec?, vararg nodes: NodeSpec) =
        SlideSpec(id = id, beats = listOf(BeatSpec()), transition = transition, nodes = nodes.toList())

    private fun DeckDocument.delete(slideId: String, nodeId: String) =
        DeckStructureEdits.deleteNode(this, slideId, nodeId, removeReferences = true)

    private fun DeckDocument.transition(slideId: String) = slides.single { it.id == slideId }.transition

    @Test
    fun `a new element does not move like the deleted one with its id`() {
        val doc = deck(slide("a", magicMove("one" to 300), box("one")), slide("b", null, box("one", 400.0)))
        fun moveOf(d: DeckDocument) = SegmentPlanner.planTransition(d, "a", "b").tracks.single { it.nodeId == "one" }
        assertEquals(300 to 2_300, moveOf(doc).let { it.startMs to it.endMs })

        val deleted = doc.delete("b", "one")
        val added = DeckStructureEdits.updateSlide(deleted, "b") { it.copy(nodes = listOf(box("one", 400.0))) }
        assertNull(added.transition("a")?.elements?.get("one"))
        assertEquals(500, moveOf(added).let { it.endMs - it.startMs })
    }

    @Test
    fun `only the settings of the deleted element go`() {
        val deleted = deck(slide("a", magicMove("one" to 300, "two" to 90)), slide("b", null, box("one"), box("two"))).delete("b", "one")
        val left = checkNotNull(deleted.transition("a"))
        assertEquals(setOf("two"), left.elements.keys)
        assertEquals(setOf("two"), left.text.keys)
        assertEquals(mapOf("two" to 90), left.stagger?.manual)
    }

    @Test
    fun `a delay stays while the slide on the other side has the element`() {
        val doc = deck(slide("a", magicMove("one" to 300), box("one")), slide("b", null, box("one")))
        assertEquals(mapOf("one" to 300), doc.delete("b", "one").transition("a")?.stagger?.manual)
        // The keys of the move itself name the arriving element, which is still there.
        val leftSideGone = doc.delete("a", "one")
        assertEquals(mapOf("one" to 300), leftSideGone.transition("a")?.stagger?.manual)
        assertEquals(own, leftSideGone.transition("a")?.elements?.get("one"))
        assertNull(leftSideGone.delete("b", "one").transition("a")?.stagger, "gone on both sides")
    }

    @Test
    fun `a return slide loses the settings too`() {
        val override = buildJsonObject { put("opacity", JsonPrimitive(0.5)) }
        val doc = deck(
            slide("hub", null, box("one"), box("two")),
            slide("detail", magicMove("one" to 300)),
            SlideSpec(
                id = "back",
                reprise = "hub",
                beats = listOf(BeatSpec(stagger = Stagger(manual = mapOf("one" to 40)))),
                overrides = mapOf("one" to override, "two" to override),
            ),
        )
        val deleted = doc.delete("hub", "one")
        val back = deleted.slides.last()
        assertEquals(setOf("two"), back.overrides.keys)
        assertNull(back.beats.single().stagger)
        assertEquals(setOf("two"), deleted.transition("detail")?.elements?.keys)
        assertNull(deleted.transition("detail")?.stagger)
    }

    @Test
    fun `the loop settings of the deleted element go`() {
        val doc = deck(slide("s", null, box("one"), box("one-more"))).copy(
            loopPeriodsMs = mapOf("s/one/spin" to 900L, "s/one-more/spin" to 700L, "one/spin" to 500L),
            loopConfigs = mapOf("s/one/spin" to LoopConfigSpec(pauseMs = 100), "t/one/spin" to LoopConfigSpec(pauseMs = 200)),
        )
        val deleted = doc.delete("s", "one")
        assertEquals(setOf("s/one-more/spin", "one/spin"), deleted.loopPeriodsMs.keys)
        assertEquals(setOf("t/one/spin"), deleted.loopConfigs.keys)
    }

    @Test
    fun `a container's animation loses the delay of a deleted child`() {
        fun container(vararg builds: Build) = NodeSpec(
            id = "list",
            frame = FrameSpec(0.0, 0.0, 200.0, 200.0),
            stack = ContainerPayload(children = listOf(box("one"), box("two"))),
            builds = builds.toList(),
        )
        val delays = Stagger(manual = mapOf("one" to 400, "two" to 90))
        val doc = deck(
            slide(
                "s",
                null,
                container(
                    Build.Enter(beat = 0, effect = "rise", by = DeliveryBy.Child, stagger = delays),
                    Build.Emphasis(beat = 0, effect = "pulse", by = DeliveryBy.Child, stagger = Stagger(manual = mapOf("one" to 400))),
                    Build.Exit(beat = 0, effect = "rise", by = DeliveryBy.Child, stagger = delays.copy(ms = 30)),
                ),
            ),
        )
        val (enter, emphasis, exit) = doc.delete("s", "one").slides.single().nodes.single().builds
        assertEquals(Stagger(manual = mapOf("two" to 90)), (enter as Build.Enter).stagger)
        assertNull((emphasis as Build.Emphasis).stagger)
        assertEquals(Stagger(ms = 30, manual = mapOf("two" to 90)), (exit as Build.Exit).stagger)
    }
}
