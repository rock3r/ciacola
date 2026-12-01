package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Removing an animation is visible, keeps the element selected, and the menus offer adding too (#170). */
@OptIn(ExperimentalTestApi::class)
class TimelineRemoveAnimationTest {

    private fun proseController(): Pair<DocumentTimelineController, DocumentTimelineTrackRef.SlideBuildTrack> {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", "s1:prose")
        return controller to controller.selectedTrackRef() as DocumentTimelineTrackRef.SlideBuildTrack
    }

    private fun DocumentTimelineController.buildCount(ref: DocumentTimelineTrackRef.SlideBuildTrack) =
        store.document.slides.first { it.id == ref.slideId }.nodes.first { it.id == ref.nodeId }.builds.size

    private fun List<CiacolaContextMenuEntry>.labels() =
        map { (it as? CiacolaContextMenuEntry.Action)?.label ?: "—" }

    private fun List<CiacolaContextMenuEntry>.action(label: String) =
        filterIsInstance<CiacolaContextMenuEntry.Action>().single { it.label == label }

    @Test
    fun `a build row's menu adds, duplicates and deletes, and deleting keeps the element`() {
        val (controller, ref) = proseController()
        val added = mutableListOf<String>()
        controller.onAddAnimationRequest = { added += it }

        val entries = trackRowMenuEntries(controller, ref, rawId = "id")
        assertEquals(listOf("Add Animation…", "Duplicate", "—", "Delete", "—", "Copy ID"), entries.labels())
        assertNotNull(entries.action("Add Animation…").shortcutHint)
        assertNotNull(entries.action("Delete").shortcutHint)

        entries.action("Add Animation…").onClick()
        assertEquals(listOf(ref.nodeId), added)

        val before = controller.buildCount(ref)
        entries.action("Delete").onClick()
        assertEquals(before - 1, controller.buildCount(ref))
        assertEquals(ref.nodeId, controller.highlightedNodeId, "the element stays selected")
    }

    @Test
    fun `without the Studio hook the row menu leaves Add Animation out`() {
        val (controller, ref) = proseController()
        assertEquals(listOf("Duplicate", "—", "Delete", "—", "Copy ID"), trackRowMenuEntries(controller, ref, "id").labels())
    }

    @Test
    fun `the first beat tick offers adding a beat, later ticks deleting too`() {
        val (controller, ref) = proseController()
        val beats = { controller.store.document.slides.first { it.id == ref.slideId }.beats.size }
        val first = beatTickMenuEntries(controller, ref.slideId, beatIndex = 0)
        assertEquals(listOf("Add Build Step After"), first.labels())
        val before = beats()
        first.action("Add Build Step After").onClick()
        assertEquals(before + 1, beats())
        assertEquals(listOf("Add Build Step After", "—", "Delete Build Step"), beatTickMenuEntries(controller, ref.slideId, beatIndex = 1).labels())
    }

    @Test
    fun `the remove button on an animation row deletes it and keeps the element`() = runComposeUiTest {
        val (controller, ref) = proseController()
        var lastNotified: String? = ref.nodeId
        controller.onSelectedNodeChanged = { lastNotified = it }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 840.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        val before = controller.buildCount(ref)
        onNodeWithTag("ciacola-animate-build-row-remove-${ref.buildIndex}", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(before - 1, controller.buildCount(ref))
        assertEquals(ref.nodeId, controller.highlightedNodeId)
        assertEquals(ref.nodeId, lastNotified, "the stage selection is never cleared")
    }

    @Test
    fun `a read-only deck offers no editing in either menu`() {
        val (_, ref) = proseController()
        val controller = DocumentTimelineController(
            store = DeckDocumentStore(
                TimelineFixtures.deck(),
                initialLoad = DeckLoadState.Loaded,
                initialSync = SyncState.ReadOnly("Read-only fixture"),
            ),
            specimens = TimelineFixtures.specimens(),
        )
        assertNull(trackRowMenuEntries(controller, ref, "id").filterIsInstance<CiacolaContextMenuEntry.Action>().firstOrNull { it.label == "Delete" })
        assertEquals(emptyList(), beatTickMenuEntries(controller, ref.slideId, 1))
    }
}
