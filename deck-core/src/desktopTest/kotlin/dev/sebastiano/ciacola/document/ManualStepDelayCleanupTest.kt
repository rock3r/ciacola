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

    /** A chart of three bars that enters one bar per step from step 1, with a manual delay on step 2. */
    private fun chartDeck(vararg more: Build): DeckDocument {
        val chart = NodeSpec(
            id = "c",
            frame = FrameSpec(0.0, 0.0, 800.0, 450.0),
            chart = ChartPayload(type = ChartType.Bar, categories = listOf("A", "B", "C"), series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0)))),
            builds = listOf(Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Set, perBeat = true, durationMs = 300)) + more,
        )
        val beats = List(4) { if (it == 2) BeatSpec(stagger = Stagger(manual = mapOf("c" to 400))) else BeatSpec() }
        return DeckDocument(id = "chart-delays", slides = listOf(SlideSpec(id = "s", beats = beats, nodes = listOf(chart))))
    }

    @Test
    fun `the delay stays while a chart still enters piece by piece on the step`() {
        val doc = chartDeck(Build.Emphasis(beat = 2, effect = "pulse", durationMs = 200))
        val deleted = DeckStructureEdits.deleteBuild(doc, "s", "c", 1)
        assertEquals(mapOf("c" to 400), deleted.slides.single().beats[2].stagger?.manual)
        assertEquals(400, SegmentPlanner.planSegment(deleted, "s", beat = 2).tracks.single { it.nodeId == "c" }.startMs)
    }

    @Test
    fun `deleting a piece by piece enter drops the delays of the later steps too`() {
        assertNull(DeckStructureEdits.deleteBuild(chartDeck(), "s", "c", 0).slides.single().beats[2].stagger)
    }
}
