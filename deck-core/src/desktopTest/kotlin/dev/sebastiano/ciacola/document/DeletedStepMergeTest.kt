package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals

/** Deleting a step moves its animations to the step before: they keep their timing, and the deck leaves the step the same way. */
class DeletedStepMergeTest {

    private fun box(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun enter(beat: Int) = Build.Enter(beat = beat, effect = "dissolve", durationMs = 300)

    private fun deck(beats: List<BeatSpec>, vararg nodes: NodeSpec) =
        DeckDocument(id = "merge", slides = listOf(SlideSpec(id = "s", beats = beats, nodes = nodes.toList())))

    private fun DeckDocument.autoAdvances() = slides.single().beats.map { it.autoAdvanceMs }

    @Test
    fun `the merged step waits for a click when the deleted one did`() {
        val doc = deck(
            listOf(BeatSpec(), BeatSpec(autoAdvanceMs = 500), BeatSpec(), BeatSpec()),
            box("a", enter(1)),
            box("b", enter(2)),
            box("c", enter(3)),
        )
        assertEquals(listOf<Int?>(null, null, null), DeckStructureEdits.deleteBeat(doc, "s", 2).autoAdvances())
    }

    @Test
    fun `the merged step advances by itself when the deleted one did`() {
        val doc = deck(
            listOf(BeatSpec(), BeatSpec(), BeatSpec(autoAdvanceMs = 0), BeatSpec()),
            box("a", enter(1)),
            box("b", enter(2)),
            box("c", enter(3)),
        )
        assertEquals(listOf(null, 0, null), DeckStructureEdits.deleteBeat(doc, "s", 2).autoAdvances())
    }

    @Test
    fun `adding an empty step and deleting it again changes nothing`() {
        val doc = deck(listOf(BeatSpec(), BeatSpec(autoAdvanceMs = 500), BeatSpec()), box("a", enter(1)), box("b", enter(2)))
        assertEquals(doc, DeckStructureEdits.deleteBeat(DeckStructureEdits.insertBeat(doc, "s", 2), "s", 2))
    }

    @Test
    fun `an animation of the deleted step keeps its manual delay`() {
        val doc = deck(
            listOf(BeatSpec(), BeatSpec(stagger = Stagger(manual = mapOf("a" to 90))), BeatSpec(stagger = Stagger(manual = mapOf("b" to 400)))),
            box("a", enter(1)),
            box("b", enter(2)),
        )
        val merged = DeckStructureEdits.deleteBeat(doc, "s", 2)
        val starts = SegmentPlanner.planSegment(merged, "s", beat = 1).tracks.associate { it.nodeId to it.startMs }
        assertEquals(mapOf("a" to 90, "b" to 400), starts)
    }

    @Test
    fun `an element that already animates on the step before keeps its start there`() {
        val pulse = Build.Emphasis(beat = 2, effect = "pulse", durationMs = 200)
        val doc = deck(
            listOf(BeatSpec(), BeatSpec(), BeatSpec(stagger = Stagger(manual = mapOf("a" to 400)))),
            box("a", enter(1), pulse),
        )
        val merged = DeckStructureEdits.deleteBeat(doc, "s", 2)
        assertEquals(0, SegmentPlanner.planSegment(merged, "s", beat = 1).tracks.first { it.nodeId == "a" }.startMs)
    }
}
