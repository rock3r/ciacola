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
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text

/** Test tags of the table data editor. The grid adds its own, such as `ciacola-table-data-cell-0-0`. */
object TableDataEditorTags {
    const val DIALOG: String = "ciacola-table-data-dialog"
    const val CLOSE: String = "ciacola-table-data-close"
    const val GRID: String = "ciacola-table-data"
    const val ADD_CELL: String = "ciacola-table-data-add-cell"
}

/**
 * Edits the cells of the table in [at] on its build, or on all builds that show the same cells, in one
 * undo step. [edit] gets the table as the document has it now. Writes nothing when it changes nothing.
 */
internal fun DocumentElementInspectorController.editTableData(label: String, at: NodeEditTarget, edit: (TablePayload) -> TablePayload): Boolean {
    val table = dataNodeAt(at)?.table ?: return false
    if (tablePatch(table, edit(table)) == null) return false
    return editNodeData(label, at) { node, anchorBeats -> withTableEdit(node, at.beat, at.allBuilds, anchorBeats, edit) }
}

/** Saves the edits of a [DataGrid] to the table in [at], whatever is selected by then. */
private class TableDataActions(private val controller: DocumentElementInspectorController, private val at: NodeEditTarget) : DataGridActions {
    override fun setCell(cell: GridCell, text: String, typedIn: List<List<String>>?) {
        controller.editTableData("Edit table cell", at) { table ->
            val place = if (typedIn == null) cell.row to cell.column else cellAfterChange(typedIn, table.rows, cell.row, cell.column)
            if (place == null) table else table.withCell(place.first, place.second, text)
        }
    }

    override fun paste(cell: GridCell, cells: List<List<String>>) {
        controller.editTableData("Paste table cells", at) { it.withPastedCells(cell.row, cell.column, cells) }
    }

    override fun insertRow(index: Int) {
        controller.editTableData("Insert table row", at) { it.withRowInserted(index) }
    }

    override fun deleteRow(index: Int) {
        controller.editTableData("Delete table row", at) { it.withRowDeleted(index) }
    }

    override fun insertColumn(index: Int, like: Int) {
        controller.editTableData("Insert table column", at) { it.withColumnInserted(index, like) }
    }

    override fun deleteColumn(index: Int) {
        controller.editTableData("Delete table column", at) { it.withColumnDeleted(index) }
    }

    fun addFirstCell() {
        controller.editTableData("Add table cell", at) { it.withFirstCell() }
    }

    override fun undo() = controller.performUndo()

    override fun redo() = controller.performRedo()
}

/** The cells of [table] in a [DataGrid]. The edits go to [at]. */
@Composable
internal fun TableDataEditor(controller: DocumentElementInspectorController, table: TablePayload, at: NodeEditTarget) {
    val actions = remember { TableDataActions(controller, at) }
    val state = remember { DataGridState() }
    val content = remember(table) { DataGridContent(table.rows, table.headerRows, table.headerColumns) }
    val enabled = !controller.store.isReadOnly
    if (content.columnCount == 0) {
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("This table has no cells", color = inspectorSecondaryTextColor())
            OutlinedButton(
                onClick = {
                    actions.addFirstCell()
                    state.focusAfterChange(GridCell(0, 0))
                },
                enabled = enabled,
                modifier = Modifier.testTag(TableDataEditorTags.ADD_CELL),
            ) { Text("Add Cell") }
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            DataGrid(content, state, actions, TableDataEditorTags.GRID, enabled, Modifier.fillMaxSize())
        }
        DataGridActionsRow(content, state, actions, TableDataEditorTags.GRID, enabled)
    }
}
