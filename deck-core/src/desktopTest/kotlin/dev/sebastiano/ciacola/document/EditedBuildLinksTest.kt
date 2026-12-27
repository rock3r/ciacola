package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/** An animation that an edit adds to one element does not move the animations of the others. */
class EditedBuildLinksTest {

    private fun text(id: String, vararg builds: Build) =
        NodeSpec(id = id, frame = FrameSpec(0.0, 0.0, 400.0, 80.0), text = TextPayload(RichTextValue.Plain(id)), builds = builds.toList())

    private fun enter(after: String? = null, durationMs: Int = 500) =
        Build.Enter(beat = 1, effect = "dissolve", durationMs = durationMs, after = after)

    private fun pulse(beat: Int = 1, after: String? = null, durationMs: Int = 200) =
        Build.Emphasis(beat = beat, effect = "pulse", durationMs = durationMs, after = after)

    private fun deck(vararg nodes: NodeSpec, beats: List<BeatSpec> = List(3) { BeatSpec() }) =
        DeckDocument(id = "links", slides = listOf(SlideSpec(id = "s", beats = beats, nodes = nodes.toList())))

    private fun DeckDocument.builds(id: String) = slides.single().nodes.first { it.id == id }.builds

    private fun DeckDocument.startOf(id: String, beat: Int = 1) =
        SegmentPlanner.planSegment(this, "s", beat).tracks.first { it.nodeId == id }.startMs

    private fun DeckDocument.withPulseOn(id: String) = DeckStructureEdits.addBuild(this, "s", id, pulse())

    @Test
    fun `a build that waits by name still waits for the same build after a new animation`() {
        val doc = deck(text("title", enter()), text("body", enter(after = "title")))
        assertEquals(500, doc.startOf("body"))

        val added = doc.withPulseOn("title")
        assertEquals(500, added.startOf("body"))
        assertEquals(listOf("b1", null), added.builds("title").map { it.id })
        assertEquals("title#b1", added.builds("body").single().after)
    }

    @Test
    fun `it uses the id that the build has, and no id that is taken`() {
        val named = deck(text("title", enter().copy(id = "in")), text("body", enter(after = "title"))).withPulseOn("title")
        assertEquals("title#in", named.builds("body").single().after)

        val taken = deck(text("title", enter().copy(id = "b1"), pulse()), text("body", enter(after = "title")))
        assertEquals(700, taken.startOf("body"))
        val added = taken.withPulseOn("title")
        assertEquals(700, added.startOf("body"))
        assertEquals(listOf("b1", "b2", null), added.builds("title").map { it.id })
    }

    @Test
    fun `a duplicate animation does not delay the ones that wait for the original`() {
        val doc = deck(text("title", enter()), text("body", enter(after = "title")))
        val copied = DeckStructureEdits.duplicateBuild(doc, "s", "title", 0)
        assertEquals(2, copied.builds("title").size)
        assertEquals(500, copied.startOf("body"))
    }

    @Test
    fun `a copy in front of the last build changes no wait`() {
        val doc = deck(text("title", enter(), pulse()), text("body", enter(after = "title")))
        val copied = DeckStructureEdits.duplicateBuild(doc, "s", "title", 0)
        assertEquals("title", copied.builds("body").single().after)
        assertEquals(listOf<String?>(null, null, null), copied.builds("title").map { it.id })
    }

    @Test
    fun `an animation gets no id when nothing waits for it on that step`() {
        val alone = deck(text("title", enter()), text("body", enter())).withPulseOn("title")
        assertEquals(listOf<String?>(null, null), alone.builds("title").map { it.id })

        val later = deck(text("title", enter(), pulse(beat = 2)), text("body", pulse(beat = 2, after = "title"))).withPulseOn("title")
        assertEquals(listOf<String?>(null, null, null), later.builds("title").map { it.id })
        assertEquals("title", later.builds("body").single().after)
    }

    @Test
    fun `the first animation of an element on a step gives nobody a new wait`() {
        val doc = deck(text("title"), text("body", enter(after = "title"))).withPulseOn("title")
        assertEquals("title", doc.builds("body").single().after)
    }

    @Test
    fun `an element that names itself keeps its after`() {
        val doc = deck(text("title", enter(after = "title"))).withPulseOn("title")
        assertEquals(listOf("title", null), doc.builds("title").map { it.after })
        assertEquals(0, doc.startOf("title"))
    }

    @Test
    fun `a chart that enters over several steps keeps the name, and its waits on the later steps`() {
        val chart = NodeSpec(
            id = "chart",
            frame = FrameSpec(0.0, 0.0, 800.0, 450.0),
            chart = ChartPayload(type = ChartType.Bar, categories = listOf("A", "B"), series = listOf(ChartSeries("x", listOf(1.0, 2.0)))),
            builds = listOf(
                Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Set, perBeat = true, durationMs = 300, after = "title"),
            ),
        )
        val doc = deck(text("title", enter(), pulse(beat = 2, durationMs = 400)), chart, text("body", enter(after = "title")))
        assertEquals(400, doc.startOf("chart", beat = 2))

        val added = doc.withPulseOn("title")
        assertEquals("title", added.builds("chart").single().after)
        assertEquals(400, added.startOf("chart", beat = 2))
        assertEquals(500, added.startOf("body"))
    }

    @Test
    fun `new words on a step do not delay the element that waits for the text`() {
        val doc = deck(text("title", enter()), text("body", enter(after = "title")))
        val (edited, _) = DeckStructureEdits.applyWholeTextReplacement(doc, "s", "title", beat = 1, newText = "Other words")
        assertEquals(2, edited.builds("title").size)
        assertEquals(500, edited.startOf("body"))
    }

    @Test
    fun `a new format on a step does not delay the element that waits for the text`() {
        val doc = deck(text("title", enter()), text("body", enter(after = "title")))
        val edited = RichTextFormatEdits.formatBlockAt(doc, "s", "title", beat = 1, format = TextFormat.Size(80.0))
        assertEquals(2, edited.builds("title").size)
        assertEquals(500, edited.startOf("body"))
    }

    @Test
    fun `a hand-set start stays with the first animation when another one is added after it`() {
        val beats = listOf(BeatSpec(), BeatSpec(stagger = Stagger(manual = mapOf("title" to 400))))
        val added = deck(text("title", enter()), beats = beats).withPulseOn("title")
        assertEquals(mapOf("title" to 400), added.slides.single().beats[1].stagger?.manual)
        assertEquals(400, added.startOf("title"))
    }

    @Test
    fun `a hand-set start goes with a change that new words on all steps empty`() {
        val change = Build.Change(beat = 1, set = JsonMergePatch.nestedPatch(listOf("text", "value"), RichTextValueEdits.encodeJson(RichTextValue.Plain("Then"))))
        val beats = listOf(BeatSpec(), BeatSpec(stagger = Stagger(manual = mapOf("title" to 400))))
        val doc = deck(text("title", change), beats = beats)
        assertEquals(400, doc.startOf("title"))

        val (edited, _) = DeckStructureEdits.applyWholeTextReplacement(doc, "s", "title", beat = 1, newText = "Now", allBeats = true)
        assertEquals(emptyList(), edited.builds("title"))
        assertNull(edited.slides.single().beats[1].stagger)
        assertEquals(0, edited.withPulseOn("title").startOf("title"))
    }

    @Test
    fun `an edit that leaves the builds as they are returns the same document`() {
        val before = deck(text("title", enter()), text("body", enter(after = "title")))
        val after = before.copy(title = "Other")
        assertSame(after, EditedBuildLinks.follow(before, after, "s", "title"))
    }
}
