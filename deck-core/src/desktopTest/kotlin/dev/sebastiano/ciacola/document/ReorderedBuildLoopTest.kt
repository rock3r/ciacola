package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals

/** Reordering the builds of an element never makes builds wait for each other. */
class ReorderedBuildLoopTest {

    private fun pulse(id: String, after: String? = null) = Build.Emphasis(beat = 1, id = id, effect = "pulse", after = after, durationMs = 300)

    private fun node(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 50.0, 50.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun deck(vararg nodes: NodeSpec) =
        DeckDocument(id = "reorder", slides = listOf(SlideSpec(id = "s", beats = List(2) { BeatSpec() }, nodes = nodes.toList())))

    private fun DeckDocument.starts(): Map<String?, Int> =
        SegmentPlanner.planSegment(this, "s", 1).tracks.associate { it.buildId to it.startMs }

    private fun DeckDocument.afters(): Map<String?, String?> =
        slides.single().nodes.flatMap { it.builds }.associate { it.id to it.after }

    private fun DeckDocument.move(from: Int, to: Int) = DeckStructureEdits.moveBuild(this, "s", "a", from, to)

    @Test
    fun `a build that would wait for itself after a reorder no longer waits`() {
        val before = deck(node("a", pulse("a1"), pulse("a2", after = "b")), node("b", pulse("b1", after = "a#a1")))
        assertEquals(mapOf<String?, Int>("a1" to 0, "b1" to 300, "a2" to 600), before.starts())

        for (moved in listOf(before.move(1, 0), before.move(0, 1))) {
            assertEquals(mapOf<String?, String?>("a2" to null, "a1" to null, "b1" to "a#a1"), moved.afters())
            assertEquals(mapOf<String?, Int>("a2" to 0, "a1" to 300, "b1" to 600), moved.starts())
        }
    }

    @Test
    fun `a reorder that makes no loop keeps what each build waits for`() {
        val before = deck(node("a", pulse("a1"), pulse("a2", after = "c")), node("b", pulse("b1", after = "a#a1")), node("c", pulse("c1")))
        assertEquals(before.afters(), before.move(1, 0).afters())
    }

    @Test
    fun `a reorder leaves a loop that was there before`() {
        val before = deck(node("a", pulse("a1"), pulse("a2", after = "b")), node("b", pulse("b1", after = "a#a2")))
        assertEquals(before.afters(), before.move(1, 0).afters())
    }
}
