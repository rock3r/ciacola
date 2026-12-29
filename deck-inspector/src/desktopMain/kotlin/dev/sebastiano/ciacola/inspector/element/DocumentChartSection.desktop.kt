package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.ManualStarts
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text

/** Each chart type with its label and its value in the deck file. */
private val chartTypeLabels = listOf(
    Triple(ChartType.Bar, "Bar", "bar"),
    Triple(ChartType.StackedBar, "Stacked bar", "stackedBar"),
    Triple(ChartType.Line, "Line", "line"),
    Triple(ChartType.Area, "Area", "area"),
    Triple(ChartType.Pie, "Pie", "pie"),
)

/**
 * Writes `chart.type` of the selected charts at the active beat. With `This build`, a chart that
 * already shows [type] is left out: picking its own type again must not add a change to the build.
 * A chart that builds in over several steps can play on fewer steps as another type, so its hand-set
 * starts follow ([ManualStarts.followValues]).
 */
internal fun DocumentElementInspectorController.setChartType(type: ChartType): Boolean {
    val patch = JsonMergePatch.nestedPatch(listOf("chart", "type"), JsonPrimitive(chartTypeLabels.first { it.first == type }.third))
    val at = choiceTarget(type) { it.chart?.type } ?: return false
    val setType = patchNodesTransform(at.nodeIds.associateWith { patch }, at) ?: return false
    return applyMutation("Edit chart type", useActiveGesture = false, at = at) { doc ->
        ManualStarts.followValues(doc, setType(doc), at.slideId, at.nodeIds)
    }
}

/**
 * `Chart` section of the Design inspector for a chart node: the chart type, and a summary of its
 * data. The type edits every selected chart; what the charts do not share shows as mixed. Edit Data…
 * opens the [DataEditorHost] with the categories, series and values, for one selected chart. The
 * colours and the label size are edited in the deck file.
 */
@Composable
internal fun DocumentChartSection(controller: DocumentElementInspectorController, node: NodeSpec, targets: List<EditTarget>) {
    val chart = node.chart ?: return
    val charts = targets.mapNotNull { it.resolved.chart }
    val type = charts.distinctBy { it.type }.singleOrNull()?.type
    InspectorSection(title = "Chart", testTag = "ciacola-doc-chart-section") {
        InspectorLabeledRow("Type") {
            InspectorMenuComboBox(
                labelContent = { Text(chartTypeLabels.firstOrNull { it.first == type }?.second ?: MIXED_VALUE_PLACEHOLDER, style = inspectorBodyStyle()) },
                enabled = LocalInspectorEnabled.current,
                modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-chart-type"),
                content = {
                    for ((choice, text) in chartTypeLabels) {
                        selectableItem(selected = choice == type, onClick = { controller.setChartType(choice) }) {
                            Text(text, style = inspectorBodyStyle())
                        }
                    }
                },
            )
        }
        val series = chart.series.size
        val categories = chart.categories.size
        Text(
            if (charts.distinctBy { it.series.size to it.categories.size }.size > 1) {
                "Mixed sizes"
            } else {
                "$series series × $categories ${if (categories == 1) "category" else "categories"}"
            },
            style = inspectorBodyStyle(),
            color = inspectorSecondaryTextColor(),
            modifier = Modifier.height(InspectorTokens.RowHeight).testTag("ciacola-chart-summary"),
        )
        OutlinedButton(
            onClick = { controller.openDataEditor() },
            enabled = LocalInspectorEnabled.current && controller.canEditData,
            modifier = Modifier.testTag("ciacola-chart-edit-data"),
        ) { Text("Edit Data…") }
    }
}
