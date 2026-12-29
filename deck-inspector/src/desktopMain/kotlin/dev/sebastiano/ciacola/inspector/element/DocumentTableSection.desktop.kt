package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.state.ToggleableState
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TriStateCheckboxRow

/**
 * Writes `table.<field>` at the active beat, or at [target]; `null` removes it, so the default
 * applies.
 */
internal fun DocumentElementInspectorController.setTableField(
    field: String,
    value: JsonElement?,
    inGesture: Boolean = false,
    target: NodeEditTarget? = null,
): Boolean = applyPatchAtCurrentBeat(
    label = "Edit table ${InspectorDisplayNames.fieldWords(field)}",
    patch = JsonMergePatch.nestedPatch(listOf("table", field), value ?: JsonNull),
    useActiveGesture = inGesture,
    at = target,
)

/**
 * Writes the header [count] to `table.<field>` of each table in [target], in one undo step. Selected
 * tables can differ in size, so each one takes at most its own number of rows or columns.
 */
internal fun DocumentElementInspectorController.setTableHeaderCount(field: String, count: Int, inGesture: Boolean, target: NodeEditTarget?): Boolean {
    val slide = store.document.slides.firstOrNull { it.id == target?.slideId }
    if (target == null || slide == null) return false
    val patches = target.nodeIds.mapNotNull { id ->
        val node = DocumentThemeResolver.findNode(slide.nodes, id) ?: return@mapNotNull null
        val table = JsonMergePatch.resolveNodeAtBeat(node, target.beat).table ?: return@mapNotNull null
        val size = if (field == "headerRows") table.rows.size else table.columnCount
        id to JsonMergePatch.nestedPatch(listOf("table", field), JsonPrimitive(count.coerceIn(0, size)))
    }.toMap()
    if (patches.isEmpty()) return false
    return applyPatchesToNodes("Edit table ${InspectorDisplayNames.fieldWords(field)}", patches, inGesture, target)
}

/**
 * `Table` section of the Design inspector for a table node: its size, its header rows and columns
 * and banding. The rows edit every selected table, and show a value the tables do not share as mixed.
 * Edit Data… opens the [TableDataEditorHost] with the cells, for one selected table. The colours are
 * edited in the deck file.
 */
@Composable
internal fun DocumentTableSection(controller: DocumentElementInspectorController, node: NodeSpec, targets: List<EditTarget>) {
    val table = node.table ?: return
    val tables = targets.mapNotNull { it.resolved.table }
    val rows = table.rows.size
    val columns = table.columnCount
    InspectorSection(title = "Table", testTag = "ciacola-doc-table-section") {
        Text(
            if (tables.distinctBy { it.rows.size to it.columnCount }.size > 1) {
                "Mixed sizes"
            } else {
                "$rows ${if (rows == 1) "row" else "rows"} × $columns ${if (columns == 1) "column" else "columns"}"
            },
            style = inspectorBodyStyle(),
            color = inspectorSecondaryTextColor(),
            modifier = Modifier.height(InspectorTokens.RowHeight).testTag("ciacola-table-summary"),
        )
        OutlinedButton(
            onClick = { controller.openTableData() },
            enabled = LocalInspectorEnabled.current && controller.canEditTableData,
            modifier = Modifier.testTag("ciacola-table-edit-data"),
        ) { Text("Edit Data…") }
        // The label column is narrow, so the header counts sit under their own heading.
        Text(
            "Header cells",
            style = inspectorBodyStyle(),
            color = inspectorSecondaryTextColor(),
            modifier = Modifier.height(InspectorTokens.RowHeight),
        )
        TableCount(controller, "Rows", "Header rows", "headerRows", tables.map { it.headerRows to it.rows.size })
        TableCount(controller, "Columns", "Header columns", "headerColumns", tables.map { it.headerColumns to it.columnCount })
        val banded = sharedToggleState(tables.map { it.banded })
        TriStateCheckboxRow(
            text = "Banded rows",
            state = banded,
            onClick = { controller.setTableField("banded", if (banded == ToggleableState.On) null else JsonPrimitive(true)) },
            enabled = LocalInspectorEnabled.current,
            textStyle = inspectorBodyStyle(),
            modifier = Modifier.testTag("ciacola-table-banded"),
        )
    }
}

/** A header count of the selected tables: [counts] pairs the count of each with its number of rows or columns. */
@Composable
private fun TableCount(controller: DocumentElementInspectorController, label: String, accessibleName: String, field: String, counts: List<Pair<Int, Int>>) {
    val shown = counts.map { (count, size) -> count.coerceIn(0, size) }
    // The tables selected now, on this build: a typed count is saved here even if either changes first.
    val target = controller.nodeEditTarget(controller.targetsFor(null))
    InspectorNumberField(
        value = shown.first(),
        mixed = shown.distinct().size > 1,
        onValueChange = { v, inGesture -> controller.setTableHeaderCount(field, v, inGesture, target) },
        tag = "ciacola-table-$field",
        label = label,
        accessibleName = accessibleName,
        step = 1,
        range = 0..counts.maxOf { it.second },
        editTarget = target,
        enabled = LocalInspectorEnabled.current,
        onBeginGesture = { controller.beginGesture("Edit table ${InspectorDisplayNames.fieldWords(field)}") },
        onCommitGesture = { controller.commitGesture() },
    )
}
