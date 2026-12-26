package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A paste onto a slide with fewer steps moves later animations to its last step. The others there still wait for the same one. */
class PastedWaitsTest {

    private fun box(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun enter(beat: Int, after: String? = null, id: String? = null) =
        Build.Enter(beat = beat, id = id, effect = "dissolve", after = after, durationMs = 300)

    private fun pulse(beat: Int) = Build.Emphasis(beat = beat, effect = "pulse", durationMs = 200)

    private fun deck(targetSteps: Int, vararg nodes: NodeSpec) = DeckDocument(
        id = "waits",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(id = "s", beats = List(4) { BeatSpec() }, nodes = nodes.toList()),
            SlideSpec(id = "t", beats = List(targetSteps) { BeatSpec() }),
        ),
    )

    /** This deck with every element of `s` pasted on `t`. */
    private fun DeckDocument.pasted(): DeckDocument {
        val result = DeckStructureEdits.insertCopiedNodes(this, "t", slides.first().nodes, sourceSlideId = "s").first
        val errors = DeckDocumentCodec.validate(result)
            .filter { it.severity == IssueSeverity.LintError || it.severity == IssueSeverity.LoadError }
        assertEquals(emptyList(), errors)
        return result
    }

    /** The elements of [slideId] in the order of the file, with the ones inside others. */
    private fun DeckDocument.nodesOn(slideId: String): List<NodeSpec> =
        SegmentStaggerOrdering.flattenSlideNodes(slides.single { it.id == slideId }.nodes).map { it.node }

    private fun DeckDocument.startOf(slideId: String, nodeId: String, beat: Int): Int =
        SegmentPlanner.planSegment(this, slideId, beat).tracks.first { it.nodeId == nodeId }.startMs

    @Test
    fun `an animation still waits for the same one when a later one joins its step`() {
        // The file can list a later step first.
        for (builds in listOf(arrayOf<Build>(enter(1), pulse(3)), arrayOf<Build>(pulse(3), enter(1)))) {
            val doc = deck(2, box("first", *builds), box("second", enter(1, after = "first")))
            assertEquals(300, doc.startOf("s", "second", beat = 1))
            val pasted = doc.pasted()
            val (first, second) = pasted.nodesOn("t")
            assertEquals(300, pasted.startOf("t", second.id, beat = 1))
            assertEquals(listOf("b1", null), first.builds.map { it.id })
            assertEquals("${first.id}#b1", second.builds.single().after)
        }
    }

    @Test
    fun `it takes the id that the animation already has, also inside a group`() {
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(0.0, 0.0, 400.0, 400.0),
            stack = ContainerPayload(children = listOf(box("first", enter(1, id = "in"), pulse(2)))),
        )
        val pasted = deck(2, box("second", enter(1, after = "first")), group).pasted()
        val nodes = pasted.nodesOn("t")
        val first = nodes.single { it.builds.size == 2 }
        val second = nodes.single { it.builds.size == 1 }
        assertEquals(listOf("in", null), first.builds.map { it.id })
        assertEquals("${first.id}#in", second.builds.single().after)
        assertEquals(300, pasted.startOf("t", second.id, beat = 1))
    }

    @Test
    fun `an animation that waited for nothing does not start to wait`() {
        val fade = Build.Change(beat = 0, set = buildJsonObject { put("opacity", 0.5) })
        // A change on the first step does not play, so nothing waits for it.
        val doc = deck(1, box("first", fade, enter(2)), box("second", enter(0, after = "first")))
        assertEquals(0, doc.startOf("s", "second", beat = 0))
        val pasted = doc.pasted()
        val second = pasted.nodesOn("t").last()
        assertEquals(0, pasted.startOf("t", second.id, beat = 0))
        assertEquals(null, second.builds.single().after)
    }

    @Test
    fun `no ids are added when nothing joins the step`() {
        val exit = Build.Exit(beat = 3, effect = "dissolve", durationMs = 300)
        val cases = listOf(
            // There is room for every step.
            deck(4, box("first", enter(1), pulse(3)), box("second", enter(1, after = "first"))),
            // The late build-out goes, because the element builds in on the last step.
            deck(2, box("first", enter(1), exit), box("second", enter(1, after = "first"))),
            // The later one joins another step than the one where the second element waits.
            deck(3, box("first", enter(1), pulse(3)), box("second", enter(1, after = "first"))),
        )
        for (doc in cases) {
            val (first, second) = doc.pasted().nodesOn("t")
            assertEquals(listOf<String?>(null), first.builds.map { it.id }.distinct())
            assertEquals(first.id, second.builds.single().after)
        }
    }

    @Test
    fun `a duplicated slide keeps its waits as they are`() {
        val doc = deck(1, box("first", enter(1), pulse(3)), box("second", enter(1, after = "first")))
        val (copied, slideId) = DeckSlideEdits.duplicateSlide(doc, "s")
        val (first, second) = copied.nodesOn(slideId)
        assertEquals(listOf<String?>(null, null), first.builds.map { it.id })
        assertEquals(first.id, second.builds.single().after)
        assertEquals(300, copied.startOf(slideId, second.id, beat = 1))
    }
}
