package dev.sebastiano.ciacola.inspector.element

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.ManualStarts
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.StudioDialog
import dev.sebastiano.ciacola.ui.StudioDialogUndoRedo

/** The table or chart whose data the data editor shows. */
data class EditedData(val slideId: String, val nodeId: String)

private val DataEditorSize = DpSize(780.dp, 480.dp)

/** Whether the data editor can open: for one selected table or chart, in a document that can be edited. */
internal val DocumentElementInspectorController.canEditData: Boolean
    get() = !store.isReadOnly && selectedNodeIds.size == 1

/** Opens the data editor for the selected table or chart. */
internal fun DocumentElementInspectorController.openDataEditor() {
    val slideId = activeSlide()?.id ?: return
    val nodeId = selectedNodeIds.singleOrNull() ?: return
    if (canEditData) editedData = EditedData(slideId, nodeId)
}

/** The element of [edited] on the active build, while it is still the only selected element of the active slide. */
private fun DocumentElementInspectorController.shownNode(edited: EditedData): NodeSpec? {
    val slide = activeSlide()?.takeIf { it.id == edited.slideId } ?: return null
    if (selectedNodeIds.singleOrNull() != edited.nodeId) return null
    val node = DocumentThemeResolver.findNode(slide.nodes, edited.nodeId) ?: return null
    return JsonMergePatch.resolveNodeAtBeat(node, activeBeat)
}

/** The one element of [at] on its build, as the document has it now. */
internal fun DocumentElementInspectorController.dataNodeAt(at: NodeEditTarget): NodeSpec? {
    val nodeId = at.nodeIds.singleOrNull() ?: return null
    val slide = store.document.slides.firstOrNull { it.id == at.slideId } ?: return null
    return DocumentThemeResolver.findNode(slide.nodes, nodeId)?.let { JsonMergePatch.resolveNodeAtBeat(it, at.beat) }
}

/**
 * Changes the one element of [at] with [edit] in one undo step. [edit] also gets the builds that other
 * elements wait for. An animation can bring in one row or one series on each step, so other data can change its
 * steps. A start that the author set by hand stays only where it still moves the same animation.
 */
internal fun DocumentElementInspectorController.editNodeData(
    label: String,
    at: NodeEditTarget,
    edit: (node: NodeSpec, anchorBeats: Set<Int>) -> NodeSpec,
): Boolean {
    val nodeId = at.nodeIds.singleOrNull() ?: return false
    return applyMutation(label, useActiveGesture = false, at = at) { doc ->
        val anchorBeats = doc.slides.firstOrNull { it.id == at.slideId }?.let { JsonMergePatch.referencedNodeAnchorBeats(it, nodeId) }.orEmpty()
        val edited = DocumentThemeResolver.updateNodeInSlide(doc, at.slideId, nodeId) { edit(it, anchorBeats) }
        ManualStarts.followValues(doc, edited, at.slideId, at.nodeIds)
    }
}

/**
 * The data editor, while [DocumentElementInspectorController.editedData] is set: a dialog with the cells of
 * the selected table, or the numbers of the selected chart, in a [DataGrid]. The dialog is a window of its
 * own that can be moved, so the stage behind it shows each edit.
 *
 * It closes when its element is no longer the only selected one of the active slide. What was typed by then
 * is saved to the cell where it was typed, or is dropped when that cell is gone.
 */
@Composable
fun DataEditorHost(controller: DocumentElementInspectorController) {
    val edited = controller.editedData ?: return
    val node = controller.shownNode(edited)
    val table = node?.table
    val chart = node?.chart
    val at = controller.nodeEditTarget(listOf(edited.nodeId))
    if ((table == null && chart == null) || at == null) {
        LaunchedEffect(edited) { if (controller.editedData == edited) controller.editedData = null }
        return
    }
    StudioDialog(
        title = if (table != null) "Table Data" else "Chart Data",
        subtitle = when {
            controller.activeBeat == 0 -> null
            !at.allBuilds -> "Changes this Build Step"
            table != null -> "Changes all Build Steps that show these cells"
            else -> "Changes all Build Steps that show this data"
        },
        size = DataEditorSize,
        testTag = if (table != null) TableDataEditorTags.DIALOG else ChartDataEditorTags.DIALOG,
        closeTestTag = if (table != null) TableDataEditorTags.CLOSE else ChartDataEditorTags.CLOSE,
        onClose = { controller.editedData = null },
        undoRedo = StudioDialogUndoRedo(onUndo = controller::performUndo, onRedo = controller::performRedo),
    ) {
        // Another element or build starts anew: the fields of the old one save to it and go away.
        key(edited, at) {
            if (table != null) TableDataEditor(controller, table, at)
            if (table == null && chart != null) ChartDataEditor(controller, chart, at)
        }
    }
}
