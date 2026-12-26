package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals

class EditBurstTest {
    private val store = DeckDocumentStore(DeckDocument(id = "burst", title = "0"), initialLoad = DeckLoadState.Loaded)

    private fun edit(title: String) = store.edit("Edit $title") { it.copy(title = title) }

    @Test
    fun `edits of one burst are one undo step, and a plain edit is not in it`() {
        val key = Any()
        EditBurst.join(key) { edit("1") }
        EditBurst.join(key) { edit("2") }
        edit("3")
        assertEquals(2, store.undoHistoryLabels().size)
        store.undo()
        assertEquals("2", store.document.title)
        store.undo()
        assertEquals("0", store.document.title)
    }

    @Test
    fun `what is saved before an edit of a burst keeps its own undo step`() {
        val key = Any()
        EditBurst.join(key) { edit("1") }
        store.beforeEdit = { edit("typed") }
        EditBurst.join(key) { edit("2") }
        assertEquals(3, store.undoHistoryLabels().size)
        store.undo()
        assertEquals("typed", store.document.title)
    }
}
