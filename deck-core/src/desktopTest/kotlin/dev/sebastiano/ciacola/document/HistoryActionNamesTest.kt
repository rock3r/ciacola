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

    @Test
    fun editsWithTheSameMergeKeyInARowAreOneUndoStep() {
        val store = loadedStore()
        val initial = store.document.defaultTheme
        assertTrue(store.edit("Nudge", "burst-1") { it.copy(defaultTheme = "A") })
        assertTrue(store.edit("Nudge", "burst-1") { it.copy(defaultTheme = "B") })
        assertTrue(store.edit("Nudge", "burst-1") { it.copy(defaultTheme = "C") })
        assertEquals(listOf("Nudge"), store.undoHistoryLabels())
        store.undo()
        assertEquals(initial, store.document.defaultTheme, "one undo goes back past the whole burst")
        store.redo()
        assertEquals("C", store.document.defaultTheme)

        // After an undo and redo, the burst does not reopen.
        assertTrue(store.edit("Nudge", "burst-1") { it.copy(defaultTheme = "D") })
        assertEquals(2, store.undoHistoryLabels().size)

        // Another key, or any other edit in between, starts a new step.
        assertTrue(store.edit("Nudge", "burst-2") { it.copy(defaultTheme = "E") })
        assertTrue(store.edit("Rename") { it.copy(title = "Renamed") })
        assertTrue(store.edit("Nudge", "burst-2") { it.copy(defaultTheme = "F") })
        assertEquals(5, store.undoHistoryLabels().size)
    }

    @Test
    fun aBurstThatEndsWhereItStartedLeavesNothingToUndo() {
        val store = loadedStore()
        assertTrue(store.edit("Rename") { it.copy(title = "Renamed") })
        val before = store.document
        assertTrue(store.edit("Nudge", "burst-1") { it.copy(defaultTheme = "A") })
        assertTrue(store.edit("Nudge", "burst-1") { before })
        assertEquals(listOf("Rename"), store.undoHistoryLabels(), "undoing the burst would change nothing")
        assertEquals("Rename", store.undoLabel)

        // The burst can go on: it is one step again, back to where it started.
        assertTrue(store.edit("Nudge", "burst-1") { it.copy(defaultTheme = "B") })
        assertTrue(store.edit("Nudge", "burst-1") { it.copy(defaultTheme = "C") })
        assertEquals(listOf("Rename", "Nudge"), store.undoHistoryLabels())
        store.undo()
        assertEquals(before, store.document)
    }
}
