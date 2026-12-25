package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performMultiModalInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * Multi-select and in-place rename in the Layers tree (#167), as in an IntelliJ tree:
 * `Shift+Click` and `Shift+↑` / `Shift+↓` select a range, `⌘`/`Ctrl+Click` toggles a layer, and
 * `Shift+F6` or the row menu's `Rename` edits the layer's name in place.
 */
@OptIn(ExperimentalTestApi::class)
class LayersTreeSelectionAndRenameTest {

    private val isMac = System.getProperty("os.name").orEmpty().lowercase().contains("mac")
    private val primaryKey = if (isMac) Key.MetaLeft else Key.CtrlLeft

    private fun text(id: String, value: String, y: Double = 0.0) =
        NodeSpec(id = id, frame = FrameSpec(x = 0.0, y = y, w = 400.0, h = 40.0), text = TextPayload(value = RichTextValue.Plain(value)))

    /** Rows: Title, Group (First child, Second child), Footer. */
    private fun groupDoc(): DeckDocument {
        val group = NodeSpec(
            id = "grp",
            frame = FrameSpec(x = 100.0, y = 200.0, w = 400.0, h = 200.0),
            stack = ContainerPayload(children = listOf(text("c1", "First child"), text("c2", "Second child", y = 50.0))),
        )
        return DeckDocument(
            id = "d",
            title = "d",
            slides = listOf(SlideSpec(id = "s1", nodes = listOf(text("title", "Title"), group, text("footer", "Footer", y = 700.0)))),
        )
    }

    private fun ComposeUiTest.show(
        doc: DeckDocument = groupDoc(),
        outerCancels: AtomicInteger? = null,
    ): DocumentElementInspectorController {
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                val outer = if (outerCancels != null) {
                    Modifier.shortcut(StudioActions.Cancel) {
                        outerCancels.incrementAndGet()
                        controller.selectNode(null)
                    }
                } else {
                    Modifier
                }
                Box(outer.size(320.dp, 600.dp)) { DocumentLayersTree(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.list(): SemanticsNodeInteraction = onNodeWithTag("ciacola-doc-layers-list", useUnmergedTree = true)

    private fun ComposeUiTest.row(id: String): SemanticsNodeInteraction =
        onNodeWithTag("ciacola-doc-node-item-$id", useUnmergedTree = true)

    private fun ComposeUiTest.field(): SemanticsNodeInteraction =
        onNodeWithTag("ciacola-doc-layer-rename-field", useUnmergedTree = true)

    private fun ComposeUiTest.highlighted(): String =
        list().fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription).orEmpty()

    private fun ComposeUiTest.clickWith(id: String, modifier: Key) {
        row(id).performMultiModalInput {
            key { keyDown(modifier) }
            mouse { click() }
            key { keyUp(modifier) }
        }
        waitForIdle()
    }

    private fun DocumentElementInspectorController.node(id: String): NodeSpec =
        store.document.slides.single().let { slide ->
            fun find(nodes: List<NodeSpec>): NodeSpec? = nodes.firstNotNullOfOrNull { if (it.id == id) it else find(it.children) }
            checkNotNull(find(slide.nodes)) { id }
        }

    @Test
    fun `Shift-click selects every row from the last clicked one, and a primary-key click toggles one`() = runComposeUiTest {
        val controller = show()
        row("title").performClick()
        waitForIdle()
        clickWith("c2", Key.ShiftLeft)
        assertEquals(setOf("title", "grp", "c1", "c2"), controller.selectedNodeIds)
        assertEquals("c2", controller.selectedNodeId, "the Shift-clicked row is primary")
        list().assertIsFocused()

        // The anchor stays on Title: a second Shift-click makes a new range from it.
        clickWith("grp", Key.ShiftLeft)
        assertEquals(setOf("title", "grp"), controller.selectedNodeIds)

        // ⌘-click (Ctrl-click off macOS) adds a row without touching the others, and removes it again.
        clickWith("footer", primaryKey)
        assertEquals(setOf("title", "grp", "footer"), controller.selectedNodeIds)
        clickWith("title", primaryKey)
        assertEquals(setOf("grp", "footer"), controller.selectedNodeIds)
        assertTrue(highlighted().startsWith("Title"), "the toggled row takes the ring: ${highlighted()}")
    }

    /** New elements get their IDs per slide, so two slides often hold a layer with the same ID. */
    @Test
    fun `Shift-click after a slide change follows the rows that slide shows`() = runComposeUiTest {
        val withGroup = groupDoc().slides.single().copy(id = "s2")
        val plain = SlideSpec(id = "s1", nodes = withGroup.nodes.filter { it.id != "grp" })
        val controller = show(groupDoc().copy(slides = listOf(plain, withGroup)))
        // The click starts the row's click handler on the first slide.
        row("footer").performClick()
        waitForIdle()
        runOnIdle { controller.selectLocation("s2", 0) }
        waitForIdle()
        onNodeWithTag("ciacola-doc-node-toggle-grp", useUnmergedTree = true).performClick()
        waitForIdle()
        row("c1").assertDoesNotExist()

        row("title").performClick()
        waitForIdle()
        clickWith("footer", Key.ShiftLeft)

        assertEquals(setOf("title", "grp", "footer"), controller.selectedNodeIds)
        assertEquals("footer", controller.selectedNodeId, "the Shift-clicked row is primary")
    }

    @Test
    fun `Shift+Down and Shift+Up grow and shrink the range from the selected row`() = runComposeUiTest {
        val controller = show()
        row("grp").performClick()
        waitForIdle()
        list().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionDown); pressKey(Key.DirectionDown) } }
        waitForIdle()
        assertEquals(setOf("grp", "c1", "c2"), controller.selectedNodeIds)
        assertEquals("c2", controller.selectedNodeId)
        assertTrue(highlighted().startsWith("Second child"), highlighted())

        list().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionUp); pressKey(Key.DirectionUp); pressKey(Key.DirectionUp) } }
        waitForIdle()
        assertEquals(setOf("title", "grp"), controller.selectedNodeIds, "the range turns over the anchor")
        assertEquals("title", controller.selectedNodeId)
    }

    @Test
    fun `Shift+F6 renames the highlighted layer in place, and Enter saves and gives the keys back`() = runComposeUiTest {
        val cancels = AtomicInteger()
        val controller = show(outerCancels = cancels)
        list().requestFocus()
        waitForIdle()
        list().performKeyInput { pressKey(Key.DirectionDown); pressKey(Key.DirectionDown) } // First child
        waitForIdle()
        list().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F6) } }
        waitForIdle()
        assertEquals("c1", controller.selectedNodeId, "rename selects the layer")
        field().assertIsFocused()
        assertEquals("First child", field().fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
        assertEquals(TextRange(0, "First child".length), field().fetchSemanticsNode().config.getOrNull(SemanticsProperties.TextSelectionRange))

        // The tree's keys stay out of the field: a letter does not start a speed search, and the
        // arrows and Space neither move the ring nor select.
        field().performKeyInput { pressKey(Key.K); pressKey(Key.DirectionDown); pressKey(Key.Spacebar) }
        waitForIdle()
        onNodeWithTag("SpeedSearchArea.Input", useUnmergedTree = true).assertDoesNotExist()
        field().assertIsFocused()
        assertEquals(setOf("c1"), controller.selectedNodeIds)
        // The whole name starts selected, so typing replaces it.
        field().performTextReplacement("key line")
        waitForIdle()
        assertEquals("key line", field().fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
        field().performKeyInput { pressKey(Key.Enter) }
        waitForIdle()

        assertEquals("key line", controller.node("c1").name)
        field().assertDoesNotExist()
        onNodeWithText("key line", useUnmergedTree = true).assertExists()
        list().assertIsFocused()
        assertTrue(highlighted().startsWith("key line"), highlighted())
        assertEquals(0, cancels.get())

        // One undo step takes the name back.
        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertNull(controller.node("c1").name)
        onNodeWithText("First child", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `Esc in the rename field puts the name back and stops before the Esc chain`() = runComposeUiTest {
        val cancels = AtomicInteger()
        val controller = show(outerCancels = cancels)
        list().requestFocus()
        waitForIdle()
        list().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F6) } } // Title
        waitForIdle()
        field().performKeyInput { pressKey(Key.X) }
        waitForIdle()
        field().performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        field().assertDoesNotExist()
        assertNull(controller.node("title").name)
        assertEquals(0, cancels.get(), "the field keeps the Esc")
        assertEquals("title", controller.selectedNodeId)
        list().assertIsFocused()
    }

    @Test
    fun `a held Esc in the rename field closes it once and its repeats keep the selection`() = runComposeUiTest {
        val cancels = AtomicInteger()
        val controller = show(outerCancels = cancels)
        list().requestFocus()
        waitForIdle()
        list().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F6) } } // Title
        waitForIdle()
        field().assertIsFocused()

        // Hold Esc long enough for several auto-repeats, then let go.
        field().performKeyInput {
            keyDown(Key.Escape)
            advanceEventTime(800)
            keyUp(Key.Escape)
        }
        waitForIdle()
        field().assertDoesNotExist()
        assertNull(controller.node("title").name)
        assertEquals(0, cancels.get(), "the repeats of the held Esc do not reach the Esc chain")
        assertEquals("title", controller.selectedNodeId, "the held Esc keeps the selection")
    }

    @Test
    fun `the row menu renames, and an empty name names the layer from its content again`() = runComposeUiTest {
        val controller = show(
            groupDoc().let { doc ->
                doc.copy(slides = listOf(doc.slides.single().let { s -> s.copy(nodes = s.nodes.map { if (it.id == "footer") it.copy(name = "Credits") else it }) }))
            },
        )
        onNodeWithText("Credits", useUnmergedTree = true).assertExists()
        row("footer").performMouseInput {
            moveTo(center)
            press(MouseButton.Secondary)
            release(MouseButton.Secondary)
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-node-menu-rename-footer", useUnmergedTree = true).performClick()
        waitForIdle()
        field().assertIsFocused()
        field().performKeyInput { pressKey(Key.Delete) } // the whole name is selected
        waitForIdle()
        field().performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertNull(controller.node("footer").name)
        onNodeWithText("Footer", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `a right-clicked row takes the ring, so the tree's keys then act on it`() = runComposeUiTest {
        val controller = show()
        row("title").performClick()
        waitForIdle()
        assertTrue(highlighted().startsWith("Title"), highlighted())
        row("footer").performMouseInput {
            moveTo(center)
            press(MouseButton.Secondary)
            release(MouseButton.Secondary)
        }
        waitForIdle()
        assertEquals("footer", controller.selectedNodeId)
        assertTrue(highlighted().startsWith("Footer"), "the ring goes with the click: ${highlighted()}")
        list().performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithText("Duplicate", useUnmergedTree = true).assertDoesNotExist()

        list().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F6) } }
        waitForIdle()
        assertEquals("Footer", field().fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
        assertEquals("footer", controller.selectedNodeId, "the selection stays on the clicked row")
    }

    /** Opens the rename field on the first row, Title, and types [name] without saving it. */
    private fun ComposeUiTest.typeNameOfTitle(name: String) {
        list().requestFocus()
        waitForIdle()
        list().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F6) } }
        waitForIdle()
        field().performTextReplacement(name)
        waitForIdle()
    }

    private fun DocumentElementInspectorController.titleNames(): List<String?> =
        store.document.slides.map { slide -> slide.nodes.firstOrNull { it.id == "title" }?.name }

    /** Asserts that no rename is open or pending: the tree's own rename key opens the field again. */
    private fun ComposeUiTest.assertRenameEnded() {
        field().assertDoesNotExist()
        list().requestFocus()
        waitForIdle()
        list().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F6) } }
        waitForIdle()
        field().assertIsFocused()
    }

    @Test
    fun `a slide change saves the typed name on its own slide and closes the field`() {
        val first = SlideSpec(id = "s1", nodes = listOf(text("title", "Title")))
        val sameId = SlideSpec(id = "s2", nodes = listOf(text("title", "Other title").copy(name = "Other")))
        val noSuchId = SlideSpec(id = "s2", nodes = listOf(text("footer", "Footer")))
        for ((other, otherName) in listOf(sameId to "Other", noSuchId to null)) runComposeUiTest {
            val controller = show(groupDoc().copy(slides = listOf(first, other)))
            typeNameOfTitle("Typed")
            runOnIdle { controller.selectLocation("s2", 0) }
            waitForIdle()
            assertEquals(listOf("Typed", otherName), controller.titleNames(), "next to ${other.nodes.single().id}")
            assertRenameEnded()
            runOnIdle { controller.store.undo() }
            assertEquals(listOf(null, otherName), controller.titleNames(), "one undo step takes the name back")
        }
    }

    @Test
    fun `a layer that goes while its name is typed takes the rename with it`() {
        val without = groupDoc().let { doc -> doc.copy(slides = doc.slides.map { s -> s.copy(nodes = s.nodes.filter { it.id != "title" }) }) }
        class Removal(val how: String, val remove: DeckDocumentStore.() -> Unit, val bringBack: DeckDocumentStore.() -> Unit)
        val removals = listOf(
            Removal("undo", { undo() }, { redo() }),
            Removal("delete", { edit("Delete") { without } }, { undo() }),
            Removal("a change of the file", { applyExternalChange(without) }, { applyExternalChange(groupDoc()) }),
        )
        for (removal in removals) runComposeUiTest {
            val how = removal.how
            val controller = show(without)
            runOnIdle { controller.store.edit("Add") { groupDoc() } }
            waitForIdle()
            typeNameOfTitle("Typed")
            runOnIdle { removal.remove(controller.store) }
            waitForIdle()
            assertEquals(without, controller.store.document, "$how leaves no trace of the typed name")

            // The layer comes back: its field does not.
            runOnIdle { removal.bringBack(controller.store) }
            waitForIdle()
            assertEquals(groupDoc(), controller.store.document, how)
            assertRenameEnded()
        }
    }

    @Test
    fun `a multi-selection menu has no Rename`() = runComposeUiTest {
        val controller = show()
        runOnIdle { controller.selectNodes(setOf("title", "footer"), primaryId = "footer") }
        waitForIdle()
        row("footer").performMouseInput {
            moveTo(center)
            press(MouseButton.Secondary)
            release(MouseButton.Secondary)
        }
        waitForIdle()
        onNodeWithText("Duplicate", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-node-menu-rename-footer", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `range ids follow the visible rows in order, whichever way the range goes`() {
        val rows = buildLayerRows(groupDoc().slides.single().nodes, collapsed = emptySet())
        assertEquals(listOf("grp", "c1", "c2"), layersRangeIds(rows, 1, 3).toList())
        assertEquals(listOf("grp", "c1", "c2"), layersRangeIds(rows, 3, 1).toList())
        val collapsed = buildLayerRows(groupDoc().slides.single().nodes, collapsed = setOf("grp"))
        assertEquals(listOf("title", "grp", "footer"), layersRangeIds(collapsed, 0, 2).toList(), "hidden children stay out")
    }
}
