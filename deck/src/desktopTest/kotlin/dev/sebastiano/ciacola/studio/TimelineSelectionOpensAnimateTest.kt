package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import kotlin.test.Test
import kotlin.test.assertEquals

/** Clicking a timing object in the timeline opens the Animate inspector; stage selections do not (#171). */
class TimelineSelectionOpensAnimateTest {

    private fun workspace(): StudioWorkspaceController {
        val store = DeckDocumentStore(loadFoundationTestDocument(), initialLoad = DeckLoadState.Loaded)
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
    }

    @Test
    fun `a pointer selection in the timeline switches Design to Animate in Edit`() {
        val workspace = workspace()
        assertEquals(StudioInspectorTab.Design, workspace.activeTab)
        workspace.timelineController.onPointerSelection?.invoke()
        assertEquals(StudioInspectorTab.Animate, workspace.activeTab)
    }

    @Test
    fun `outside Edit the tab and the mode stay as they are`() {
        val workspace = workspace()
        workspace.switchMode(StudioMode.Review)
        val tab = workspace.activeTab
        workspace.timelineController.onPointerSelection?.invoke()
        assertEquals(StudioMode.Review, workspace.mode)
        assertEquals(tab, workspace.activeTab)
    }

    @Test
    fun `the hook follows the timeline controller when the deck changes`() {
        val workspace = workspace()
        val store = DeckDocumentStore(loadFoundationTestDocument(), initialLoad = DeckLoadState.Loaded)
        val next = DocumentTimelineController(store)
        workspace.updateBindings(
            newStore = store,
            newTimelineController = next,
            newElementController = DocumentElementInspectorController(store),
            newThemeController = DocumentThemeInspectorController(store),
            newLintController = DocumentDeckLintController(store),
            newSyncController = null,
        )
        next.onPointerSelection?.invoke()
        assertEquals(StudioInspectorTab.Animate, workspace.activeTab)
    }
}
