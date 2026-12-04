package dev.sebastiano.ciacola.studio

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineSelection
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.timeline.hasMultiRowSelection
import dev.sebastiano.ciacola.timeline.selectRow
import dev.sebastiano.ciacola.timeline.selectedTrackIds
import dev.sebastiano.ciacola.timeline.toggleTrackInSelection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** Several selected timeline rows stay in step with the stage selection in both directions. */
@OptIn(ExperimentalTestApi::class)
class TimelineMultiRowStageSyncTest {

    private class Fixture(
        val workspace: StudioWorkspaceController,
        val slideId: String,
        val rowA: DocumentTimelineTrackRef.SlideBuildTrack,
        val rowB: DocumentTimelineTrackRef.SlideBuildTrack,
        val wholeSlideTransition: DocumentTimelineTrackRef.TransitionTrackBar,
    )

    private fun fixture(): Fixture {
        val store = DeckDocumentStore(loadFoundationTestDocument(), initialLoad = DeckLoadState.Loaded)
        val timeline = DocumentTimelineController(store)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = timeline,
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
        val refs = timeline.snapshot.trackRefsByTrackId.values
        val transitions = refs.filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
            .filter { it.nodeId.startsWith("@transition") }
        for (transition in transitions) {
            val builds = refs.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                .filter { it.slideId == transition.fromSlideId }
                .distinctBy { it.nodeId }
            if (builds.size >= 2) {
                return Fixture(workspace, transition.fromSlideId, builds[0], builds[1], transition)
            }
        }
        fail("The foundation deck needs a slide with two animated elements and a whole-slide transition")
    }

    private fun Fixture.selectBothRows() {
        val timeline = workspace.timelineController
        val ordered = listOf(rowA.trackId, rowB.trackId)
        timeline.selectRow(rowA.trackId)
        timeline.toggleTrackInSelection(rowB.trackId, ordered)
        assertTrue(timeline.hasMultiRowSelection)
        assertEquals(setOf(rowA.nodeId, rowB.nodeId), workspace.elementController.selectedNodeIds)
        assertEquals(rowB.nodeId, workspace.elementController.selectedNodeId)
    }

    private fun Fixture.prepare() {
        workspace.elementController.selectLocation(slideId, 0)
        workspace.timelineController.updatePresentedLocation(
            slideId = slideId,
            sceneIndex = workspace.timelineController.currentPresentedSceneIndex,
            beatIndex = 0,
        )
    }

    @Test
    fun `selecting only the primary element on stage collapses several rows to one`() = runComposeUiTest {
        val f = fixture()
        f.prepare()
        setContent { StudioSelectionSyncEffect(f.workspace, f.slideId, 0) }
        waitForIdle()
        f.selectBothRows()
        waitForIdle()
        // The stage confirms the same two elements: the rows stay selected.
        assertTrue(f.workspace.timelineController.hasMultiRowSelection)

        // A plain click on the primary element keeps the primary, so only the set changes.
        f.workspace.elementController.selectNode(f.rowB.nodeId)
        waitForIdle()

        val timeline = f.workspace.timelineController
        assertFalse(timeline.hasMultiRowSelection)
        assertEquals(1, timeline.selectedTrackIds.size)
        val ref = assertNotNull(timeline.selectedTrackRef()) as DocumentTimelineTrackRef.SlideBuildTrack
        assertEquals(f.rowB.nodeId, ref.nodeId)
    }

    @Test
    fun `selecting a whole-slide transition row after several rows clears the stage`() = runComposeUiTest {
        val f = fixture()
        f.prepare()
        setContent { StudioSelectionSyncEffect(f.workspace, f.slideId, 0) }
        waitForIdle()
        f.selectBothRows()
        waitForIdle()

        f.workspace.timelineController.selectRow(f.wholeSlideTransition.trackId)
        waitForIdle()

        val element = f.workspace.elementController
        assertTrue(element.selectedNodeIds.isEmpty())
        assertNull(element.selectedNodeId)
        val selection = f.workspace.timelineController.selection
        assertTrue(selection is DocumentTimelineSelection.Track && selection.trackId == f.wholeSlideTransition.trackId)
    }
}
