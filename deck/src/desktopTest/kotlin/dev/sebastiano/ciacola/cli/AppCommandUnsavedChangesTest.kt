package dev.sebastiano.ciacola.cli

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.SyncState
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the app tells the command line about unsaved changes, which decides whether `format` may run. */
class AppCommandUnsavedChangesTest {
    private val document = DeckDocument(id = "talk", title = "Talk")
    private val store = DeckDocumentStore(document)

    @Test
    fun `a read-only deck with no edits has no unsaved changes`() {
        store.loadInitial(document, readOnlyReason = "Another Studio instance holds lock on talk.deck.json.")
        assertFalse(hasUnsavedChanges(store))
    }

    @Test
    fun `edits count as unsaved, also after the deck turns read-only`() {
        store.loadInitial(document)
        assertFalse(hasUnsavedChanges(store))
        assertTrue(store.edit("Rename") { it.copy(title = "New title") })
        assertTrue(hasUnsavedChanges(store))
        store.setSyncState(SyncState.ReadOnly("The file has a newer format."))
        assertTrue(hasUnsavedChanges(store))
    }
}
