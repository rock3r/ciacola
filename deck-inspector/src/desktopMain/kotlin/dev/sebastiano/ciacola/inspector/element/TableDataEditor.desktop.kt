package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.StudioDialog
import dev.sebastiano.ciacola.ui.StudioDialogUndoRedo
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text

/** The table whose cells the table data editor shows. */
data class EditedTable(val slideId: String, val nodeId: String)

/** Test tags of the table data editor. The grid adds its own, such as `ciacola-table-data-cell-0-0`. */
object TableDataEditorTags {
    const val DIALOG: String = "ciacola-table-data-dialog"
    const val CLOSE: String = "ciacola-table-data-close"
    const val GRID: String = "ciacola-table-data"
    const val ADD_CELL: String = "ciacola-table-data-add-cell"
}

private val TableDataEditorSize = DpSize(780.dp, 480.dp)

/** Whether the table data editor can open: for one selected table, in a document that can be edited. */
internal val DocumentElementInspectorController.canEditTableData: Boolean
    get() = !store.isReadOnly && selectedNodeIds.size == 1

/** Opens the table data editor for the selected table. */
internal fun DocumentElementInspectorController.openTableData() {
    val slideId = activeSlide()?.id ?: return
    val nodeId = selectedNodeIds.singleOrNull() ?: return
    if (canEditTableData) editedTable = EditedTable(slideId, nodeId)
}

/** [table] on the active build, while it is still the only selected element of the active slide. */
private fun DocumentElementInspectorController.shownTable(table: EditedTable): TablePayload? {
    val slide = activeSlide()?.takeIf { it.id == table.slideId } ?: return null
    if (selectedNodeIds.singleOrNull() != table.nodeId) return null
    val node = DocumentThemeResolver.findNode(slide.nodes, table.nodeId) ?: return null
    return JsonMergePatch.resolveNodeAtBeat(node, activeBeat).table
}

/**
 * Edits the cells of the table in [at] on its build, or on all builds that show the same cells, in one
 * undo step. [edit] gets the table as the document has it now. Writes nothing when it changes nothing.
 */
internal fun DocumentElementInspectorController.editTableData(label: String, at: NodeEditTarget, edit: (TablePayload) -> TablePayload): Boolean {
    val nodeId = at.nodeIds.singleOrNull() ?: return false
    val slide = store.document.slides.firstOrNull { it.id == at.slideId } ?: return false
    val node = DocumentThemeResolver.findNode(slide.nodes, nodeId) ?: return false
    val table = JsonMergePatch.resolveNodeAtBeat(node, at.beat).table ?: return false
    if (tablePatch(table, edit(table)) == null) return false
    return applyMutation(label, useActiveGesture = false, at = at) { doc ->
        val anchorBeats = doc.slides.firstOrNull { it.id == at.slideId }?.let { JsonMergePatch.referencedNodeAnchorBeats(it, nodeId) }.orEmpty()
        DocumentThemeResolver.updateNodeInSlide(doc, at.slideId, nodeId) { withTableEdit(it, at.beat, at.allBuilds, anchorBeats, edit) }
    }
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

/**
 * The table data editor, while [DocumentElementInspectorController.editedTable] is set: a dialog with
 * the cells of the selected table in a [DataGrid]. The dialog is a window of its own that can be moved,
 * so the stage behind it shows each edit.
 *
 * It closes when its table is no longer the only selected element of the active slide. What was typed
 * by then is saved to the cell where it was typed, or is dropped when that cell is gone.
 */
@Composable
fun TableDataEditorHost(controller: DocumentElementInspectorController) {
    val edited = controller.editedTable ?: return
    val table = controller.shownTable(edited)
    val at = controller.nodeEditTarget(listOf(edited.nodeId))
    if (table == null || at == null) {
        LaunchedEffect(edited) { if (controller.editedTable == edited) controller.editedTable = null }
        return
    }
    val close = { controller.editedTable = null }
    StudioDialog(
        title = "Table Data",
        subtitle = when {
            controller.activeBeat == 0 -> null
            at.allBuilds -> "Changes all builds that show these cells"
            else -> "Changes this build"
        },
        size = TableDataEditorSize,
        testTag = TableDataEditorTags.DIALOG,
        closeTestTag = TableDataEditorTags.CLOSE,
        onClose = close,
        undoRedo = StudioDialogUndoRedo(onUndo = controller::performUndo, onRedo = controller::performRedo),
    ) {
        // Another table or build starts anew: the fields of the old one save to it and go away.
        key(edited, at) { TableDataEditor(controller, table, at) }
    }
}

@Composable
private fun TableDataEditor(controller: DocumentElementInspectorController, table: TablePayload, at: NodeEditTarget) {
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
