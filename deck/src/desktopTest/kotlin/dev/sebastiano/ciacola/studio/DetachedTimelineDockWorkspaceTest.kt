package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import dev.sebastiano.ciacola.loadFoundationTestDocument
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Docking the detached timeline back shows the timeline, not the Issues tab it left behind (#203). */
class DetachedTimelineDockWorkspaceTest {

    private fun detachedWithIssuesOpen(): Pair<StudioWorkspaceController, DocumentTimelineWindow> {
        val store = DeckDocumentStore(loadFoundationTestDocument(), initialLoad = DeckLoadState.Loaded)
        val timelineController = DocumentTimelineController(store)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = timelineController,
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
        val window = DocumentTimelineWindow(controller = timelineController, initialDocked = false, initialDetachedVisible = true)
        workspace.timelineWindow = window
        workspace.issuesDockOpen = true
        return workspace to window
    }

    @Test
    fun `F6 docks the timeline and selects the Timeline tab`() {
        val (workspace, window) = detachedWithIssuesOpen()
        workspace.toggleDetachedTimeline()
        assertTrue(window.dockedInStoryWindow && window.timelineExpanded && !window.detachedWindowVisible)
        assertFalse(workspace.issuesDockOpen, "the dock shows the timeline, not Issues")
    }

    @Test
    fun `the Dock button and the menu dock through the same workspace action`() {
        val (workspace, window) = detachedWithIssuesOpen()
        window.requestDockInMainWindow()
        assertTrue(window.dockedInStoryWindow && window.timelineExpanded && !window.detachedWindowVisible)
        assertFalse(workspace.issuesDockOpen, "the dock shows the timeline, not Issues")
    }
}
