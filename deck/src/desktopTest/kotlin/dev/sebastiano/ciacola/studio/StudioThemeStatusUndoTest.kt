package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Studio's Undo and Redo hide what Deck Theme reported about an import or a copy. */
class StudioThemeStatusUndoTest {

    private val store = DeckDocumentStore(loadFoundationTestDocument(), initialLoad = DeckLoadState.Loaded)
    private val theme = DocumentThemeInspectorController(store)
    private val workspace = StudioWorkspaceController(
        store = store,
        timelineController = DocumentTimelineController(store).also { it.refreshSnapshot() },
        elementController = DocumentElementInspectorController(store),
        themeController = theme,
        lintController = DocumentDeckLintController(store),
    )

    private fun importScheme() {
        val scheme = """{"name":"Temp","type":"dark","colors":{"editor.background":"#101010","editor.foreground":"#EEEEEE"}}"""
        assertTrue(theme.importCodeSchemeFromText(scheme, fileName = "temp.json"), theme.lastCodeSchemeStatus)
        assertNotNull(theme.lastCodeSchemeStatus)
    }

    private fun copyThemes() {
        val source = loadFoundationTestDocument().copy(id = "source", themes = mapOf("copied" to DeckThemeSpec()))
        theme.copyThemesFromDocument(source)
        assertNotNull(theme.lastCopyStatus)
    }

    @Test
    fun `Undo hides the import message`() {
        importScheme()
        assertTrue(workspace.undo())
        assertNull(theme.lastCodeSchemeStatus)
    }

    @Test
    fun `Undo hides the copy message`() {
        copyThemes()
        assertTrue(workspace.undo())
        assertNull(theme.lastCopyStatus)
    }

    @Test
    fun `Redo hides the message of an import that failed since the Undo`() {
        copyThemes()
        assertTrue(workspace.undo())
        theme.importCodeSchemeFromText("not a scheme", fileName = "broken.json")
        assertNotNull(theme.lastCodeSchemeStatus)
        assertTrue(workspace.redo())
        assertNull(theme.lastCodeSchemeStatus)
    }
}
