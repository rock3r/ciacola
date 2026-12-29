package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TableAlign
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The table data editor: the grid of cells that Edit Data… opens. */
@OptIn(ExperimentalTestApi::class)
class TableDataEditorTest {
    private val table = TablePayload(
        rows = listOf(listOf("Tool", "Cold"), listOf("Gradle", "41 s"), listOf("Maven", "63 s")),
        columnWidths = listOf(2.0, 1.0),
        columnAlign = listOf(TableAlign.Start, TableAlign.End),
    )

    private class Studio(val store: DeckDocumentStore, val controller: DocumentElementInspectorController) {
        fun node(id: String = "t") = store.document.slides.single().nodes.first { it.id == id }
        val rows get() = node().table!!.rows
    }

    private fun deck(vararg nodes: NodeSpec) =
        DeckDocument(id = "tables", slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())))

    private fun ComposeUiTest.show(document: DeckDocument, beat: Int = 0, isOpen: Boolean = true, isDark: Boolean = true): Studio {
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", beat)
        controller.selectNode("t")
        if (beat > 0) controller.editAllBuilds = false
        if (isOpen) controller.openTableData()
        setKeymapContent {
            CiacolaJewelTheme(isDark = isDark) {
                Box(Modifier.size(1000.dp, 740.dp)) {
                    Box(Modifier.width(388.dp).fillMaxHeight()) { DocumentElementInspectorUi(controller = controller) }
                    TableDataEditorHost(controller)
                }
            }
        }
        waitForIdle()
        return Studio(store, controller)
    }

    private fun ComposeUiTest.show(table: TablePayload, beat: Int = 0): Studio = show(deck(NodeSpec(id = "t", table = table)), beat)

    private fun ComposeUiTest.cell(row: Int, column: Int): SemanticsNodeInteraction = onNodeWithTag("ciacola-table-data-cell-$row-$column")

    private fun ComposeUiTest.type(row: Int, column: Int, text: String) {
        cell(row, column).performClick()
        cell(row, column).performTextReplacement(text)
        waitForIdle()
    }

    private fun ComposeUiTest.press(row: Int, column: Int, key: Key) {
        cell(row, column).performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.choose(menu: String, item: String) {
        onNodeWithTag("ciacola-table-data-$menu-menu").performMouseInput { click() }
        waitForIdle()
        onNodeWithTag("ciacola-table-data-$item", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    private fun SemanticsNodeInteraction.shownText(): String? =
        fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text

    @Test
    fun `Edit Data opens the grid with the first cell focused`() = runComposeUiTest {
        val studio = show(deck(NodeSpec(id = "t", table = table)), isOpen = false)
        press(onNodeWithTag("ciacola-table-edit-data"))
        assertNotNull(studio.controller.editedTable)
        cell(0, 0).assertIsFocused()
        assertEquals("63 s", cell(2, 1).shownText())
    }

    @Test
    fun `Edit Data is off with several tables selected`() = runComposeUiTest {
        val studio = show(deck(NodeSpec(id = "t", table = table), NodeSpec(id = "other", table = table)), isOpen = false)
        onNodeWithTag("ciacola-table-edit-data").assertIsEnabled()
        runOnIdle { studio.controller.selectNodes(setOf("t", "other"), primaryId = "t") }
        onNodeWithTag("ciacola-table-edit-data").assertIsNotEnabled()
    }

    @Test
    fun `Enter saves a cell in one undo step and goes to the cell below`() = runComposeUiTest {
        val studio = show(table)
        type(0, 1, "Warm")
        assertEquals(table.rows, studio.rows, "typing alone writes nothing")
        press(0, 1, Key.Enter)
        assertEquals("Warm", studio.rows[0][1])
        cell(1, 1).assertIsFocused()
        runOnIdle { studio.store.undo() }
        assertEquals(table.rows, studio.rows)
        waitForIdle()
        assertEquals("Cold", cell(0, 1).shownText())
        assertTrue(!studio.store.canUndo, "one undo step")
    }

    @Test
    fun `the undo key takes back a saved cell from the next one`() = runComposeUiTest {
        val studio = show(table)
        type(0, 0, "Build")
        press(0, 0, Key.Tab)
        assertEquals("Build", studio.rows[0][0])
        cell(0, 1).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) } }
        waitForIdle()
        assertEquals("Tool", studio.rows[0][0])
    }

    private fun ComposeUiTest.pressUndo(row: Int, column: Int, redo: Boolean = false) {
        cell(row, column).performKeyInput {
            withKeyDown(PrimaryModifierKey) { if (redo) withKeyDown(Key.ShiftLeft) { pressKey(Key.Z) } else pressKey(Key.Z) }
        }
        waitForIdle()
    }

    @Test
    fun `the redo key brings back typing that the undo key took away`() = runComposeUiTest {
        val studio = show(table)
        type(0, 0, "Build")
        press(0, 0, Key.Tab)
        runOnIdle { studio.store.undo() }
        cell(0, 1).performTextInput("X")
        waitForIdle()
        val typed = cell(0, 1).shownText()
        pressUndo(0, 1)
        assertEquals("Cold", cell(0, 1).shownText())
        pressUndo(0, 1, redo = true)
        assertEquals(typed, cell(0, 1).shownText())
        assertEquals("Tool", studio.rows[0][0], "the edit of another cell stays undone")
    }

    @Test
    fun `the undo key brings back a text that was typed and deleted`() = runComposeUiTest {
        val studio = show(table)
        type(0, 0, "Build")
        press(0, 0, Key.Tab)
        cell(0, 1).performTextInput("X")
        press(0, 1, Key.Backspace)
        assertEquals("Cold", cell(0, 1).shownText())
        pressUndo(0, 1)
        assertEquals("Build", studio.rows[0][0], "the saved cell stays")
    }

    @Test
    fun `undo and redo of saved cells do not mix with typing that was undone`() = runComposeUiTest {
        val studio = show(table)
        type(0, 0, "Build")
        press(0, 0, Key.Tab)
        cell(0, 1).performTextInput("X")
        waitForIdle()
        pressUndo(0, 1)
        pressUndo(0, 1)
        assertEquals("Tool", studio.rows[0][0])
        pressUndo(0, 1, redo = true)
        assertEquals("Build", studio.rows[0][0])
        assertEquals("Cold", cell(0, 1).shownText())
    }

    @Test
    fun `Tab and Shift Tab go through the cells and save, and an unchanged cell writes nothing`() = runComposeUiTest {
        val studio = show(table)
        type(0, 1, "Warm")
        press(0, 1, Key.Tab)
        cell(1, 0).assertIsFocused()
        assertEquals("Warm", studio.rows[0][1])
        cell(1, 0).performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
        waitForIdle()
        cell(0, 1).assertIsFocused()
        press(0, 1, Key.Tab)
        runOnIdle { studio.store.undo() }
        assertTrue(!studio.store.canUndo, "only the typed cell was written")
    }

    @Test
    fun `Esc puts the text back, and a second Esc closes the editor`() = runComposeUiTest {
        val studio = show(table)
        type(1, 0, "typed")
        press(1, 0, Key.Escape)
        assertEquals("Gradle", cell(1, 0).shownText())
        assertNotNull(studio.controller.editedTable)
        press(1, 0, Key.Escape)
        assertNull(studio.controller.editedTable)
        onNodeWithTag(TableDataEditorTags.DIALOG).assertDoesNotExist()
        assertEquals(table.rows, studio.rows)
    }

    @Test
    fun `Close saves the typed text`() = runComposeUiTest {
        val studio = show(table)
        type(2, 0, "Bazel")
        onNodeWithTag(TableDataEditorTags.CLOSE).performClick()
        waitForIdle()
        assertNull(studio.controller.editedTable)
        assertEquals("Bazel", studio.rows[2][0])
    }

    @Test
    fun `a row inserted above a header is a header, and a deleted row takes the focus to the next one`() = runComposeUiTest {
        val studio = show(table)
        cell(0, 1).performClick()
        choose("row", "insert-row-above")
        assertEquals(listOf(listOf("", "")) + table.rows, studio.rows)
        assertEquals(2, studio.node().table!!.headerRows)
        cell(0, 1).assertIsFocused()
        choose("row", "delete-row")
        assertEquals(table, studio.node().table)
        cell(2, 0).performClick()
        choose("row", "insert-row-below")
        cell(3, 0).assertIsFocused()
        choose("row", "delete-row")
        cell(2, 0).assertIsFocused()
        assertEquals(table, studio.node().table)
    }

    @Test
    fun `a column moves the widths, the alignments and the header count`() = runComposeUiTest {
        val studio = show(table.copy(headerColumns = 1))
        cell(0, 0).performClick()
        choose("column", "insert-column-before")
        with(studio.node().table!!) {
            assertEquals(listOf("", "Tool", "Cold"), rows[0])
            assertEquals(listOf(2.0, 2.0, 1.0), columnWidths)
            assertEquals(listOf(TableAlign.Start, TableAlign.Start, TableAlign.End), columnAlign)
            assertEquals(2, headerColumns)
        }
        runOnIdle { studio.store.undo() }
        assertEquals(table.copy(headerColumns = 1), studio.node().table, "one undo step")
        waitForIdle()
        cell(0, 0).performClick()
        choose("column", "delete-column")
        with(studio.node().table!!) {
            assertEquals(listOf("Cold"), rows[0])
            assertEquals(listOf(1.0), columnWidths)
            assertEquals(listOf(TableAlign.End), columnAlign)
            assertEquals(0, headerColumns)
        }
    }

    @Test
    fun `typed text is saved before a row goes in`() = runComposeUiTest {
        val studio = show(table)
        type(1, 0, "Bazel")
        choose("row", "insert-row-above")
        assertEquals(listOf(listOf("Tool", "Cold"), listOf("", ""), listOf("Bazel", "41 s"), listOf("Maven", "63 s")), studio.rows)
    }

    @Test
    fun `the last row and the last column cannot be deleted`() = runComposeUiTest {
        val studio = show(TablePayload(rows = listOf(listOf("only"))))
        cell(0, 0).performClick()
        choose("row", "delete-row")
        assertEquals(listOf(listOf("only")), studio.rows)
        assertTrue(!studio.store.canUndo)
    }

    @Test
    fun `a pasted block grows the table in one undo step`() = runComposeUiTest {
        val studio = show(table)
        cell(2, 1).performClick()
        cell(2, 1).performTextInput("1\t2\t3\n4\t\"5\na\"\t6\n")
        waitForIdle()
        assertEquals(
            listOf(
                listOf("Tool", "Cold", "", ""),
                listOf("Gradle", "41 s", "", ""),
                listOf("Maven", "1", "2", "3"),
                listOf("", "4", "5\na", "6"),
            ),
            studio.rows,
        )
        assertEquals("1", cell(2, 1).shownText())
        runOnIdle { studio.store.undo() }
        assertEquals(table, studio.node().table)
    }

    @Test
    fun `plain text goes into the field`() = runComposeUiTest {
        val studio = show(TablePayload(rows = listOf(listOf(""), listOf("b"))))
        cell(0, 0).performClick()
        cell(0, 0).performTextInput("one line\n")
        waitForIdle()
        assertEquals("one line", cell(0, 0).shownText())
        press(0, 0, Key.Enter)
        assertEquals(listOf(listOf("one line"), listOf("b")), studio.rows)
    }

    @Test
    fun `a cell keeps its line breaks when the focus goes through it`() = runComposeUiTest {
        val studio = show(TablePayload(rows = listOf(listOf("one\ntwo"), listOf("b"))))
        cell(0, 0).performClick()
        press(0, 0, Key.Tab)
        assertEquals("one\ntwo", studio.rows[0][0])
        assertTrue(!studio.store.canUndo)
    }

    @Test
    fun `a short row grows only up to the edited cell`() = runComposeUiTest {
        val studio = show(TablePayload(rows = listOf(listOf("a", "b", "c"), listOf("d"), listOf("e"))))
        type(1, 1, "x")
        press(1, 1, Key.Enter)
        assertEquals(listOf(listOf("a", "b", "c"), listOf("d", "x"), listOf("e")), studio.rows)
    }

    @Test
    fun `an empty table offers a first cell`() = runComposeUiTest {
        val studio = show(TablePayload())
        onNodeWithTag(TableDataEditorTags.ADD_CELL).performClick()
        waitForIdle()
        assertEquals(listOf(listOf("")), studio.rows)
        cell(0, 0).assertIsFocused()
    }

    @Test
    fun `an edit on a later build goes to that build`() = runComposeUiTest {
        val studio = show(table, beat = 1)
        type(1, 1, "6 s")
        press(1, 1, Key.Enter)
        assertEquals(table.rows, studio.rows, "the first build keeps its cells")
        assertEquals("6 s", JsonMergePatch.resolveNodeAtBeat(studio.node(), 1).table!!.cell(1, 1))
    }

    @Test
    fun `a reload shows its cells and the typed text goes to the cell where it was typed`() = runComposeUiTest {
        val studio = show(table)
        type(1, 0, "typed")
        val reloaded = listOf(listOf("New", "row")) + table.rows.take(2) + listOf(listOf("Maven", "9 s"))
        runOnIdle { studio.store.applyExternalChange(deck(NodeSpec(id = "t", table = table.copy(rows = reloaded)))) }
        waitForIdle()
        assertEquals("New", cell(0, 0).shownText())
        assertEquals("typed", cell(1, 0).shownText())
        press(1, 0, Key.Enter)
        assertEquals(listOf(listOf("New", "row"), listOf("Tool", "Cold"), listOf("typed", "41 s"), listOf("Maven", "9 s")), studio.rows)
    }

    @Test
    fun `typed text for a cell that a reload removed is dropped`() = runComposeUiTest {
        val studio = show(table)
        type(2, 0, "typed")
        val reloaded = table.rows.take(2)
        runOnIdle { studio.store.applyExternalChange(deck(NodeSpec(id = "t", table = table.copy(rows = reloaded)))) }
        waitForIdle()
        assertEquals(reloaded, studio.rows)
        cell(1, 0).assertIsFocused()
    }

    @Test
    fun `selecting another table closes the editor and saves the typed text to its own table`() = runComposeUiTest {
        val studio = show(deck(NodeSpec(id = "t", table = table), NodeSpec(id = "other", table = table)))
        type(1, 0, "typed")
        runOnIdle { studio.controller.selectNode("other") }
        waitForIdle()
        assertNull(studio.controller.editedTable)
        assertEquals("typed", studio.rows[1][0])
        assertEquals(table, studio.node("other").table)
    }

    @Test
    fun `a read only deck disables the editor and its button`() = runComposeUiTest {
        val studio = show(table)
        runOnIdle { studio.store.markReadOnlyNewerFormat(foundVersion = 99, supportedVersion = 1, message = "newer") }
        waitForIdle()
        cell(0, 0).assertIsNotEnabled()
        runOnIdle { studio.controller.editedTable = null }
        waitForIdle()
        onNodeWithTag("ciacola-table-edit-data").assertIsNotEnabled()
        runOnIdle { studio.controller.openTableData() }
        assertNull(studio.controller.editedTable)
    }

    @Test
    fun `a big table draws only the cells in view and scrolls to the focus`() = runComposeUiTest {
        show(TablePayload(rows = List(30) { r -> List(12) { c -> "$r/$c" } }))
        cell(29, 11).assertDoesNotExist()
        for (column in 0 until 11) press(0, column, Key.Tab)
        cell(0, 11).assertIsFocused()
        for (row in 0 until 29) press(row, 11, Key.Enter)
        cell(29, 11).assertIsFocused()
        cell(0, 0).assertDoesNotExist()
    }

    /** Set `CIACOLA_TABLE_DATA_SCREENSHOTS_DIR` to save the pictures there. */
    @Test
    fun `the open editor draws in both themes`() {
        for (isDark in listOf(true, false)) runComposeUiTest {
            val rows = List(16) { r -> List(8) { c -> if (r == 0) "Column ${c + 1}" else if (c == 0) "Row $r" else "$r × $c" } }
            val shown = table.copy(rows = rows.toMutableList().also { it[3] = listOf("Two\nlines", "short") }, headerColumns = 1)
            show(deck(NodeSpec(id = "t", table = shown)), isDark = isDark)
            cell(2, 1).performClick()
            waitForIdle()
            val image = onNodeWithTag(TableDataEditorTags.DIALOG).captureToImage().toAwtImage()
            assertTrue(image.width > 0 && image.height > 0)
            val dir = System.getenv("CIACOLA_TABLE_DATA_SCREENSHOTS_DIR")?.takeIf { it.isNotBlank() } ?: return@runComposeUiTest
            File(dir).mkdirs()
            ImageIO.write(image, "png", File(dir, "table-data-${if (isDark) "dark" else "light"}.png"))
        }
    }
}
