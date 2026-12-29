package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text

/** Test tags of the chart data editor. The grid adds its own, such as `ciacola-chart-data-cell-1-1`. */
object ChartDataEditorTags {
    const val DIALOG: String = "ciacola-chart-data-dialog"
    const val CLOSE: String = "ciacola-chart-data-close"
    const val GRID: String = "ciacola-chart-data"
    const val ADD_DATA: String = "ciacola-chart-data-add"
    const val PIE_NOTE: String = "ciacola-chart-data-pie-note"
    const val EXTRA_VALUES_NOTE: String = "ciacola-chart-data-extra-values-note"
}

private val ChartWords = DataGridWords(row = "Category", column = "Series", hasPlace = false)

/** The first cell of the grid that can be edited: the name of the first series, next to the corner. */
private val FirstCell = GridCell(0, 1)

/**
 * Edits the data of the chart in [at] on its build, or on all builds that show the same data, in one undo
 * step. Writes nothing when [edit] changes nothing.
 */
internal fun DocumentElementInspectorController.editChartData(label: String, at: NodeEditTarget, edit: ChartEdit): Boolean {
    val chart = dataNodeAt(at)?.chart ?: return false
    if (chartPatch(chart, edit.applyTo(chart)) == null) return false
    return editNodeData(label, at) { node, anchorBeats -> withChartEdit(node, at.beat, at.allBuilds, anchorBeats, edit) }
}

/** Saves the edits of a [DataGrid] to the chart in [at], whatever is selected by then. Its cells are the [dataRows]. */
private class ChartDataActions(private val controller: DocumentElementInspectorController, private val at: NodeEditTarget) : DataGridActions {
    override fun problemWith(cell: GridCell, text: String): String? {
        val chart = controller.dataNodeAt(at)?.chart ?: return null
        return if (chart.acceptsCell(cell.row, cell.column, text)) null else "Enter a number"
    }

    override fun setCell(cell: GridCell, text: String, typedIn: List<List<String>>?) {
        val rows = controller.dataNodeAt(at)?.chart?.dataRows() ?: return
        val place = if (typedIn == null) cell.row to cell.column else cellAfterChange(typedIn, rows, cell.row, cell.column)
        val (row, column) = place ?: return
        controller.editChartData("Edit chart data", at, ChartEdit(cells = { it.withCell(row, column, text) }))
    }

    override fun paste(cell: GridCell, cells: List<List<String>>) {
        val start = chartPasteStart(cell, cells)
        val edit = ChartEdit(
            rows = { it.withCategoriesUpTo(start.row + cells.size - 1) },
            cells = { it.withPastedCells(start.row, start.column, cells) },
        )
        controller.editChartData("Paste chart data", at, edit)
    }

    override fun insertRow(index: Int) {
        controller.editChartData("Insert chart category", at, ChartEdit(rows = { it.withCategoryInserted(index - 1) }))
    }

    override fun deleteRow(index: Int) {
        controller.editChartData("Delete chart category", at, ChartEdit(rows = { it.withCategoryDeleted(index - 1) }))
    }

    override fun insertColumn(index: Int, like: Int) {
        controller.editChartData("Insert chart series", at, ChartEdit(cells = { it.withSeriesInserted(index - 1) }))
    }

    override fun deleteColumn(index: Int) {
        controller.editChartData("Delete chart series", at, ChartEdit(cells = { it.withSeriesDeleted(index - 1) }))
    }

    fun addFirstData() {
        controller.editChartData("Add chart data", at, ChartEdit(cells = { it.withFirstData() }))
    }

    override fun undo() = controller.performUndo()

    override fun redo() = controller.performRedo()
}

/** The data of [chart] in a [DataGrid]: a row for each category and a column for each series. The edits go to [at]. */
@Composable
internal fun ChartDataEditor(controller: DocumentElementInspectorController, chart: ChartPayload, at: NodeEditTarget) {
    val actions = remember { ChartDataActions(controller, at) }
    // The dialog gives the focus to the cell nearest to its corner, which would be the first category.
    val state = remember { DataGridState().apply { focusAfterChange(FirstCell) } }
    val enabled = !controller.store.isReadOnly
    if (chart.series.isEmpty() || chart.categories.isEmpty()) {
        EmptyChart(chart, enabled) {
            actions.addFirstData()
            state.focusAfterChange(FirstCell)
        }
        return
    }
    val content = remember(chart) { DataGridContent(chart.dataRows(), headerRows = 1, headerColumns = 1, hasFixedHeaders = true) }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            DataGrid(content, state, actions, ChartDataEditorTags.GRID, enabled, Modifier.fillMaxSize())
        }
        if (chart.type == ChartType.Pie && chart.series.size > 1) {
            Note("A pie chart draws only the first series.", ChartDataEditorTags.PIE_NOTE)
        }
        if (chart.series.any { it.values.size > chart.categories.size }) {
            Note("A series has more values than there are categories. The extra values are not shown.", ChartDataEditorTags.EXTRA_VALUES_NOTE)
        }
        DataGridActionsRow(content, state, actions, ChartDataEditorTags.GRID, enabled, words = ChartWords)
    }
}

@Composable
private fun Note(text: String, tag: String) {
    Text(text, style = inspectorBodyStyle(), color = inspectorSecondaryTextColor(), modifier = Modifier.testTag(tag))
}

/** What the editor shows for a chart without series or without categories: a button that adds the first ones. */
@Composable
private fun EmptyChart(chart: ChartPayload, enabled: Boolean, onAdd: () -> Unit) {
    val (missing, button) = when {
        chart.series.isNotEmpty() -> "This chart has no categories" to "Add Category"
        chart.categories.isNotEmpty() -> "This chart has no series" to "Add Series"
        else -> "This chart has no data" to "Add Category and Series"
    }
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(missing, color = inspectorSecondaryTextColor())
        OutlinedButton(onClick = onAdd, enabled = enabled, modifier = Modifier.testTag(ChartDataEditorTags.ADD_DATA)) { Text(button) }
    }
}
