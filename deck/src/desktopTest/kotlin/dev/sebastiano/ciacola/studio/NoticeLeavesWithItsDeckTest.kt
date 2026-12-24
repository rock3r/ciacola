package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The workspace outlives the deck: a message about one deck must not stay on screen over the next one. */
class NoticeLeavesWithItsDeckTest {

    private fun store() = DeckDocumentStore(loadFoundationTestDocument(), initialLoad = DeckLoadState.Loaded)

    private fun workspace(store: DeckDocumentStore) = StudioWorkspaceController(
        store = store,
        timelineController = DocumentTimelineController(store),
        elementController = DocumentElementInspectorController(store),
        themeController = DocumentThemeInspectorController(store),
        lintController = DocumentDeckLintController(store),
    )

    private fun StudioWorkspaceController.open(store: DeckDocumentStore) = updateBindings(
        newStore = store,
        newTimelineController = DocumentTimelineController(store),
        newElementController = DocumentElementInspectorController(store),
        newThemeController = DocumentThemeInspectorController(store),
        newLintController = DocumentDeckLintController(store),
        newSyncController = null,
    )

    @Test
    fun `the messages leave when another deck opens`() {
        val workspace = workspace(store())
        workspace.showDeckOpenFailed("Other deck", IOException("No such file"))
        workspace.imageImportError = "Could not add the image."
        workspace.open(store())
        assertNull(workspace.notice)
        assertNull(workspace.imageImportError)
    }

    @Test
    fun `the messages stay while the same deck is open`() {
        val store = store()
        val workspace = workspace(store)
        workspace.showDeckOpenFailed("Other deck", IOException("No such file"))
        workspace.imageImportError = "Could not add the image."
        workspace.open(store)
        assertNotNull(workspace.notice)
        assertEquals("Could not add the image.", workspace.imageImportError)
    }
}
