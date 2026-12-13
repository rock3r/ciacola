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
 * Undo and Redo never leave the stage selection pointing at an element that no longer exists, so
 * Delete and Copy keep working on what is really selected. Undoing a Duplicate selects the
 * original elements again.
 */
class SelectionPruningAfterUndoTest {

    private fun controller(): DocumentElementInspectorController {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store = store, initialSlideId = "s1")
    }

    private fun DocumentElementInspectorController.nodeIds(): List<String> =
        store.document.slides.first().nodes.map { it.id }

    @Test
    fun `undoing a Duplicate selects the original element again`() {
        val controller = controller()
        controller.selectNode("a")
        assertTrue(DocumentElementArrangeOps.duplicateSelectedNodes(controller))
        val copy = checkNotNull(controller.selectedNodeId)
        assertTrue(copy != "a" && copy in controller.nodeIds(), "the copy is created and selected")

        controller.performUndo()

        assertFalse(copy in controller.nodeIds(), "Undo removes the copy")
        assertEquals(setOf("a"), controller.selectedNodeIds)
        assertEquals("a", controller.selectedNodeId)
    }

    @Test
    fun `undoing a Duplicate of several elements selects every original and keeps the primary`() {
        val controller = controller()
        controller.selectNodes(setOf("b", "c"), primaryId = "c")
        assertTrue(DocumentElementArrangeOps.duplicateSelectedNodes(controller))
        assertEquals(2, controller.selectedNodeIds.size)
        assertTrue(controller.selectedNodeIds.none { it == "b" || it == "c" }, "the copies are selected")

        controller.performUndo()

        assertEquals(setOf("b", "c"), controller.selectedNodeIds)
        assertEquals("c", controller.selectedNodeId)
    }

    @Test
    fun `Delete works on the original after Duplicate and Undo`() {
        val controller = controller()
        controller.selectNode("a")
        assertTrue(DocumentElementArrangeOps.duplicateSelectedNodes(controller))
        controller.performUndo()

        assertTrue(DocumentElementArrangeOps.deleteSelectedNodes(controller), "Delete acts on the restored selection")
        assertFalse("a" in controller.nodeIds())
    }

    @Test
    fun `Redo of a Duplicate keeps the original selected`() {
        val controller = controller()
        controller.selectNode("a")
        assertTrue(DocumentElementArrangeOps.duplicateSelectedNodes(controller))
        val copy = checkNotNull(controller.selectedNodeId)
        controller.performUndo()

        controller.performRedo()

        assertTrue(copy in controller.nodeIds(), "Redo brings the copy back")
        assertEquals(setOf("a"), controller.selectedNodeIds, "the original stays selected and exists")
    }

    @Test
    fun `Redo that removes a selected element drops it from the selection`() {
        val controller = controller()
        controller.selectNode("b")
        assertTrue(DocumentElementArrangeOps.deleteSelectedNodes(controller))
        controller.performUndo()
        controller.selectNodes(setOf("a", "b"), primaryId = "b")

        controller.performRedo()

        assertFalse("b" in controller.nodeIds(), "Redo deletes b again")
        assertEquals(setOf("a"), controller.selectedNodeIds)
        assertEquals("a", controller.selectedNodeId)
    }

    @Test
    fun `undoing an insert leaves nothing selected`() {
        val controller = controller()
        val created = checkNotNull(DocumentElementArrangeOps.insertNode(controller, InsertElementKind.Shape))
        controller.selectNode(created)

        controller.performUndo()

        assertTrue(controller.selectedNodeIds.isEmpty())
        assertNull(controller.selectedNodeId)
    }

    @Test
    fun `pruning keeps a selection whose elements all exist`() {
        val controller = controller()
        controller.selectNodes(setOf("a", "b"), primaryId = "a")

        assertFalse(controller.pruneMissingSelection())
        assertEquals(setOf("a", "b"), controller.selectedNodeIds)
        assertEquals("a", controller.selectedNodeId)
    }
}
