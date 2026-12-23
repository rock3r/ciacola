package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The inspector Text area edits the selected text live, in one undoable gesture (#153). */
@OptIn(ExperimentalTestApi::class)
class InspectorLiveTextEditTest {

    private val field = "ciacola-doc-text-value-input"

    private fun ComposeUiTest.showInspector(): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode("a")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.keymapTestRoot().size(380.dp, 1_400.dp)) {
                    DocumentElementInspectorUi(controller = c, onCopyText = { true })
                }
            }
        }
        waitForIdle()
        return store to c
    }

    private fun DeckDocumentStore.textOf(id: String) =
        document.slides.first().nodes.first { it.id == id }.text?.value?.plainText

    @Test
    fun `typing updates the document while the field still has focus`() = runComposeUiTest {
        val (store, _) = showInspector()
        onNodeWithTag(field, useUnmergedTree = true).requestFocus()
        onNodeWithTag(field, useUnmergedTree = true).performTextInput(" XY")
        waitForIdle()
        assertEquals("Hello stage world XY", store.textOf("a"), "the stage reads the document, so it updates as you type")
    }

    @Test
    fun `Esc restores the original text and keeps the selection`() = runComposeUiTest {
        val (store, c) = showInspector()
        onNodeWithTag(field, useUnmergedTree = true).requestFocus()
        onNodeWithTag(field, useUnmergedTree = true).performTextInput(" XY")
        waitForIdle()
        onNodeWithTag(field, useUnmergedTree = true).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertEquals("Hello stage world", store.textOf("a"))
        onNodeWithTag(field, useUnmergedTree = true).assertTextEquals("Hello stage world")
        assertEquals("a", c.selectedNodeId, "Esc in the field must not clear the selection")
        assertFalse(store.canUndo, "a cancelled edit leaves nothing to undo")
    }

    @Test
    fun `Ctrl+Enter commits the whole edit as one undo step and plain Enter adds a newline`() = runComposeUiTest {
        val (store, _) = showInspector()
        onNodeWithTag(field, useUnmergedTree = true).requestFocus()
        onNodeWithTag(field, useUnmergedTree = true).performTextInput(" X")
        onNodeWithTag(field, useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        onNodeWithTag(field, useUnmergedTree = true).performTextInput("Y")
        onNodeWithTag(field, useUnmergedTree = true).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Enter) } }
        waitForIdle()
        assertEquals("Hello stage world X\nY", store.textOf("a"))
        assertFalse(store.hasOpenTransaction, "Ctrl+Enter commits")
        assertTrue(store.canUndo)
        runOnIdle { store.undo() }
        assertEquals("Hello stage world", store.textOf("a"), "the whole edit is one undo step")
    }

    @Test
    fun `blur commits, there is no Apply button, and Edit on stage sits on the Text header`() = runComposeUiTest {
        val (store, c) = showInspector()
        onNodeWithTag("ciacola-doc-text-apply-button", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag(field, useUnmergedTree = true).requestFocus()
        onNodeWithTag(field, useUnmergedTree = true).performTextInput("!")
        // Clicking the header's Edit on stage button moves focus away (committing) and opens the stage editor.
        onNodeWithTag("ciacola-doc-text-inline-edit-button", useUnmergedTree = true).performClick()
        waitForIdle()
        assertFalse(store.hasOpenTransaction, "blur commits")
        assertEquals("Hello stage world!", store.textOf("a"))
        assertEquals("a", c.inlineEditingNodeId)
    }
}

/** A live text edit is committed against its own node whenever something else takes over mid-edit. */
@OptIn(ExperimentalTestApi::class)
class InspectorLiveTextEditHandoverTest {

    private val field = "ciacola-doc-text-value-input"

    private fun DeckDocumentStore.textOf(id: String) =
        document.slides.first().nodes.first { it.id == id }.text?.value?.plainText

    private fun ComposeUiTest.typeIntoA(show: () -> Boolean = { true }): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode("a")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.keymapTestRoot().size(380.dp, 1_400.dp)) {
                    if (show()) DocumentElementInspectorUi(controller = c, onCopyText = { true })
                }
            }
        }
        waitForIdle()
        onNodeWithTag(field, useUnmergedTree = true).requestFocus()
        onNodeWithTag(field, useUnmergedTree = true).performTextInput(" XY")
        waitForIdle()
        assertTrue(store.hasOpenTransaction, "typing opens the live edit")
        return store to c
    }

    private fun assertEditsStillWork(store: DeckDocumentStore) {
        assertTrue(store.edit("Later edit") { it.copy(title = "Renamed") }, "a later store edit is not locked out")
    }

    @Test
    fun `a Layers selection change mid-edit commits the edit to the original node`() = runComposeUiTest {
        val (store, c) = typeIntoA()
        // Layers selects by calling selectNode, without moving focus out of the Text area.
        runOnIdle { c.selectNode("b") }
        waitForIdle()
        assertFalse(store.hasOpenTransaction)
        assertEquals("Hello stage world XY", store.textOf("a"))
        assertEditsStillWork(store)
    }

    @Test
    fun `a slide or beat change mid-edit commits the edit`() = runComposeUiTest {
        val (store, c) = typeIntoA()
        runOnIdle { c.selectLocation("s1", 1) }
        waitForIdle()
        assertFalse(store.hasOpenTransaction)
        assertEquals("Hello stage world XY", store.textOf("a"))
        assertEditsStillWork(store)
    }

    @Test
    fun `closing the inspector mid-edit commits the edit`() = runComposeUiTest {
        var shown by mutableStateOf(true)
        val (store, _) = typeIntoA { shown }
        shown = false
        waitForIdle()
        assertFalse(store.hasOpenTransaction)
        assertEquals("Hello stage world XY", store.textOf("a"))
        assertEditsStillWork(store)
    }

    @Test
    fun `a stage drag mid-edit commits the text edit as its own undo step first`() = runComposeUiTest {
        val (store, c) = typeIntoA()
        runOnIdle {
            assertTrue(c.beginGesture("Move element"))
            c.applyMutation("Move element", useActiveGesture = true) { it.copy(title = "Dragged") }
            c.commitGesture()
        }
        assertFalse(store.hasOpenTransaction)
        assertEquals("Hello stage world XY", store.textOf("a"), "the drag gesture did not swallow or drop the text edit")
        runOnIdle { store.undo() }
        assertEquals("Hello stage world XY", store.textOf("a"), "undoing the drag leaves the text edit, its own step")
        runOnIdle { store.undo() }
        assertEquals("Hello stage world", store.textOf("a"))
        assertEditsStillWork(store)
    }

    @Test
    fun `undo mid-edit commits then undoes the edit, so redo brings it back`() = runComposeUiTest {
        val (store, c) = typeIntoA()
        runOnIdle { c.performUndo() }
        waitForIdle()
        assertFalse(store.hasOpenTransaction)
        assertEquals("Hello stage world", store.textOf("a"))
        onNodeWithTag(field, useUnmergedTree = true).assertTextEquals("Hello stage world")
        runOnIdle { c.performRedo() }
        waitForIdle()
        assertEquals("Hello stage world XY", store.textOf("a"))
        onNodeWithTag(field, useUnmergedTree = true).assertTextEquals("Hello stage world XY")
        // Typing after the redo builds on the restored text, not on stale field copy.
        onNodeWithTag(field, useUnmergedTree = true).performTextInput("Z")
        waitForIdle()
        assertEquals("Hello stage world XYZ", store.textOf("a"))
    }

    @Test
    fun `a one-off edit mid-edit commits the text edit first and is not rejected`() = runComposeUiTest {
        val (store, c) = typeIntoA()
        val ok = runOnIdle { c.applyMutation("Rename deck", useActiveGesture = false) { it.copy(title = "Renamed") } }
        assertTrue(ok, "a delete, paste or other one-off edit still applies")
        assertEquals("Renamed", store.document.title)
        assertEquals("Hello stage world XY", store.textOf("a"))
        assertFalse(store.hasOpenTransaction)
    }

    @Test
    fun `a deck turning read-only mid-edit drops the edit and locks the field`() = runComposeUiTest {
        val (store, _) = typeIntoA()
        runOnIdle { store.markReadOnlyNewerFormat(foundVersion = 99, supportedVersion = 1, message = "Newer format") }
        waitForIdle()
        assertFalse(store.hasOpenTransaction)
        assertEquals("Hello stage world", store.textOf("a"))
        onNodeWithTag(field, useUnmergedTree = true).assertTextEquals("Hello stage world")
        assertEquals(
            false,
            onNodeWithTag(field, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsProperties.IsEditable),
        )
    }
}

/** Saves the Text section in light and dark when `CIACOLA_SHOTS_DIR` is set. */
@OptIn(ExperimentalTestApi::class)
class InspectorTextSectionShots {
    @Test
    fun `save text section screenshots`() {
        val dir = System.getenv("CIACOLA_SHOTS_DIR")?.let { java.io.File(it) } ?: return
        dir.mkdirs()
        val suffix = System.getenv("CIACOLA_SHOTS_SUFFIX") ?: "after"
        for (dark in listOf(false, true)) runComposeUiTest {
            val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
            val c = DocumentElementInspectorController(store)
            c.selectLocation("s1", 0)
            c.selectNode("a")
            setContent {
                CiacolaJewelTheme(isDark = dark) {
                    Box(Modifier.keymapTestRoot().size(380.dp, 1_400.dp)) {
                        DocumentElementInspectorUi(controller = c, onCopyText = { true })
                    }
                }
            }
            waitForIdle()
            val section = onNodeWithTag("ciacola-doc-inspector-text-section", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val full = onRoot().captureToImage().toAwtImage()
            val crop = full.getSubimage(0, section.top.toInt(), full.width.coerceAtMost(380 * density.density.toInt()), minOf(220, full.height - section.top.toInt()))
            javax.imageio.ImageIO.write(crop, "png", java.io.File(dir, "text-section-${if (dark) "dark" else "light"}-$suffix.png"))
        }
    }
}

/** The Text area keeps editing whatever is selected, even when the selection changes under it. */
@OptIn(ExperimentalTestApi::class)
class InspectorLiveTextEditSelectionTest {

    private val field = "ciacola-doc-text-value-input"

    private fun DeckDocumentStore.textOf(id: String) =
        document.slides.first().nodes.first { it.id == id }.text?.value?.plainText

    /** Adds `a2`, a second text node whose copy is [copy]. */
    private fun storeWithSecondText(copy: String): DeckDocumentStore {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        store.edit("Add second text") { doc ->
            val s = doc.slides.first()
            val a = s.nodes.first { it.id == "a" }
            val a2 = a.copy(id = "a2", text = a.text!!.copy(value = dev.sebastiano.ciacola.document.RichTextValue.Plain(copy)))
            doc.copy(slides = listOf(s.copy(nodes = s.nodes + a2)))
        }
        return store
    }

    private fun ComposeUiTest.show(c: DocumentElementInspectorController) {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.keymapTestRoot().size(380.dp, 1_400.dp)) {
                    DocumentElementInspectorUi(controller = c, onCopyText = { true })
                }
            }
        }
        waitForIdle()
    }

    @Test
    fun `typing after a Layers selection change edits the newly selected node`() = runComposeUiTest {
        val store = storeWithSecondText("Second copy")
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode("a")
        show(c)
        onNodeWithTag(field, useUnmergedTree = true).requestFocus()
        onNodeWithTag(field, useUnmergedTree = true).performTextInput(" XY")
        waitForIdle()
        // Layers selects without moving focus out of the field.
        runOnIdle { c.selectNode("a2") }
        waitForIdle()
        onNodeWithTag(field, useUnmergedTree = true).assertTextEquals("Second copy")
        onNodeWithTag(field, useUnmergedTree = true).performTextInput("!")
        waitForIdle()
        assertEquals("Second copy!", store.textOf("a2"), "the new node edits live")
        runOnIdle { c.selectNode("b") }
        assertFalse(store.hasOpenTransaction, "and its edit commits")
        assertEquals("Hello stage world XY", store.textOf("a"))
        assertEquals("Second copy!", store.textOf("a2"))
    }

    @Test
    fun `an outside edit to the text shows in the focused, idle field`() = runComposeUiTest {
        val store = storeWithSecondText("Second copy")
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode("a")
        show(c)
        onNodeWithTag(field, useUnmergedTree = true).requestFocus()
        runOnIdle {
            store.edit("Edit on stage") { doc ->
                val s = doc.slides.first()
                doc.copy(slides = listOf(s.copy(nodes = s.nodes.map { n ->
                    if (n.id == "a") n.copy(text = n.text!!.copy(value = dev.sebastiano.ciacola.document.RichTextValue.Plain("From the stage"))) else n
                })))
            }
        }
        waitForIdle()
        onNodeWithTag(field, useUnmergedTree = true).assertTextEquals("From the stage")
        onNodeWithTag(field, useUnmergedTree = true).performTextInput("!")
        waitForIdle()
        assertEquals("From the stage!", store.textOf("a"))
    }

    @Test
    fun `Esc after a selection hand-over reverts only the new node's edit`() = runComposeUiTest {
        val store = storeWithSecondText("Second copy")
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode("a")
        show(c)
        onNodeWithTag(field, useUnmergedTree = true).requestFocus()
        onNodeWithTag(field, useUnmergedTree = true).performTextInput(" XY")
        waitForIdle()
        runOnIdle { c.selectNode("a2") }
        waitForIdle()
        onNodeWithTag(field, useUnmergedTree = true).performTextInput("!")
        waitForIdle()
        onNodeWithTag(field, useUnmergedTree = true).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertEquals("Second copy", store.textOf("a2"))
        onNodeWithTag(field, useUnmergedTree = true).assertTextEquals("Second copy")
        assertEquals("Hello stage world XY", store.textOf("a"), "the first node's committed edit stays")
        assertEquals("a2", c.selectedNodeId)
    }

    @Test
    fun `a multi-selection with identical copy stays editable and edits every node`() = runComposeUiTest {
        val store = storeWithSecondText("Hello stage world")
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNodes(setOf("a", "a2"), primaryId = "a")
        show(c)
        onNodeWithTag(field, useUnmergedTree = true).requestFocus()
        onNodeWithTag(field, useUnmergedTree = true).performTextInput(" X")
        waitForIdle()
        onNodeWithTag("ciacola-doc-text-mixed", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag(field, useUnmergedTree = true).performTextInput("Y")
        waitForIdle()
        assertEquals("Hello stage world XY", store.textOf("a"))
        assertEquals("Hello stage world XY", store.textOf("a2"))
        onNodeWithTag(field, useUnmergedTree = true).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Enter) } }
        waitForIdle()
        assertFalse(store.hasOpenTransaction)
        runOnIdle { store.undo() }
        assertEquals("Hello stage world", store.textOf("a"), "one undo step for both nodes")
        assertEquals("Hello stage world", store.textOf("a2"))
    }

    @Test
    fun `undo in the field after a selection change never brings the other element's text`() = runComposeUiTest {
        val store = storeWithSecondText("Second copy")
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode("a")
        show(c)
        runOnIdle { c.selectNode("a2") }
        waitForIdle()
        val text = onNodeWithTag(field, useUnmergedTree = true)
        text.requestFocus()
        text.performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) } }
        waitForIdle()
        text.assertTextEquals("Second copy")
        assertEquals("Second copy", store.textOf("a2"))

        // What was typed in this element can still be undone in the field.
        text.performTextInput("!")
        waitForIdle()
        assertEquals("Second copy!", store.textOf("a2"))
        text.performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) } }
        waitForIdle()
        assertEquals("Second copy", store.textOf("a2"))
        assertEquals("Hello stage world", store.textOf("a"))
    }

    @Test
    fun `other line breaks in inserted text are saved as line feeds`() = runComposeUiTest {
        val store = storeWithSecondText("Second copy")
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNode("a2")
        show(c)
        onNodeWithTag(field, useUnmergedTree = true).requestFocus()
        onNodeWithTag(field, useUnmergedTree = true).performTextInput("\r\nline two\rline three")
        waitForIdle()
        assertEquals("Second copy\nline two\nline three", store.textOf("a2"))
    }
}
