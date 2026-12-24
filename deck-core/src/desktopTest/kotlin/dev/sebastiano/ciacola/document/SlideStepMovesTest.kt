package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Where steps and builds go in the edits that Studio makes. All steps are empty, so only the edit tells them apart. */
class SlideStepMovesTest {

    private fun box(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 80.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun enter(beat: Int) = Build.Enter(beat = beat, effect = "dissolve", durationMs = 300)
    private fun pulse(beat: Int) = Build.Emphasis(beat = beat, effect = "pulse", durationMs = 200)

    private fun deck(vararg nodes: NodeSpec) =
        DeckDocument(id = "moves", slides = listOf(SlideSpec(id = "s", beats = List(3) { BeatSpec() }, nodes = nodes.toList())))

    private fun steps(before: DeckDocument, after: DeckDocument) = SlideStepMoves.steps(before.slides.single(), after.slides.single())

    private fun place(before: DeckDocument, after: DeckDocument, nodeId: String, index: Int) =
        SlideStepMoves.buildPlace(before.slides.single(), after.slides.single(), nodeId, index)

    @Test
    fun `an added step moves only the steps behind it`() {
        val before = deck()
        val expected = listOf(listOf(1, 2, 3), listOf(0, 2, 3), listOf(0, 1, 3), listOf(0, 1, 2))
        assertEquals(expected, (0..3).map { steps(before, DeckStructureEdits.insertBeat(before, "s", it)) })
    }

    @Test
    fun `a deleted step gives the step before it`() {
        val before = deck()
        assertEquals(listOf(0, 0, 1), steps(before, DeckStructureEdits.deleteBeat(before, "s", 1)))
        assertEquals(listOf(0, 1, 1), steps(before, DeckStructureEdits.deleteBeat(before, "s", 2)))
    }

    @Test
    fun `an added step that is taken back gives the step before it`() {
        val before = deck()
        assertEquals(listOf(0, 0, 1, 2), steps(DeckStructureEdits.insertBeat(before, "s", 1), before))
    }

    @Test
    fun `a split step stays the first part and its build goes to the second`() {
        val plain = deck(box("a", enter(1), pulse(2)), box("b", enter(1)))
        // With an auto-advance the split changes the step itself too, and not only the list.
        val auto = plain.copy(
            slides = plain.slides.map { it.copy(beats = listOf(BeatSpec(), BeatSpec(autoAdvanceMs = 500), BeatSpec())) },
        )
        for (before in listOf(plain, auto)) {
            val after = BuildStartEdits.setStart(before, "s", "b", 0, BuildStart.OnClick)
            assertEquals(listOf(0, 1, 3), steps(before, after))
            assertEquals(SlideStepMoves.BuildPlace(0, 1), place(before, after, "a", 0))
            assertEquals(SlideStepMoves.BuildPlace(1, 3), place(before, after, "a", 1))
            assertEquals(SlideStepMoves.BuildPlace(0, 2), place(before, after, "b", 0))
        }
    }

    @Test
    fun `a build keeps its place when others of its element go or change order`() {
        val before = deck(box("a", pulse(2), enter(1)))
        // The merge puts the builds of the step before first.
        val merged = DeckStructureEdits.deleteBeat(before, "s", 2)
        assertEquals(SlideStepMoves.BuildPlace(1, 1), place(before, merged, "a", 0))
        assertEquals(SlideStepMoves.BuildPlace(0, 1), place(before, merged, "a", 1))

        val without = DeckStructureEdits.deleteBuild(before, "s", "a", 0)
        assertEquals(SlideStepMoves.BuildPlace(null, null), place(before, without, "a", 0))
        assertEquals(SlideStepMoves.BuildPlace(0, 1), place(before, without, "a", 1))
    }

    @Test
    fun `of two equal builds the one that stays keeps its comments`() {
        val twins = DeckStructureEdits.duplicateBuild(deck(box("a", pulse(1))), "s", "a", 0)
        for (gone in 0..1) {
            val after = DeckStructureEdits.deleteBuild(twins, "s", "a", gone)
            assertEquals(SlideStepMoves.BuildPlace(null, null), place(twins, after, "a", gone), "build $gone is deleted")
            assertEquals(SlideStepMoves.BuildPlace(0, 1), place(twins, after, "a", 1 - gone), "the other one stays")
        }
    }

    @Test
    fun `an equal build does not take the place of one with an id`() {
        val before = deck(box("a", pulse(1), pulse(1).copy(id = "kept")))
        // The edit makes a new object of the build with the id, as a change of step does.
        val after = deck(box("a", pulse(1).copy(id = "kept")))
        assertEquals(SlideStepMoves.BuildPlace(null, null), place(before, after, "a", 0))
        assertEquals(SlideStepMoves.BuildPlace(0, 1), place(before, after, "a", 1))
    }

    @Test
    fun `steps that were read again cannot be told apart`() {
        val five = deck().let { doc -> doc.copy(slides = doc.slides.map { it.copy(beats = List(5) { BeatSpec() }) }) }
        assertNull(steps(deck(), five))
    }
}
