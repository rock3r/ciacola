package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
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
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The chart data editor: the grid of categories, series and values that Edit Data… opens. */
@OptIn(ExperimentalTestApi::class)
class ChartDataEditorTest {
    private val chart = ChartPayload(
        categories = listOf("Q1", "Q2", "Q3"),
        series = listOf(ChartSeries("2025", listOf(12.0, 18.5, 15.0)), ChartSeries("2026", listOf(14.0, 21.0, 19.0))),
    )

    private class Studio(val store: DeckDocumentStore, val controller: DocumentElementInspectorController) {
        fun node(id: String = "c") = store.document.slides.single().nodes.first { it.id == id }
        val chart get() = node().chart!!
        fun values(series: Int) = chart.series[series].values
    }

    private fun deck(vararg nodes: NodeSpec) =
        DeckDocument(id = "charts", slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())))

    private fun ComposeUiTest.show(document: DeckDocument, beat: Int = 0, isOpen: Boolean = true, isDark: Boolean = true): Studio {
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", beat)
        controller.selectNode("c")
        if (beat > 0) controller.editAllBuilds = false
        if (isOpen) controller.openDataEditor()
        setKeymapContent {
            CiacolaJewelTheme(isDark = isDark) {
                Box(Modifier.size(1000.dp, 740.dp)) {
                    Box(Modifier.width(388.dp).fillMaxHeight()) { DocumentElementInspectorUi(controller = controller) }
                    DataEditorHost(controller)
                }
            }
        }
        waitForIdle()
        return Studio(store, controller)
    }

    private fun ComposeUiTest.show(chart: ChartPayload, beat: Int = 0): Studio = show(deck(NodeSpec(id = "c", chart = chart)), beat)

    private fun ComposeUiTest.cell(row: Int, column: Int): SemanticsNodeInteraction = onNodeWithTag("ciacola-chart-data-cell-$row-$column")

    private fun ComposeUiTest.type(row: Int, column: Int, text: String) {
        cell(row, column).performClick()
        cell(row, column).performTextReplacement(text)
        waitForIdle()
    }

    private fun ComposeUiTest.press(row: Int, column: Int, key: Key) {
        cell(row, column).performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.paste(row: Int, column: Int, text: String) {
        cell(row, column).performClick()
        cell(row, column).performTextInput(text)
        waitForIdle()
    }

    private fun ComposeUiTest.choose(menu: String, item: String) {
        onNodeWithTag("ciacola-chart-data-$menu-menu").performMouseInput { click() }
        waitForIdle()
        onNodeWithTag("ciacola-chart-data-$item", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    private fun SemanticsNodeInteraction.shownText(): String? =
        fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text

    private fun SemanticsNodeInteraction.hasError(): Boolean = SemanticsProperties.Error in fetchSemanticsNode().config

    @Test
    fun `Edit Data opens the grid with the first series name focused`() = runComposeUiTest {
        val studio = show(deck(NodeSpec(id = "c", chart = chart)), isOpen = false)
        press(onNodeWithTag("ciacola-chart-edit-data"))
        assertNotNull(studio.controller.editedData)
        cell(0, 1).assertIsFocused()
        assertEquals("2025", cell(0, 1).shownText())
        assertEquals("Q3", cell(3, 0).shownText())
        assertEquals("18.5", cell(2, 1).shownText())
        assertEquals("19", cell(3, 2).shownText())
    }

    @Test
    fun `Edit Data is off with several charts selected`() = runComposeUiTest {
        val studio = show(deck(NodeSpec(id = "c", chart = chart), NodeSpec(id = "other", chart = chart)), isOpen = false)
        onNodeWithTag("ciacola-chart-edit-data").assertIsEnabled()
        runOnIdle { studio.controller.selectNodes(setOf("c", "other"), primaryId = "c") }
        onNodeWithTag("ciacola-chart-edit-data").assertIsNotEnabled()
    }

    @Test
    fun `Enter saves a value in one undo step and goes to the cell below`() = runComposeUiTest {
        val studio = show(chart)
        type(1, 1, "12,75")
        assertEquals(chart, studio.chart, "typing alone writes nothing")
        press(1, 1, Key.Enter)
        assertEquals(listOf(12.75, 18.5, 15.0), studio.values(0))
        assertEquals("12.75", cell(1, 1).shownText())
        cell(2, 1).assertIsFocused()
        runOnIdle { studio.store.undo() }
        assertEquals(chart, studio.chart)
        waitForIdle()
        assertEquals("12", cell(1, 1).shownText())
        assertTrue(!studio.store.canUndo, "one undo step")
    }

    @Test
    fun `a category and a series get another name`() = runComposeUiTest {
        val studio = show(chart)
        type(0, 2, "Plan")
        press(0, 2, Key.Tab)
        cell(1, 0).assertIsFocused()
        type(1, 0, "Spring")
        press(1, 0, Key.Enter)
        assertEquals(listOf("2025", "Plan"), studio.chart.series.map { it.name })
        assertEquals(listOf("Spring", "Q2", "Q3"), studio.chart.categories)
        assertEquals(chart.series.map { it.values }, studio.chart.series.map { it.values })
    }

    @Test
    fun `the undo key takes back a saved value from the next cell`() = runComposeUiTest {
        val studio = show(chart)
        type(1, 1, "99")
        press(1, 1, Key.Tab)
        assertEquals(99.0, studio.values(0)[0])
        cell(1, 2).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) } }
        waitForIdle()
        assertEquals(chart, studio.chart)
    }

    @Test
    fun `a text that is no number shows an error and the old value comes back`() = runComposeUiTest {
        val studio = show(chart)
        assertFalse(cell(1, 1).hasError())
        type(1, 1, "twelve")
        assertTrue(cell(1, 1).hasError())
        press(1, 1, Key.Enter)
        cell(1, 1).assertIsFocused()
        assertEquals("twelve", cell(1, 1).shownText(), "Enter stays, so the person can correct it")
        press(1, 1, Key.Tab)
        cell(1, 2).assertIsFocused()
        assertEquals("12", cell(1, 1).shownText())
        assertFalse(cell(1, 1).hasError())
        assertTrue(!studio.store.canUndo)
    }

    @Test
    fun `an emptied last value makes the series shorter`() = runComposeUiTest {
        val studio = show(chart)
        type(3, 1, "")
        assertFalse(cell(3, 1).hasError())
        press(3, 1, Key.Tab)
        assertEquals(listOf(12.0, 18.5), studio.values(0))
        assertEquals("", cell(3, 1).shownText())
        assertEquals(chart.series[1], studio.chart.series[1])
    }

    @Test
    fun `an emptied value in the middle comes back`() = runComposeUiTest {
        val studio = show(chart)
        type(2, 1, "")
        assertTrue(cell(2, 1).hasError())
        press(2, 1, Key.Tab)
        assertEquals("18.5", cell(2, 1).shownText())
        assertTrue(!studio.store.canUndo)
    }

    @Test
    fun `a value after the end of a short series fills the places between`() = runComposeUiTest {
        val studio = show(chart.copy(series = listOf(ChartSeries("s", listOf(1.0)), chart.series[1])))
        assertEquals("", cell(3, 1).shownText())
        type(3, 1, "5")
        press(3, 1, Key.Enter)
        assertEquals(listOf(1.0, 0.0, 5.0), studio.values(0))
        assertEquals("0", cell(2, 1).shownText())
    }

    @Test
    fun `the category menu inserts and deletes and leaves the colours of the series alone`() = runComposeUiTest {
        val colored = chart.copy(colors = listOf("accent", "#112233"))
        val studio = show(colored)
        cell(2, 1).performClick()
        choose("row", "insert-row-above")
        assertEquals(listOf("Q1", "Category 4", "Q2", "Q3"), studio.chart.categories)
        assertEquals(listOf(12.0, 0.0, 18.5, 15.0), studio.values(0))
        assertEquals(colored.colors, studio.chart.colors)
        cell(2, 1).assertIsFocused()
        choose("row", "delete-row")
        assertEquals(colored, studio.chart)
        cell(3, 1).performClick()
        choose("row", "insert-row-below")
        cell(4, 1).assertIsFocused()
        assertEquals(listOf(12.0, 18.5, 15.0, 0.0), studio.values(0))
    }

    @Test
    fun `the series menu inserts and deletes and the other series keep their colour`() = runComposeUiTest {
        val colored = chart.copy(colors = listOf("#445566", "#112233"))
        val studio = show(colored)
        cell(1, 1).performClick()
        choose("column", "insert-column-after")
        assertEquals(listOf("2025", "Series 3", "2026"), studio.chart.series.map { it.name })
        assertEquals(listOf(0.0, 0.0, 0.0), studio.values(1))
        assertEquals(listOf("#445566", "accent", "#112233"), studio.chart.colors)
        cell(1, 2).assertIsFocused()
        runOnIdle { studio.store.undo() }
        assertEquals(colored, studio.chart, "one undo step")
        waitForIdle()
        cell(1, 1).performClick()
        choose("column", "delete-column")
        assertEquals(listOf(chart.series[1]), studio.chart.series)
        assertEquals(listOf("#112233"), studio.chart.colors)
    }

    @Test
    fun `the row of names and the column of categories stay`() {
        val refused = listOf("row" to "delete-row", "row" to "insert-row-above", "column" to "delete-column", "column" to "insert-column-before")
        for ((menu, item) in refused) runComposeUiTest {
            val studio = show(chart)
            if (menu == "row") cell(0, 1).performClick() else cell(1, 0).performClick()
            choose(menu, item)
            assertEquals(chart, studio.chart, item)
            assertTrue(!studio.store.canUndo, item)
        }
    }

    @Test
    fun `a category goes in below the names`() = runComposeUiTest {
        val studio = show(chart)
        cell(0, 1).performClick()
        choose("row", "insert-row-below")
        assertEquals(listOf("Category 4", "Q1", "Q2", "Q3"), studio.chart.categories)
        cell(1, 1).assertIsFocused()
    }

    @Test
    fun `the last category and the last series cannot be deleted`() = runComposeUiTest {
        val one = ChartPayload(categories = listOf("Q1"), series = listOf(ChartSeries("s", listOf(1.0))))
        val studio = show(one)
        cell(1, 1).performClick()
        choose("row", "delete-row")
        assertEquals(one, studio.chart)
        assertTrue(!studio.store.canUndo)
    }

    @Test
    fun `the corner is no field and the keys go around it`() = runComposeUiTest {
        show(chart)
        assertFalse(SemanticsActions.SetText in cell(0, 0).fetchSemanticsNode().config)
        cell(1, 0).performClick()
        cell(1, 0).performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
        waitForIdle()
        cell(0, 2).assertIsFocused()
        press(0, 2, Key.Tab)
        cell(1, 0).assertIsFocused()
    }

    @Test
    fun `a block with names pasted next to the corner fills the whole chart`() {
        for ((row, column) in listOf(0 to 1, 1 to 0)) runComposeUiTest {
            val studio = show(chart)
            paste(row, column, "\tNorth\tSouth\tWest\nJan\t1\t2\t3\nFeb\t4\t5\t6\n")
            assertEquals(listOf("Jan", "Feb", "Q3"), studio.chart.categories)
            assertEquals(listOf("North", "South", "West"), studio.chart.series.map { it.name })
            assertEquals(listOf(listOf(1.0, 4.0, 15.0), listOf(2.0, 5.0, 19.0), listOf(3.0, 6.0, 0.0)), studio.chart.series.map { it.values })
            runOnIdle { studio.store.undo() }
            assertEquals(chart, studio.chart, "one undo step")
        }
    }

    @Test
    fun `a pasted block of values grows the chart`() = runComposeUiTest {
        val studio = show(chart)
        paste(3, 2, "1,5\t2\nno number\t4\n")
        assertEquals(listOf("Q1", "Q2", "Q3", "Category 4"), studio.chart.categories)
        assertEquals(listOf("2025", "2026", "Series 3"), studio.chart.series.map { it.name })
        assertEquals(
            listOf(listOf(12.0, 18.5, 15.0, 0.0), listOf(14.0, 21.0, 1.5, 0.0), listOf(0.0, 0.0, 2.0, 4.0)),
            studio.chart.series.map { it.values },
        )
        assertEquals("1.5", cell(3, 2).shownText())
    }

    @Test
    fun `an edit on a later build goes to that build`() = runComposeUiTest {
        val studio = show(chart, beat = 1)
        type(1, 1, "30")
        press(1, 1, Key.Enter)
        assertEquals(chart, studio.chart, "the first build keeps its values")
        val later = JsonMergePatch.resolveNodeAtBeat(studio.node(), 1).chart!!
        assertEquals(listOf(30.0, 18.5, 15.0), later.series[0].values)
        assertEquals(chart.categories, later.categories)
    }

    @Test
    fun `a pie says that it draws only the first series`() = runComposeUiTest {
        val studio = show(chart)
        onNodeWithTag(ChartDataEditorTags.PIE_NOTE).assertDoesNotExist()
        runOnIdle { studio.controller.setChartType(ChartType.Pie) }
        onNodeWithTag(ChartDataEditorTags.PIE_NOTE).assertExists()
        cell(1, 2).assertIsEnabled()
        cell(0, 2).performClick()
        choose("column", "delete-column")
        onNodeWithTag(ChartDataEditorTags.PIE_NOTE).assertDoesNotExist()
    }

    @Test
    fun `values after the last category are not shown but named`() = runComposeUiTest {
        val studio = show(chart.copy(categories = listOf("Q1", "Q2")))
        onNodeWithTag(ChartDataEditorTags.EXTRA_VALUES_NOTE).assertExists()
        cell(3, 1).assertDoesNotExist()
        type(2, 1, "7")
        press(2, 1, Key.Enter)
        assertEquals(listOf(12.0, 7.0, 15.0), studio.values(0))
    }

    @Test
    fun `an empty chart offers a first category and series`() = runComposeUiTest {
        val studio = show(ChartPayload())
        onNodeWithTag(ChartDataEditorTags.ADD_DATA).performClick()
        waitForIdle()
        assertEquals(listOf("Category 1"), studio.chart.categories)
        assertEquals(listOf(ChartSeries("Series 1", listOf(0.0))), studio.chart.series)
        cell(0, 1).assertIsFocused()
    }

    @Test
    fun `typed text goes to its own category after a reload`() = runComposeUiTest {
        val studio = show(chart)
        type(1, 1, "7")
        val reloaded = chart.withCategoryInserted(0)
        runOnIdle { studio.store.applyExternalChange(deck(NodeSpec(id = "c", chart = reloaded))) }
        waitForIdle()
        press(1, 1, Key.Enter)
        assertEquals(listOf(0.0, 7.0, 18.5, 15.0), studio.values(0))
    }

    @Test
    fun `a read only deck disables the editor and its button`() = runComposeUiTest {
        val studio = show(chart)
        runOnIdle { studio.store.markReadOnlyNewerFormat(foundVersion = 99, supportedVersion = 1, message = "newer") }
        waitForIdle()
        cell(1, 1).assertIsNotEnabled()
        runOnIdle { studio.controller.editedData = null }
        waitForIdle()
        onNodeWithTag("ciacola-chart-edit-data").assertIsNotEnabled()
        runOnIdle { studio.controller.openDataEditor() }
        assertNull(studio.controller.editedData)
    }

    /** Set `CIACOLA_CHART_DATA_SCREENSHOTS_DIR` to save the pictures there. */
    @Test
    fun `the open editor draws in both themes`() {
        for (isDark in listOf(true, false)) {
            picture("chart-data", isDark, chart.copy(series = chart.series + ChartSeries("Short", listOf(-3.25)))) {
                type(2, 1, "no number")
            }
            picture("chart-data-pie", isDark, chart.copy(type = ChartType.Pie, categories = chart.categories.take(2))) {}
            picture("chart-data-empty", isDark, ChartPayload()) {}
        }
    }

    private fun picture(name: String, isDark: Boolean, chart: ChartPayload, prepare: ComposeUiTest.() -> Unit) = runComposeUiTest {
        show(deck(NodeSpec(id = "c", chart = chart)), isDark = isDark)
        prepare()
        waitForIdle()
        val image = onNodeWithTag(ChartDataEditorTags.DIALOG).captureToImage().toAwtImage()
        assertTrue(image.width > 0 && image.height > 0)
        val dir = System.getenv("CIACOLA_CHART_DATA_SCREENSHOTS_DIR")?.takeIf { it.isNotBlank() } ?: return@runComposeUiTest
        File(dir).mkdirs()
        ImageIO.write(image, "png", File(dir, "$name-${if (isDark) "dark" else "light"}.png"))
    }
}
