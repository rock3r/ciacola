package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A step's manual delays name elements that animate on it, so they go with the element's last animation there. */
class ManualStepDelayCleanupTest {

    private fun box(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private val enter = Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)

    private fun deck(stagger: Stagger, vararg nodes: NodeSpec) = DeckDocument(
        id = "step-delays",
        slides = listOf(SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec(stagger = stagger)), nodes = nodes.toList())),
    )

    private val DeckDocument.stepStagger get() = slides.single().beats[1].stagger

    @Test
    fun `a new animation does not start at the deleted one's manual delay`() {
        val doc = deck(Stagger(manual = mapOf("one" to 400)), box("one", enter), box("two", enter))
        assertEquals(400, SegmentPlanner.planSegment(doc, "s", beat = 1).tracks.single { it.nodeId == "one" }.startMs)

        val deleted = DeckStructureEdits.deleteBuild(doc, "s", "one", 0)
        assertNull(deleted.stepStagger, "nothing is left of the stagger")
        val added = DeckStructureEdits.addBuild(deleted, "s", "one", enter)
        assertEquals(0, SegmentPlanner.planSegment(added, "s", beat = 1).tracks.single { it.nodeId == "one" }.startMs)
    }

    @Test
    fun `the delay stays while the element still animates on the step`() {
        val pulse = Build.Emphasis(beat = 1, effect = "pulse", durationMs = 200)
        val doc = deck(Stagger(manual = mapOf("one" to 400)), box("one", enter, pulse))
        assertEquals(mapOf("one" to 400), DeckStructureEdits.deleteBuild(doc, "s", "one", 1).stepStagger?.manual)
    }

    @Test
    fun `deleting an element drops its manual delay and keeps the others`() {
        val doc = deck(Stagger(ms = 50, manual = mapOf("one" to 400, "two" to 90)), box("one", enter), box("two", enter))
        val deleted = DeckStructureEdits.deleteNode(doc, "s", "one", removeReferences = true)
        assertEquals(Stagger(ms = 50, manual = mapOf("two" to 90)), deleted.stepStagger)
    }
}
