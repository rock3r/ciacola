package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The edits of a chart's categories, series and values, without any UI. */
class ChartDataOpsTest {
    private fun series(name: String, vararg values: Double) = ChartSeries(name, values.toList())

    private val chart = ChartPayload(
        categories = listOf("Q1", "Q2", "Q3"),
        series = listOf(series("A", 1.0, 2.5, 3.0), series("B", 4.0)),
    )

    private val ChartPayload.values get() = series.map { it.values }

    @Test
    fun `the rows have the series names on top and the categories at the start`() {
        assertEquals(
            listOf(listOf("", "A", "B"), listOf("Q1", "1", "4"), listOf("Q2", "2.5", ""), listOf("Q3", "3", "")),
            chart.dataRows(),
        )
    }

    @Test
    fun `a cell edit changes a name, a category or a value`() {
        assertEquals("X", chart.withCell(0, 1, "X").series[0].name)
        assertEquals(listOf("Q1", "X", "Q3"), chart.withCell(2, 0, "X").categories)
        assertEquals(listOf(1.0, 12.5, 3.0), chart.withCell(2, 1, "12.50").values[0])
        assertEquals(listOf(4.0, 0.0, 7.0), chart.withCell(3, 2, "7").values[1], "0 for the places between")
        assertSame(chart, chart.withCell(0, 0, "X"))
        assertSame(chart, chart.withCell(4, 1, "1"))
        assertSame(chart, chart.withCell(1, 3, "1"))
        assertSame(chart, chart.withCell(1, 1, "abc"))
    }

    @Test
    fun `only the last value of a series can be emptied`() {
        assertTrue(chart.acceptsCell(3, 1, ""))
        assertEquals(listOf(1.0, 2.5), chart.withCell(3, 1, " ").values[0])
        assertFalse(chart.acceptsCell(2, 1, ""))
        assertSame(chart, chart.withCell(2, 1, ""))
        assertTrue(chart.acceptsCell(1, 2, ""), "the last value of a short series")
        assertEquals(emptyList(), chart.withCell(1, 2, "").values[1])
        assertTrue(chart.acceptsCell(0, 1, "") && chart.acceptsCell(1, 0, "abc"), "a name can be any text")
    }

    @Test
    fun `values after the last category are not lost`() {
        val long = chart.copy(series = listOf(series("A", 1.0, 2.0, 3.0, 9.0)))
        assertEquals(4, long.dataRows().size)
        assertFalse(long.acceptsCell(3, 1, ""), "it would take the hidden value with it, or show it")
        assertEquals(listOf(1.0, 2.0, 7.0, 9.0), long.withCell(3, 1, "7").values[0])
        assertEquals(listOf(1.0, 2.0, 3.0, 0.0, 9.0), long.withCategoryInserted(3).values[0])
        assertEquals(listOf(2.0, 3.0, 9.0), long.withCategoryDeleted(0).values[0])
    }

    @Test
    fun `a new category has 0 in the series that go on up to it`() {
        val inserted = chart.withCategoryInserted(1)
        assertEquals(listOf("Q1", "Category 4", "Q2", "Q3"), inserted.categories)
        assertEquals(listOf(listOf(1.0, 0.0, 2.5, 3.0), listOf(4.0)), inserted.values)
        assertEquals(listOf(listOf(1.0, 2.5, 3.0, 0.0), listOf(4.0)), chart.withCategoryInserted(3).values)
        assertEquals(listOf(0.0, 4.0), chart.withCategoryInserted(0).values[1])
        assertSame(chart, chart.withCategoryInserted(4))
        assertSame(chart, chart.withCategoryInserted(-1))
    }

    @Test
    fun `a deleted category takes its values with it, and the last one stays`() {
        val deleted = chart.withCategoryDeleted(1)
        assertEquals(listOf("Q1", "Q3"), deleted.categories)
        assertEquals(listOf(listOf(1.0, 3.0), listOf(4.0)), deleted.values)
        val one = ChartPayload(categories = listOf("Q1"), series = listOf(series("A", 1.0)))
        assertSame(one, one.withCategoryDeleted(0))
        assertSame(one, one.withSeriesDeleted(0))
        assertSame(chart, chart.withCategoryDeleted(-1))
    }

    @Test
    fun `a new series has a free name and a value for each category`() {
        assertEquals(series("Series 3", 0.0, 0.0, 0.0), chart.withSeriesInserted(1).series[1])
        val taken = chart.copy(series = listOf(series("Series 2"), series("Series 3")))
        assertEquals("Series 4", taken.withSeriesInserted(2).series[2].name)
    }

    private fun colors(count: Int, vararg colors: String, type: ChartType = ChartType.Bar) =
        ChartPayload(type = type, categories = List(count) { "C$it" }, series = List(count) { series("S$it", 1.0) }, colors = colors.toList())

    @Test
    fun `the other series keep their colour`() {
        val chart = colors(3, "#a", "#b", "#c")
        assertEquals(listOf("#a", "#c"), chart.withSeriesDeleted(1).colors)
        assertEquals(listOf("#a", "accent", "#b", "#c"), chart.withSeriesInserted(1).colors)
        assertEquals(listOf("accent", "#b", "secondary"), colors(2, "accent", "#b").withSeriesInserted(2).colors)
        assertEquals(chart.colors, chart.withCategoryInserted(0).colors, "a category has no colour here")
        assertEquals(emptyList(), colors(3).withSeriesDeleted(0).colors)
        assertEquals(emptyList(), colors(3).withSeriesInserted(0).colors)
    }

    @Test
    fun `colours that repeat are written out only when it is needed`() {
        assertEquals(listOf("#a"), colors(3, "#a").withSeriesDeleted(1).colors)
        assertEquals(listOf("#a"), colors(3, "#a").withSeriesInserted(1).colors)
        assertEquals(listOf("#a", "#b"), colors(4, "#a", "#b").withSeriesInserted(4).colors)
        assertEquals(listOf("#a", "#a", "#b"), colors(4, "#a", "#b").withSeriesDeleted(1).colors)
        assertEquals(listOf("#a", "accent", "#b", "#a", "#b"), colors(4, "#a", "#b").withSeriesInserted(1).colors)
    }

    @Test
    fun `a new series takes a colour that is left over`() {
        assertEquals(listOf("#a", "#b", "#c"), colors(2, "#a", "#b", "#c").withSeriesInserted(2).colors)
        assertEquals(listOf("#a", "#c", "#b"), colors(2, "#a", "#b", "#c").withSeriesInserted(1).colors)
    }

    @Test
    fun `the colours of a pie belong to its categories`() {
        val pie = colors(3, "#a", "#b", "#c", type = ChartType.Pie)
        assertEquals(listOf("#b", "#c"), pie.withCategoryDeleted(0).colors)
        assertEquals(listOf("#a", "accent", "#b", "#c"), pie.withCategoryInserted(1).colors)
        assertEquals(pie.colors, pie.withSeriesDeleted(0).colors)
        assertEquals(pie.colors, pie.withSeriesInserted(0).colors)
    }

    @Test
    fun `an empty chart gets a first category and series`() {
        assertEquals(ChartPayload(categories = listOf("Category 1"), series = listOf(series("Series 1", 0.0))), ChartPayload().withFirstData())
        val noCategories = ChartPayload(series = listOf(series("A", 5.0, 6.0)))
        assertEquals(noCategories.copy(categories = listOf("Category 1", "Category 2")), noCategories.withFirstData(), "its values show")
        assertEquals(listOf(series("Series 1", 0.0, 0.0)), ChartPayload(categories = listOf("a", "b")).withFirstData().series)
        assertEquals(chart, chart.withFirstData())
    }

    @Test
    fun `a pasted block grows the chart`() {
        val pasted = chart.withPastedCells(3, 2, listOf(listOf("10", "20"), listOf("30", "40")))
        assertEquals(listOf("Q1", "Q2", "Q3", "Category 4"), pasted.categories)
        assertEquals(listOf("A", "B", "Series 3"), pasted.series.map { it.name })
        assertEquals(listOf(listOf(1.0, 2.5, 3.0, 0.0), listOf(4.0, 0.0, 10.0, 30.0), listOf(0.0, 0.0, 20.0, 40.0)), pasted.values)
    }

    @Test
    fun `a pasted text that is no number keeps the old value, and is 0 in a new place`() {
        val pasted = chart.withPastedCells(1, 1, listOf(listOf("n/a", "", "x"), listOf("8", "12:30", "9")))
        assertEquals(listOf(listOf(1.0, 8.0, 3.0), listOf(4.0), listOf(0.0, 9.0, 0.0)), pasted.values)
        val names = chart.withPastedCells(0, 0, listOf(listOf("corner", "", "New"), listOf("", "7")))
        assertEquals(listOf("A", "New"), names.series.map { it.name })
        assertEquals(chart.categories, names.categories)
    }

    @Test
    fun `pasted numbers with groups keep their size and do not count as names`() {
        val block = listOf(listOf("Q1", "1,234"), listOf("Q2", "2,500"))
        assertEquals(GridCell(1, 0), chartPasteStart(GridCell(1, 0), block))
        val pasted = chart.withPastedCells(1, 0, block)
        assertEquals(listOf(1234.0, 2500.0, 3.0), pasted.values.first())
    }

    @Test
    fun `a block with its own names goes to the corner`() {
        val corner = GridCell(0, 0)
        val block = listOf(listOf("", "2025", "2026"), listOf("Q1", "1", "2"))
        assertEquals(corner, chartPasteStart(GridCell(0, 1), block))
        assertEquals(corner, chartPasteStart(GridCell(1, 0), block))
        assertEquals(corner, chartPasteStart(GridCell(0, 1), listOf(listOf("Quarter", "2025"), listOf("Q1", "1"))))
        assertEquals(corner, chartPasteStart(GridCell(1, 0), listOf(listOf("Quarter", "Sales"), listOf("Q1", "1"))))
        assertEquals(GridCell(0, 1), chartPasteStart(GridCell(0, 1), listOf(listOf("A", "B"), listOf("1", "2"))))
        assertEquals(GridCell(1, 0), chartPasteStart(GridCell(1, 0), listOf(listOf("Q1", "1"), listOf("Q2", "2"))))
        assertEquals(GridCell(1, 1), chartPasteStart(GridCell(1, 1), block))
    }

    @Test
    fun `the patch has only what changed`() {
        assertNull(chartPatch(chart, chart))
        fun keys(to: ChartPayload) = chartPatch(chart, to)!!["chart"]!!.jsonObject.keys
        assertEquals(setOf("series"), keys(chart.withCell(1, 1, "9")))
        assertEquals(setOf("categories"), keys(chart.withCell(1, 0, "X")))
        assertEquals(setOf("categories", "series"), keys(chart.withCategoryInserted(0)))
    }

    private fun change(beat: Int, to: ChartPayload) =
        Build.Change(beat = beat, set = chartPatch(ChartPayload(), to) ?: JsonObject(emptyMap()))

    private fun NodeSpec.chartAt(beat: Int) = JsonMergePatch.resolveNodeAtBeat(this, beat).chart!!

    private fun edit(node: NodeSpec, beat: Int, allBuilds: Boolean, edit: ChartEdit) = withChartEdit(node, beat, allBuilds, emptySet(), edit)

    private val otherSeries = listOf(series("A", 10.0, 20.0, 30.0), series("B", 40.0, 50.0, 60.0))

    @Test
    fun `an edit on one build leaves the builds before it alone`() {
        val edited = edit(NodeSpec(id = "c", chart = chart), beat = 1, allBuilds = false, ChartEdit(cells = { it.withCell(1, 1, "9") }))
        assertEquals(chart, edited.chartAt(0))
        assertEquals(9.0, edited.chartAt(1).values[0][0])
    }

    @Test
    fun `a build with other values gets a new category with the value 0`() {
        val node = NodeSpec(id = "c", chart = chart, builds = listOf(change(1, ChartPayload(series = otherSeries))))
        val inserted = edit(node, beat = 0, allBuilds = false, ChartEdit(rows = { it.withCategoryInserted(1) }))
        assertEquals(listOf("Q1", "Category 4", "Q2", "Q3"), inserted.chartAt(1).categories)
        assertEquals(listOf(listOf(10.0, 0.0, 20.0, 30.0), listOf(40.0, 0.0, 50.0, 60.0)), inserted.chartAt(1).values)
        val deleted = edit(node, beat = 0, allBuilds = false, ChartEdit(rows = { it.withCategoryDeleted(0) }))
        assertEquals(listOf(listOf(20.0, 30.0), listOf(50.0, 60.0)), deleted.chartAt(1).values)
    }

    @Test
    fun `a build with other values keeps them and takes a new category name`() {
        val node = NodeSpec(id = "c", chart = chart, builds = listOf(change(1, ChartPayload(series = otherSeries))))
        val value = edit(node, beat = 0, allBuilds = false, ChartEdit(cells = { it.withCell(1, 1, "9") }))
        assertEquals(otherSeries, value.chartAt(1).series)
        val name = edit(node, beat = 0, allBuilds = false, ChartEdit(cells = { it.withCell(1, 0, "X") }))
        assertEquals(listOf("X", "Q2", "Q3"), name.chartAt(1).categories)
        assertEquals(node.builds, name.builds, "nothing to write there")
    }

    @Test
    fun `a build with other category names keeps each value with its category`() {
        val names = listOf("Jan", "Feb", "Mar")
        val node = NodeSpec(id = "c", chart = chart, builds = listOf(change(1, ChartPayload(categories = names))))
        val deleted = edit(node, beat = 0, allBuilds = false, ChartEdit(rows = { it.withCategoryDeleted(0) }))
        assertEquals(listOf("Feb", "Mar"), deleted.chartAt(1).categories)
        assertEquals(listOf(2.5, 3.0), deleted.chartAt(1).values[0])
        val renamed = edit(node, beat = 0, allBuilds = false, ChartEdit(cells = { it.withCell(1, 0, "X") }))
        assertEquals(names, renamed.chartAt(1).categories)
    }

    @Test
    fun `a build with its own data keeps its data and its colours`() {
        val colored = chart.copy(colors = listOf("#a", "#b"))
        val own = ChartPayload(categories = listOf("x", "y"), series = listOf(series("A", 1.0, 2.0), series("B", 3.0, 4.0)))
        val node = NodeSpec(id = "c", chart = colored, builds = listOf(change(2, own)))
        val edited = edit(node, beat = 0, allBuilds = false, ChartEdit(cells = { it.withSeriesDeleted(0) }))
        assertEquals(listOf("#b"), edited.chartAt(1).colors)
        assertEquals(own.copy(colors = colored.colors), edited.chartAt(2))
        val inserted = edit(node, beat = 0, allBuilds = false, ChartEdit(rows = { it.withCategoryInserted(0) }))
        assertEquals(node.builds, inserted.builds)
    }

    @Test
    fun `an edit of all builds goes to the build that has the list`() {
        val node = NodeSpec(id = "c", chart = chart, builds = listOf(change(1, ChartPayload(series = otherSeries))))
        val value = edit(node, beat = 2, allBuilds = true, ChartEdit(cells = { it.withCell(1, 1, "9") }))
        assertEquals(chart, value.chartAt(0), "it has other values")
        assertEquals(9.0, value.chartAt(1).values[0][0])
        assertEquals(1, value.builds.size)
        val name = edit(node, beat = 2, allBuilds = true, ChartEdit(cells = { it.withCell(1, 0, "X") }))
        assertEquals("X", name.chart!!.categories[0])
        val inserted = edit(node, beat = 2, allBuilds = true, ChartEdit(rows = { it.withCategoryInserted(3) }))
        assertEquals(listOf(1.0, 2.5, 3.0, 0.0), inserted.chartAt(0).values[0])
        assertEquals(listOf(10.0, 20.0, 30.0, 0.0), inserted.chartAt(1).values[0])
    }

    @Test
    fun `two changes on one step are both followed`() {
        val node = NodeSpec(
            id = "c",
            chart = chart,
            builds = listOf(change(1, ChartPayload(categories = listOf("a", "b", "c"))), change(1, ChartPayload(series = otherSeries))),
        )
        val edited = edit(node, beat = 0, allBuilds = false, ChartEdit(rows = { it.withCategoryInserted(0) }))
        // After the first change the values are shared. After the second one, nothing is.
        assertEquals(listOf("Category 4", "a", "b", "c"), JsonMergePatch.resolveNodeAfterBuild(edited, 0).chart!!.categories)
        assertEquals(node.chartAt(1), edited.chartAt(1))
    }
}
