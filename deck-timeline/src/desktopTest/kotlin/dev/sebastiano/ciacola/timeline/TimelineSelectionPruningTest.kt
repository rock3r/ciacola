package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckStructureEdits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Undo and Redo never leave the timeline selection on a track, loop or header that no longer
 * exists, and pruning never touches the stage selection.
 */
class TimelineSelectionPruningTest {

    private fun controller(): DocumentTimelineController = TimelineFixtures.controller().apply {
        refreshSnapshot()
        updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
    }

    private fun DocumentTimelineController.slideRows(): List<String> =
        filterTracksForScope(snapshot, TimelineTrackFilterMode.CurrentSlide, 0, "").map { it.trackId }

    private fun DocumentTimelineController.addExitToProse(): String {
        val before = snapshot.trackRefsByTrackId.keys
        assertTrue(addBuild("s001", "s1:prose", Build.Exit(beat = 1, effect = "dissolve", durationMs = 200)))
        refreshSnapshot()
        return (snapshot.trackRefsByTrackId.keys - before).single()
    }

    @Test
    fun `undoing an added animation clears a selection on its track`() {
        val controller = controller()
        val added = controller.addExitToProse()
        assertEquals(added, (controller.selection as? DocumentTimelineSelection.Track)?.trackId, "Add selects the new track")
        var stageNotified = false
        controller.onSelectedNodeChanged = { stageNotified = true }

        controller.performUndo()

        assertFalse(added in controller.snapshot.trackRefsByTrackId, "Undo removes the track")
        assertEquals(DocumentTimelineSelection.None, controller.selection)
        assertTrue(controller.selectedTrackIds.isEmpty())
        assertFalse(stageNotified, "pruning leaves the stage selection to the stage")
    }

    @Test
    fun `undo drops only the removed row from a multi-row selection`() {
        val controller = controller()
        val added = controller.addExitToProse()
        val rows = controller.slideRows()
        assertTrue(added in rows && rows.size >= 3, "the new row shows on the slide: $rows")
        assertTrue(controller.selectAllTracks(rows))
        controller.onSelectedNodesChanged = { _, _ -> }
        assertEquals(rows.toSet(), controller.selectedTrackIds.toSet())

        controller.performUndo()

        assertEquals(rows - added, controller.selectedTrackIds)
        assertTrue(controller.selectedTrackIds.all { it in controller.snapshot.trackRefsByTrackId })
    }

    @Test
    fun `Redo that removes a selected track clears the selection`() {
        val controller = controller()
        val asideRow = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:aside" }.trackId
        assertTrue(controller.deleteBuild("s001", "s1:aside", 0))
        controller.refreshSnapshot()
        controller.performUndo()
        controller.selectRow(asideRow)
        assertIs<DocumentTimelineSelection.Track>(controller.selection)

        controller.performRedo()

        assertFalse(asideRow in controller.snapshot.trackRefsByTrackId, "Redo deletes the animation again")
        assertEquals(DocumentTimelineSelection.None, controller.selection)
    }

    @Test
    fun `undoing an inserted Build Step clears its header selection`() {
        val controller = controller()
        assertTrue(controller.insertBeat("s001", 2))
        controller.refreshSnapshot()
        controller.selectBeatHeader("s001", 2)

        controller.performUndo()

        assertEquals(DocumentTimelineSelection.None, controller.selection)
    }

    private fun DocumentTimelineController.stepCount() = store.document.slides.first { it.id == "s001" }.beats.size

    /** Slide s001 with one more step at the end, and the index of that step. */
    private fun controllerWithLastStep(): Pair<DocumentTimelineController, Int> {
        val controller = controller()
        assertTrue(controller.insertBeat("s001", controller.stepCount()))
        return controller to controller.stepCount() - 1
    }

    @Test
    fun `deleting the last Build Step selects the one before it`() {
        val (controller, last) = controllerWithLastStep()
        controller.selectBeatHeader("s001", last)

        assertTrue(controller.deleteBeat("s001", last))

        assertEquals(DocumentTimelineSelection.BeatHeader("s001", last - 1), controller.selection)
    }

    @Test
    fun `deleting an earlier Build Step keeps the selection on the same step`() {
        val (controller, last) = controllerWithLastStep()
        controller.selectBeatHeader("s001", last)

        assertTrue(controller.deleteBeat("s001", 1))

        assertEquals(DocumentTimelineSelection.BeatHeader("s001", last - 1), controller.selection)
    }

    @Test
    fun `deleting a Build Step in the middle selects the next one, which takes its place`() {
        val (controller, _) = controllerWithLastStep()
        controller.selectBeatHeader("s001", 1)

        assertTrue(controller.deleteBeat("s001", 1))

        assertEquals(DocumentTimelineSelection.BeatHeader("s001", 1), controller.selection)
    }

    @Test
    fun `an edit from elsewhere that removes the selected Build Step clears the selection`() {
        val (controller, last) = controllerWithLastStep()
        controller.selectBeatHeader("s001", last)

        assertTrue(controller.store.edit("Delete step") { DeckStructureEdits.deleteBeat(it, "s001", last, DeckSpecimenRegistry.Empty) })
        controller.refreshSnapshot()

        assertEquals(DocumentTimelineSelection.None, controller.selection)
    }

    /** Slide s001 with a step in front of its last one, which has a note, and the index of that last step. */
    private fun controllerWithNotedStep(): Pair<DocumentTimelineController, Int> {
        val (controller, last) = controllerWithLastStep()
        assertTrue(controller.store.edit("Note") { it.withNote(last, "last") })
        controller.refreshSnapshot()
        controller.selectBeatHeader("s001", last)
        return controller to last
    }

    private fun DeckDocument.withNote(step: Int, note: String): DeckDocument = copy(
        slides = slides.map { slide ->
            if (slide.id != "s001") slide else slide.copy(beats = slide.beats.mapIndexed { i, b -> if (i == step) b.copy(notes = note) else b })
        },
    )

    private fun DocumentTimelineController.selectedNote(): String? {
        val header = assertIs<DocumentTimelineSelection.BeatHeader>(selection)
        return store.document.slides.first { it.id == header.slideId }.beats[header.beatIndex].notes
    }

    private fun DocumentTimelineController.reload(change: (DeckDocument) -> DeckDocument) {
        store.applyExternalChange(change(store.document))
        refreshSnapshot()
    }

    @Test
    fun `a reload that adds a Build Step in front keeps the selection on the same step`() {
        val (controller, last) = controllerWithNotedStep()

        controller.reload { DeckStructureEdits.insertBeat(it, "s001", 1, DeckSpecimenRegistry.Empty) }

        assertEquals(DocumentTimelineSelection.BeatHeader("s001", last + 1), controller.selection)
        assertEquals("last", controller.selectedNote())
    }

    @Test
    fun `a reload that removes an earlier Build Step keeps the selection on the same step`() {
        val controller = controllerWithNotedStep().let { (controller, last) ->
            assertTrue(controller.insertBeat("s001", last + 1))
            controller.selectBeatHeader("s001", last)
            controller
        }

        controller.reload { DeckStructureEdits.deleteBeat(it, "s001", 1, DeckSpecimenRegistry.Empty) }

        assertEquals("last", controller.selectedNote())
    }

    @Test
    fun `undoing the deletion of an earlier Build Step keeps the selection on the same step`() {
        val (controller, last) = controllerWithNotedStep()
        assertTrue(controller.deleteBeat("s001", 1))
        assertEquals(DocumentTimelineSelection.BeatHeader("s001", last - 1), controller.selection)

        controller.performUndo()

        assertEquals(DocumentTimelineSelection.BeatHeader("s001", last), controller.selection)
    }

    @Test
    fun `a reload that removes the selected Build Step does not select the next one`() {
        val (controller, last) = controllerWithNotedStep()
        assertTrue(controller.insertBeat("s001", last + 1))
        controller.selectBeatHeader("s001", last)

        controller.reload { doc ->
            DeckStructureEdits.deleteBeat(doc.withNote(last + 1, "next").withNote(last, ""), "s001", last, DeckSpecimenRegistry.Empty)
        }

        assertEquals(DocumentTimelineSelection.None, controller.selection)
    }

    @Test
    fun `a reload that changes the steps in place keeps the selected number`() {
        val (controller, last) = controllerWithNotedStep()
        controller.reload { it.withNote(last, "").withNote(last - 1, "last") }
        assertEquals(DocumentTimelineSelection.BeatHeader("s001", last), controller.selection)
    }

    @Test
    fun `pruning keeps a selection that still exists`() {
        val controller = controller()
        val row = controller.slideRows().first()
        controller.selectRow(row)
        val before = controller.selection

        assertFalse(controller.pruneMissingSelection())
        assertEquals(before, controller.selection)
    }

    // Three animations of one element on one Build Step, told apart by their effect.
    private val enter = Build.Enter(beat = 1, effect = "fadeMove", durationMs = 300)
    private val pulse = Build.Emphasis(beat = 1, effect = "pulse", durationMs = 250)
    private val exit = Build.Exit(beat = 1, effect = "dissolve", durationMs = 200)

    private fun deckWith(vararg builds: Build): DeckDocument {
        val deck = TimelineFixtures.deck()
        return deck.copy(
            slides = deck.slides.map { slide ->
                slide.copy(nodes = slide.nodes.map { if (it.id == "s1:prose") it.copy(builds = builds.toList()) else it })
            },
        )
    }

    private fun controllerWith(vararg builds: Build): DocumentTimelineController =
        TimelineFixtures.controller(deckWith(*builds)).apply {
            refreshSnapshot()
            updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        }

    private fun DocumentTimelineController.proseBuilds(): List<Build> =
        store.document.slides.first().nodes.first { it.id == "s1:prose" }.builds

    private fun DocumentTimelineController.proseRow(index: Int): String =
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == "s1:prose" && it.buildIndex == index }.trackId

    /** The effects of the selected animations, read from the document as Delete does. */
    private fun DocumentTimelineController.selectedEffects(): List<String> =
        selectedTrackIds.map { id ->
            val ref = assertIs<DocumentTimelineTrackRef.SlideBuildTrack>(snapshot.trackRefsByTrackId[id])
            when (val build = proseBuilds()[ref.buildIndex]) {
                is Build.Enter -> build.effect
                is Build.Emphasis -> build.effect
                is Build.Exit -> build.effect
                else -> error("unexpected build")
            }
        }

    @Test
    fun `deleting another animation keeps the selected one`() {
        val controller = controllerWith(enter, pulse, exit)
        controller.selectRow(controller.proseRow(2))
        var stageNotified = false
        controller.onSelectedNodeChanged = { stageNotified = true }

        assertTrue(controller.deleteBuild("s001", "s1:prose", 1))
        assertEquals(listOf(enter, exit), controller.proseBuilds())
        assertEquals(listOf("dissolve"), controller.selectedEffects())

        assertTrue(controller.deleteBuild("s001", "s1:aside", 0), "an animation of another element")
        assertEquals(listOf("dissolve"), controller.selectedEffects())
        assertFalse(stageNotified, "the stage selection stays")
    }

    @Test
    fun `deleting the selected animation selects another one of its element`() {
        val controller = controllerWith(enter, pulse, exit)
        controller.selectRow(controller.proseRow(2))
        assertTrue(controller.deleteBuild("s001", "s1:prose", 2))
        assertEquals(listOf(enter, pulse), controller.proseBuilds())
        assertEquals(1, controller.selectedEffects().size)
    }

    @Test
    fun `undoing a deletion keeps the selection on the animation the author picked`() {
        val controller = controllerWith(enter, pulse, exit)
        assertTrue(controller.deleteBuild("s001", "s1:prose", 0))
        controller.selectRow(controller.proseRow(1))
        assertEquals(listOf("dissolve"), controller.selectedEffects())
        var stageNotified = false
        controller.onSelectedNodeChanged = { stageNotified = true }

        controller.performUndo()

        assertEquals(listOf("dissolve"), controller.selectedEffects())
        assertFalse(stageNotified, "following the animation leaves the stage selection alone")
        assertTrue(controller.deleteSelectedBuilds())
        assertEquals(listOf(enter, pulse), controller.proseBuilds(), "Delete removes the selected animation")
    }

    @Test
    fun `redoing a deletion keeps the selection on the same animation`() {
        val controller = controllerWith(enter, pulse, exit)
        assertTrue(controller.deleteBuild("s001", "s1:prose", 0))
        controller.performUndo()
        controller.selectRow(controller.proseRow(1))
        assertEquals(listOf("pulse"), controller.selectedEffects())

        controller.performRedo()

        assertEquals(listOf(pulse, exit), controller.proseBuilds())
        assertEquals(listOf("pulse"), controller.selectedEffects())
    }

    @Test
    fun `undoing a reorder keeps the selection on the moved animation`() {
        val spin = pulse.copy(effect = "spin")
        val shake = pulse.copy(effect = "shake")
        val controller = controllerWith(pulse, spin, shake)
        assertTrue(controller.moveBuild("s001", "s1:prose", fromIndex = 2, toIndex = 0))
        assertEquals(listOf("shake"), controller.selectedEffects(), "the reorder selects the animation it moved")

        controller.performUndo()

        assertEquals(listOf(pulse, spin, shake), controller.proseBuilds())
        assertEquals(listOf("shake"), controller.selectedEffects())
    }

    @Test
    fun `a reload that adds an animation in front keeps the selection on the same ones`() {
        val controller = controllerWith(pulse, exit)
        controller.selectRow(controller.proseRow(1))

        controller.store.applyExternalChange(deckWith(enter, pulse, exit))
        controller.refreshSnapshot()

        assertEquals(listOf("dissolve"), controller.selectedEffects())
    }

    @Test
    fun `a reload that adds a Build Step in front keeps the selection on the same animation`() {
        val controller = controllerWith(pulse, exit)
        controller.selectRow(controller.proseRow(1))

        controller.reload { DeckStructureEdits.insertBeat(it, "s001", 1, DeckSpecimenRegistry.Empty) }

        assertEquals(listOf("dissolve"), controller.selectedEffects())
    }

    @Test
    fun `a reload moves every row of a multi-row selection`() {
        val controller = controllerWith(pulse, exit)
        assertTrue(controller.selectAllTracks(listOf(controller.proseRow(0), controller.proseRow(1))))

        controller.store.applyExternalChange(deckWith(enter, pulse, exit))
        controller.refreshSnapshot()

        assertEquals(setOf("pulse", "dissolve"), controller.selectedEffects().toSet())
    }

    @Test
    fun `a reload that removes the selected animation does not select the next one`() {
        val controller = controllerWith(enter, pulse, exit)
        controller.selectRow(controller.proseRow(0))

        controller.store.applyExternalChange(deckWith(pulse, exit))
        controller.refreshSnapshot()

        assertEquals(DocumentTimelineSelection.None, controller.selection)
    }

    /** The deck of the fixture with its slides in the order of [ids]. */
    private fun deckInOrder(vararg ids: String): DeckDocument =
        TimelineFixtures.deck().let { deck -> deck.copy(slides = ids.map { id -> deck.slides.single { it.id == id } }) }

    @Test
    fun `a reload that parts two slides clears the selection of their transition`() {
        val controller = controller()
        controller.selectTransitionHeader("s001", "s002")
        controller.store.applyExternalChange(deckInOrder("s002", "s001", "s003"))
        controller.refreshSnapshot()
        assertEquals(DocumentTimelineSelection.None, controller.selection)
    }

    @Test
    fun `an undo that parts two slides clears the selection of their transition`() {
        val controller = controller()
        assertTrue(controller.store.edit("Move slide") { deckInOrder("s002", "s001", "s003") })
        controller.refreshSnapshot()
        controller.selectTransitionHeader("s001", "s003")
        controller.performUndo()
        assertEquals(DocumentTimelineSelection.None, controller.selection)
    }

    @Test
    fun `a change elsewhere keeps the selected transition`() {
        val controller = controller()
        controller.selectTransitionHeader("s001", "s002")
        val selected = controller.selection
        val renamed = TimelineFixtures.deck().let { deck -> deck.copy(slides = deck.slides.map { it.copy(title = "New ${it.id}") }) }
        controller.store.applyExternalChange(renamed)
        controller.refreshSnapshot()
        assertEquals(selected, controller.selection)
    }

    @Test
    fun `an edit that makes two animations equal keeps each one in its place`() {
        val slow = pulse.copy(durationMs = 900)
        assertEquals(listOf(0, 1), matchBuilds(listOf(slow, pulse), listOf(pulse, pulse)).toList())
        assertEquals(listOf(1, 2), matchBuilds(listOf(pulse, exit), listOf(enter, pulse, exit)).toList())
        assertEquals(listOf(-1, 0), matchBuilds(listOf(enter, pulse), listOf(pulse)).toList())
    }

    @Test
    fun `a reload that edits several animations in place keeps the selection in its place`() {
        val controller = controllerWith(pulse.copy(durationMs = 100), pulse.copy(durationMs = 200))
        controller.selectRow(controller.proseRow(1))
        val row = controller.selectedTrackIds

        controller.store.applyExternalChange(deckWith(pulse.copy(durationMs = 200), pulse.copy(durationMs = 300)))
        controller.refreshSnapshot()

        assertEquals(row, controller.selectedTrackIds)
        assertEquals(controller.proseRow(1), controller.selectedTrackIds.single())
    }

    @Test
    fun `builds on every step stay matched when a Build Step is inserted before them`() {
        val each = listOf(pulse, pulse.copy(beat = 2), pulse.copy(beat = 3))
        assertEquals(listOf(0, 1, 2), matchBuilds(each, each.map { it.copy(beat = it.beat + 1) }).toList())
        val moves = listOf(100, 200).map { pulse.copy(durationMs = it) }
        assertEquals(listOf(1, 0), matchBuilds(moves, moves.reversed()).toList(), "a reorder is still followed")
        assertEquals(
            listOf(1, 0),
            matchBuilds(moves, moves.reversed().map { it.copy(beat = 2) }).toList(),
            "also when it moved to another step",
        )
        assertEquals(listOf(-1, 0, 1), matchBuilds(listOf(enter, pulse, exit), listOf(pulse, exit, enter.copy(effect = "rise"))).toList())
    }
}
