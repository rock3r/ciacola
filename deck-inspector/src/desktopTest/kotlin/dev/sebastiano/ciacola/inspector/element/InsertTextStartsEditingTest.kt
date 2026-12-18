package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.InsertElementKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Insert ▸ Text starts in-place editing of the new text box with its placeholder selected, as in
 * Keynote, so typing replaces it. The other Insert items make no text and start no editing.
 */
class InsertTextStartsEditingTest {

    private fun controller(): DocumentElementInspectorController {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store = store, initialSlideId = "s1")
    }

    private fun DocumentElementInspectorController.textOf(id: String): String? =
        store.document.slides.first().nodes.firstOrNull { it.id == id }?.text?.value?.plainText

    @Test
    fun `a new text box opens in in-place editing with its placeholder selected`() {
        val controller = controller()

        val id = checkNotNull(DocumentElementArrangeOps.insertNode(controller, InsertElementKind.Text))

        assertEquals(id, controller.selectedNodeId)
        assertEquals(id, controller.inlineEditingNodeId, "the new text box is being edited")
        assertEquals("New text", controller.inlineOriginalText)
        assertTrue(controller.inlineSelectAllOnStart, "the editor opens with the placeholder selected")
    }

    @Test
    fun `typing replaces the placeholder, and Undo takes back the typing and then the insert`() {
        val controller = controller()
        val id = checkNotNull(DocumentElementArrangeOps.insertNode(controller, InsertElementKind.Text))

        assertTrue(controller.commitInlineTextEdit("Hello"))
        assertEquals("Hello", controller.textOf(id))
        assertNull(controller.inlineEditingNodeId, "the session ends with the commit")
        assertFalse(controller.inlineSelectAllOnStart, "the next session starts with the caret at the end again")

        controller.performUndo()
        assertEquals("New text", controller.textOf(id), "the first Undo takes back the typing")
        controller.performUndo()
        assertNull(controller.textOf(id), "the second Undo removes the text box")
    }

    @Test
    fun `a shape or an existing text starts no select-all editing`() {
        val controller = controller()

        val shape = checkNotNull(DocumentElementArrangeOps.insertNode(controller, InsertElementKind.Shape))
        assertEquals(shape, controller.selectedNodeId)
        assertNull(controller.inlineEditingNodeId, "a shape has no text to edit")

        val text = checkNotNull(DocumentElementArrangeOps.insertNode(controller, InsertElementKind.Text))
        controller.cancelInlineTextEdit()
        assertTrue(controller.startInlineTextEdit(text))
        assertFalse(controller.inlineSelectAllOnStart, "Enter or a double-click on a text keeps the caret at the end")
    }
}
