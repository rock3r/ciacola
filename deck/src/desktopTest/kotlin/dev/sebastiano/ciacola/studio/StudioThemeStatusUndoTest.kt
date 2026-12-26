package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Undo, Redo and opening Deck Theme again hide what it reported about an import or a copy. */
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
    fun `Undo hides the message about a palette with a new name and removes the palette`() {
        assertTrue(theme.addPalette("paper", SlidePaletteSpec(canvas = "#FFFFFF")))
        val before = store.document
        val source = before.copy(id = "source", palettes = mapOf("paper" to SlidePaletteSpec(canvas = "#FFF3D6")))
        assertTrue(theme.copyThemesFromDocument(source, includePalettes = true))
        assertTrue("Paper is now Paper 2" in theme.lastCopyStatus.orEmpty(), theme.lastCopyStatus)
        assertTrue(workspace.undo())
        assertNull(theme.lastCopyStatus)
        assertEquals(before, store.document)
    }

    @Test
    fun `Deck Theme opens without the messages of the last time`() {
        workspace.toggleDesignSystemEditor()
        copyThemes()
        importScheme()
        workspace.closeDeckThemeDialog()
        workspace.toggleDesignSystemEditor()
        assertTrue(workspace.themeSheetOpen)
        assertNull(theme.lastCopyStatus, "the copy message is gone")
        assertNull(theme.lastCodeSchemeStatus, "the import message is gone")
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
