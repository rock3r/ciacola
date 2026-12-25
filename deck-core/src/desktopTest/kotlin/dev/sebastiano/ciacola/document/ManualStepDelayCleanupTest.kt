package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A step's manual delay moves the element's first animation there. It goes with that animation, and never moves another one. */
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

    private fun pulse(beat: Int = 1, durationMs: Int = 200) = Build.Emphasis(beat = beat, effect = "pulse", durationMs = durationMs)

    private fun DeckDocument.startOf(nodeId: String, beat: Int = 1) =
        SegmentPlanner.planSegment(this, "s", beat).tracks.first { it.nodeId == nodeId }.startMs

    private fun DeckDocument.manualByStep() = slides.single().beats.map { it.stagger?.manual.orEmpty() }

    @Test
    fun `the next animation does not take over the delay of the deleted one`() {
        val doc = deck(Stagger(manual = mapOf("one" to 400, "two" to 90)), box("one", enter, pulse()), box("two", enter))
        assertEquals(400, doc.startOf("one"))
        val deleted = DeckStructureEdits.deleteBuild(doc, "s", "one", 0)
        assertEquals(mapOf("two" to 90), deleted.stepStagger?.manual)
        assertEquals(listOf(0, 90), listOf("one", "two").map { deleted.startOf(it) })
    }

    @Test
    fun `an animation moved to the front does not take over the delay of the old first one`() {
        val doc = deck(Stagger(manual = mapOf("one" to 400, "two" to 90)), box("one", pulse(), pulse(durationMs = 500)), box("two", enter))
        val moved = DeckStructureEdits.moveBuild(doc, "s", "one", 0, 1)
        assertEquals(mapOf("two" to 90), moved.stepStagger?.manual)
        assertEquals(listOf(0, 90), listOf("one", "two").map { moved.startOf(it) })
    }

    @Test
    fun `a delay follows its animation when only the index changes`() {
        val doc = DeckDocument(
            id = "two-steps",
            slides = listOf(
                SlideSpec(
                    id = "s",
                    beats = listOf(BeatSpec()) + listOf(250, 400).map { BeatSpec(stagger = Stagger(manual = mapOf("one" to it))) },
                    nodes = listOf(box("one", enter, pulse(beat = 2), pulse(beat = 2, durationMs = 500))),
                ),
            ),
        )
        val none = emptyMap<String, Int>()
        fun delete(index: Int) = DeckStructureEdits.deleteBuild(doc, "s", "one", index).manualByStep()
        assertEquals(
            mapOf(
                "the enter of step 1" to listOf(none, none, mapOf("one" to 400)),
                "the first pulse of step 2" to listOf(none, mapOf("one" to 250), none),
                "the last pulse of step 2" to listOf(none, mapOf("one" to 250), mapOf("one" to 400)),
            ),
            mapOf(
                "the enter of step 1" to delete(0),
                "the first pulse of step 2" to delete(1),
                "the last pulse of step 2" to delete(2),
            ),
        )
        val moved = DeckStructureEdits.moveBuild(doc, "s", "one", 1, 2).manualByStep()
        assertEquals(listOf(none, mapOf("one" to 250), none), moved, "step 1 keeps its delay when step 2 is reordered")
    }

    @Test
    fun `an animation does not take over the delay of a chart's deleted piece by piece enter`() {
        val deleted = DeckStructureEdits.deleteBuild(chartDeck(pulse(beat = 2)), "s", "c", 0)
        assertNull(deleted.slides.single().beats[2].stagger)
        assertEquals(0, deleted.startOf("c", beat = 2))
    }

    @Test
    fun `a delay that an after kept from counting does not move the element when the after goes`() {
        val doc = deck(
            Stagger(manual = mapOf("two" to 400, "three" to 90)),
            box("one", enter),
            box("two", enter.copy(after = "one")),
            box("three", enter),
        )
        assertEquals(300, doc.startOf("two"), "it starts when the first one ends")
        val edits = mapOf(
            "delete the animation" to DeckStructureEdits.deleteBuild(doc, "s", "one", 0),
            "delete the element" to DeckStructureEdits.deleteNode(doc, "s", "one", removeReferences = true),
        )
        for ((name, edited) in edits) {
            assertEquals(mapOf("three" to 90), edited.stepStagger?.manual, name)
            assertEquals(listOf(0, 90), listOf("two", "three").map { edited.startOf(it) }, name)
        }
    }
}
