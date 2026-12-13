package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.Build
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

    @Test
    fun `pruning keeps a selection that still exists`() {
        val controller = controller()
        val row = controller.slideRows().first()
        controller.selectRow(row)
        val before = controller.selection

        assertFalse(controller.pruneMissingSelection())
        assertEquals(before, controller.selection)
    }
}
