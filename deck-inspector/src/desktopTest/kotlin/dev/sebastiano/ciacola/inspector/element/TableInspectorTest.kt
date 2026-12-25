package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TablePayload
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The table inspector writes header counts and banding on the base at beat 0 and as a change on later beats (#166). */
@OptIn(ExperimentalTestApi::class)
class TableInspectorTest {

    @Test
    fun `the Design pane shows a Table section whose checkbox turns banding off`() = runComposeUiTest {
        val table = TablePayload(rows = listOf(listOf("Tool", "Cold"), listOf("Gradle", "41 s"), listOf("Maven", "63 s")), banded = true)
        val doc = DeckDocument(id = "tables", slides = listOf(SlideSpec(id = "s1", nodes = listOf(NodeSpec(id = "t", table = table)))))
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode("t")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(388.dp, 4000.dp)) { DocumentElementInspectorUi(controller = controller) }
            }
        }
        onNodeWithTag("ciacola-doc-table-section").assertExists()
        onNodeWithText("3 rows × 2 columns").assertExists()
        onNodeWithTag("ciacola-scrub-box-ciacola-table-headerRows", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-table-banded").performClick()
        waitForIdle()
        assertFalse(store.document.slides.single().nodes.single().table!!.banded)
    }

    @Test
    fun `a header count for several tables stays within the size of each`() = runComposeUiTest {
        val large = TablePayload(rows = List(4) { listOf("a", "b") })
        val small = TablePayload(rows = List(2) { listOf("a", "b") })
        val doc = DeckDocument(id = "tables", slides = listOf(SlideSpec(id = "s1", nodes = listOf(NodeSpec(id = "large", table = large), NodeSpec(id = "small", table = small)))))
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNodes(setOf("large", "small"), primaryId = "large")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(388.dp, 4000.dp)) { DocumentElementInspectorUi(controller = controller) }
            }
        }
        val rows = onNodeWithTag("ciacola-scrub-input-ciacola-table-headerRows", useUnmergedTree = true)
        rows.performClick()
        rows.performTextReplacement("3")
        rows.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(listOf(3, 2), store.document.slides.single().nodes.map { it.table?.headerRows })
        runOnIdle { store.undo() }
        assertEquals(listOf(1, 1), store.document.slides.single().nodes.map { it.table?.headerRows }, "one undo step")
    }

    private val small = TablePayload(rows = List(2) { listOf("a", "b") }, headerRows = 1, headerColumns = 0)

    /** A small and a large table that differ in every row of the section, both selected, the small one first. */
    private fun ComposeUiTest.showDifferentTables(): DeckDocumentStore =
        showTables(small, TablePayload(rows = List(4) { listOf("a", "b", "c", "d") }, headerRows = 2, headerColumns = 1, banded = true))

    private fun ComposeUiTest.showTables(first: TablePayload, second: TablePayload): DeckDocumentStore {
        val doc = DeckDocument(id = "tables", slides = listOf(SlideSpec(id = "s1", nodes = listOf(NodeSpec(id = "first", table = first), NodeSpec(id = "second", table = second)))))
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNodes(setOf("first", "second"), primaryId = "first")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(388.dp, 4000.dp)) { DocumentElementInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        return store
    }

    private fun <T> DeckDocumentStore.tables(read: (TablePayload) -> T) = document.slides.single().nodes.map { read(it.table!!) }

    private fun ComposeUiTest.assertMixedThenType(field: String, value: String) {
        onNodeWithTag("ciacola-scrub-placeholder-ciacola-table-$field", useUnmergedTree = true).assertTextEquals("Mixed")
        val input = onNodeWithTag("ciacola-scrub-input-ciacola-table-$field", useUnmergedTree = true)
        input.performClick()
        input.performTextReplacement(value)
        input.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
    }

    @Test
    fun `the summary of tables of different sizes gives no size`() = runComposeUiTest {
        showDifferentTables()
        onNodeWithTag("ciacola-table-summary").assertTextEquals("Mixed sizes")
    }

    @Test
    fun `the summary of tables of the same size gives their size`() = runComposeUiTest {
        showTables(small, small.copy(banded = true))
        onNodeWithTag("ciacola-table-summary").assertTextEquals("2 rows × 2 columns")
    }

    @Test
    fun `different header rows show Mixed, and a count reaches each table within its size`() = runComposeUiTest {
        val store = showDifferentTables()
        assertMixedThenType("headerRows", "3")
        assertEquals(listOf(2, 3), store.tables { it.headerRows })
        runOnIdle { store.undo() }
        assertEquals(listOf(1, 2), store.tables { it.headerRows }, "one undo step")
    }

    @Test
    fun `different header columns show Mixed, and a count reaches each table within its size`() = runComposeUiTest {
        val store = showDifferentTables()
        assertMixedThenType("headerColumns", "3")
        assertEquals(listOf(2, 3), store.tables { it.headerColumns })
    }

    @Test
    fun `a banded table next to a plain one is in between, and a click bands both`() = runComposeUiTest {
        val store = showDifferentTables()
        toggle("ciacola-table-banded").assert(mixedState)
        press(toggle("ciacola-table-banded"))
        assertEquals(listOf(true, true), store.tables { it.banded })
        runOnIdle { store.undo() }
        assertEquals(listOf(false, true), store.tables { it.banded }, "one undo step")
    }

    @Test
    fun `table fields edit the base on beat 0 and a change build on later beats`() {
        val table = TablePayload(rows = listOf(listOf("Tool", "Cold"), listOf("Gradle", "41 s"), listOf("Maven", "63 s")))
        val doc = DeckDocument(
            id = "tables",
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(NodeSpec(id = "t", table = table)))),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        fun node() = store.document.slides.first().nodes.first()

        c.selectLocation("s1", 0)
        c.selectNode("t")
        assertTrue(c.setTableField("headerColumns", JsonPrimitive(1)))
        assertTrue(c.setTableField("banded", JsonPrimitive(true)))
        assertEquals(1, node().table?.headerColumns)
        assertTrue(node().table?.banded == true)
        assertEquals(table.rows, node().table?.rows, "only the edited fields change")
        assertTrue(c.setTableField("banded", null))
        assertFalse(node().table!!.banded, "clearing a field restores its default")

        c.selectLocation("s1", 1)
        c.selectNode("t")
        c.editAllBuilds = false // This build, chosen explicitly.
        assertTrue(c.setTableField("headerRows", JsonPrimitive(0)))
        assertEquals(1, node().table?.headerRows, "beat 1 must not rewrite the base")
        assertTrue(node().builds.filterIsInstance<Build.Change>().single { it.beat == 1 }.set.containsKey("table"))
        assertEquals(0, JsonMergePatch.resolveNodeAtBeat(node(), 1).table?.headerRows)
    }
}
