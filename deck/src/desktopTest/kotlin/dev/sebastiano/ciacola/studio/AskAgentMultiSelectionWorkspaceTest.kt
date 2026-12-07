package dev.sebastiano.ciacola.studio

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.review.allTargets
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/**
 * "Ask Agent…" with several elements selected opens one composer about all of them, and leaves the
 * stage selection as it was while the composer is open and after it closes.
 */
class AskAgentMultiSelectionWorkspaceTest {

    private class Fixture {
        val store = DeckDocumentStore(loadFoundationTestDocument(), initialLoad = DeckLoadState.Loaded)
        val element = DocumentElementInspectorController(store)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = element,
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
        val review = ReviewStageCoordinator().apply {
            var y = 0f
            val boundsById = mutableMapOf<String, Rect>()
            fallbackNodeBoundsResolver = { id -> boundsById.getOrPut(id) { Rect(100f, y, 400f, y + 50f).also { y += 100f } } }
        }
        val slide = store.document.slides.first { it.nodes.size >= 3 }
        val ids = slide.nodes.take(3).map { it.id }

        init {
            // Unconfined: the composer opens before askAgentAbout returns.
            wireAskAgent(workspace, review, CoroutineScope(Dispatchers.Unconfined)) { null }
            element.selectLocation(slide.id, 0)
        }
    }

    @Test
    fun askAgentAboutASelectionOfSeveralKeepsTheSelection() {
        val f = Fixture()
        f.element.selectNodes(linkedSetOf(f.ids[0], f.ids[1], f.ids[2]), primaryId = f.ids[1])
        val before = f.element.selectedNodeIds

        assertTrue(f.workspace.askAgentAbout())

        val pending = assertNotNull(f.review.pendingSelection)
        assertEquals(listOf(f.ids[1], f.ids[0], f.ids[2]), pending.allTargets.map { it.nodeId }, "primary first")
        assertEquals(before, f.element.selectedNodeIds, "the selection stays while the composer is open")
        assertEquals(f.ids[1], f.element.selectedNodeId)

        // Closing the composer (Esc, Cancel or a click outside) clears the pending selection.
        f.review.dismissActivePopups()
        assertNull(f.review.pendingSelection)
        assertEquals(before, f.element.selectedNodeIds, "the selection stays after the composer closes")
        assertEquals(f.ids[1], f.element.selectedNodeId)
    }

    @Test
    fun theContextMenuRequesterAsksAboutEveryElementAndOneElementStaysSingle() {
        val f = Fixture()
        assertTrue(f.workspace.reviewAgentRequester.askAboutElements(listOf(f.ids[0], f.ids[2])))
        assertEquals(listOf(f.ids[0], f.ids[2]), assertNotNull(f.review.pendingSelection).allTargets.map { it.nodeId })
        f.review.dismissActivePopups()

        f.element.selectNode(f.ids[0])
        assertTrue(f.workspace.askAgentAbout())
        val single = assertNotNull(f.review.pendingSelection)
        assertEquals(f.ids[0], single.target.nodeId)
        assertTrue(single.additionalTargets.isEmpty())
        f.review.dismissActivePopups()

        // Nothing selected: the request is about the slide.
        f.element.selectNode(null)
        assertTrue(f.workspace.reviewAgentRequester.askAbout(null))
        assertNull(assertNotNull(f.review.pendingSelection).target.nodeId)
    }
}
