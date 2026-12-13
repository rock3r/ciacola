package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The store names the change Undo and Redo would step over, and [HistoryActionNames] turns it into menu text. */
class HistoryActionNamesTest {

    private fun loadedStore(): DeckDocumentStore =
        DeckDocumentStore(DeckDocument(id = "deck"), initialLoad = DeckLoadState.Loaded)

    @Test
    fun nothingToUndoOrRedoReadsAsPlainUndoAndRedo() {
        val store = loadedStore()
        assertNull(store.undoLabel)
        assertNull(store.redoLabel)
        assertEquals("Undo", HistoryActionNames.undoTitle(store.undoLabel))
        assertEquals("Redo", HistoryActionNames.redoTitle(store.redoLabel))
    }

    @Test
    fun eachEditNamesItselfAndUndoMovesTheNameToRedo() {
        val store = loadedStore()
        assertTrue(store.edit("Insert slide") { it.copy(defaultTheme = "A") })
        assertTrue(store.edit("Set default theme 'Dark'") { it.copy(defaultTheme = "Dark") })
        val tx = store.begin("Move “Title”")!!
        tx.update { it.copy(defaultTheme = "B") }
        assertTrue(tx.commit())

        assertEquals("Undo Move “Title”", HistoryActionNames.undoTitle(store.undoLabel))
        assertEquals("Redo", HistoryActionNames.redoTitle(store.redoLabel))

        store.undo()
        assertEquals("Undo Set default theme 'Dark'", HistoryActionNames.undoTitle(store.undoLabel))
        assertEquals("Redo Move “Title”", HistoryActionNames.redoTitle(store.redoLabel))

        store.undo()
        store.undo()
        assertEquals("Undo", HistoryActionNames.undoTitle(store.undoLabel))
        assertEquals("Redo Insert slide", HistoryActionNames.redoTitle(store.redoLabel))

        store.redo()
        assertEquals("Undo Insert slide", HistoryActionNames.undoTitle(store.undoLabel))
        assertEquals("Redo Set default theme 'Dark'", HistoryActionNames.redoTitle(store.redoLabel))

        // A new edit drops the redo history, and its name with it.
        assertTrue(store.edit("Delete slide") { it.copy(defaultTheme = "C") })
        assertEquals("Delete slide", store.undoLabel)
        assertNull(store.redoLabel)
    }

    @Test
    fun anOpenGestureIsWhatUndoNames() {
        val store = loadedStore()
        assertTrue(store.edit("Insert slide") { it.copy(defaultTheme = "A") })
        store.undo()
        val tx = store.begin("Resize 2 elements")!!
        assertEquals("Resize 2 elements", store.undoLabel, "Undo cancels the open gesture")
        assertNull(store.redoLabel, "Redo waits until the gesture ends")
        tx.cancel()
        assertNull(store.undoLabel)
        assertEquals("Insert slide", store.redoLabel)
    }

    @Test
    fun propertyPathsReadAsWordsAndLongNamesAreCut() {
        assertEquals("Edit zoom scale", HistoryActionNames.actionName("Edit zoom.scale"))
        assertEquals("Edit text font size", HistoryActionNames.actionName("Edit text.fontSize"))
        assertEquals("Delete slide", HistoryActionNames.actionName("  Delete   slide "))
        assertEquals("Adjust opacity", HistoryActionNames.actionName("adjust opacity"))
        assertNull(HistoryActionNames.actionName("  "))

        val long = HistoryActionNames.actionName("Move “A title that goes on for much longer than a menu item should”")!!
        assertTrue(long.length <= HistoryActionNames.MAX_LENGTH + 2, long)
        assertTrue(long.endsWith("…”"), "a cut name keeps its closing quote: $long")
        assertTrue(long.startsWith("Move “A title that"), long)
    }
}
