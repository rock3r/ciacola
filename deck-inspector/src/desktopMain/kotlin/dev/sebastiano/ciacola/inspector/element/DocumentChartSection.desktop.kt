package dev.sebastiano.ciacola.inspector.element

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
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.inspector.design.FlatCollapsibleSection
import dev.sebastiano.ciacola.inspector.design.InspectorTokens
import dev.sebastiano.ciacola.inspector.design.inspectorBodyStyle
import dev.sebastiano.ciacola.inspector.design.inspectorSecondaryTextColor
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.jewel.ui.component.Dropdown
import org.jetbrains.jewel.ui.component.Text

/** Each chart type with its label and its value in the deck file. */
private val chartTypeLabels = listOf(
    Triple(ChartType.Bar, "Bar", "bar"),
    Triple(ChartType.StackedBar, "Stacked bar", "stackedBar"),
    Triple(ChartType.Line, "Line", "line"),
    Triple(ChartType.Area, "Area", "area"),
    Triple(ChartType.Pie, "Pie", "pie"),
)

/** Writes `chart.type` at the active beat. */
internal fun DocumentElementInspectorController.setChartType(type: ChartType): Boolean = applyPatchAtCurrentBeat(
    label = "Edit chart.type",
    patch = JsonMergePatch.nestedPatch(listOf("chart", "type"), JsonPrimitive(chartTypeLabels.first { it.first == type }.third)),
    useActiveGesture = false,
)

/**
 * `Chart` section of the Design inspector for a chart node: the chart type, and a summary of its
 * data, which is edited in the deck file.
 */
@Composable
internal fun DocumentChartSection(controller: DocumentElementInspectorController, node: NodeSpec) {
    val chart = node.chart ?: return
    FlatCollapsibleSection(title = "Chart", testTag = "ciacola-doc-chart-section") {
        Row(
            modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text("Type", style = inspectorBodyStyle(), color = inspectorSecondaryTextColor(), modifier = Modifier.width(72.dp))
            Dropdown(
                enabled = LocalInspectorEnabled.current,
                modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-chart-type"),
                menuContent = {
                    for ((type, text) in chartTypeLabels) {
                        selectableItem(selected = chart.type == type, onClick = { controller.setChartType(type) }) {
                            Text(text, style = inspectorBodyStyle())
                        }
                    }
                },
            ) { Text(chartTypeLabels.first { it.first == chart.type }.second, style = inspectorBodyStyle()) }
        }
        val series = chart.series.size
        val categories = chart.categories.size
        Text(
            "$series series × $categories ${if (categories == 1) "category" else "categories"}",
            style = inspectorBodyStyle(),
            color = inspectorSecondaryTextColor(),
            modifier = Modifier.height(InspectorTokens.RowHeight).testTag("ciacola-chart-summary"),
        )
    }
}
