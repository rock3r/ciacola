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
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.inspector.design.FlatCollapsibleSection
import dev.sebastiano.ciacola.inspector.design.InspectorTokens
import dev.sebastiano.ciacola.inspector.design.inspectorBodyStyle
import dev.sebastiano.ciacola.inspector.design.inspectorSecondaryTextColor
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.jewel.ui.component.Dropdown
import org.jetbrains.jewel.ui.component.Text

/** Writes `zoom.<field>` at the active beat (`null` clears it back to the default). */
internal fun DocumentElementInspectorController.setZoomField(field: String, value: JsonElement?): Boolean = applyPatchAtCurrentBeat(
    label = "Edit zoom.$field",
    patch = JsonMergePatch.nestedPatch(listOf("zoom", field), value ?: JsonNull),
    useActiveGesture = false,
)

/**
 * `Zoom` section of the Design inspector for a zoom node: which slide it shows, whether at its
 * first or last beat, and whether it keeps that slide's background or blends into this one.
 */
@Composable
internal fun DocumentZoomSection(controller: DocumentElementInspectorController, node: NodeSpec) {
    val zoom = node.zoom ?: return
    val slides = controller.store.document.slides.filter { it.reprise == null }
    FlatCollapsibleSection(title = "Zoom", testTag = "ciacola-doc-zoom-section") {
        ZoomChoiceRow(
            label = "Target",
            tag = "target",
            choices = slides.map { it.id to (it.title?.takeIf { t -> t.isNotBlank() } ?: it.id) },
            current = zoom.target,
        ) { controller.setZoomField("target", JsonPrimitive(it)) }
        ZoomChoiceRow(
            label = "Shows",
            tag = "beat",
            choices = listOf("first" to "First beat", "last" to "Last beat"),
            current = zoom.beat.name.lowercase(),
        ) { controller.setZoomField("beat", JsonPrimitive(it)) }
        ZoomChoiceRow(
            label = "Background",
            tag = "background",
            choices = listOf("target" to "Target slide's", "hub" to "This slide's"),
            current = zoom.background.name.lowercase(),
        ) { controller.setZoomField("background", JsonPrimitive(it)) }
    }
}

@Composable
private fun ZoomChoiceRow(label: String, tag: String, choices: List<Pair<String, String>>, current: String, onPick: (String) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(label, style = inspectorBodyStyle(), color = inspectorSecondaryTextColor(), modifier = Modifier.width(72.dp))
        Dropdown(
            enabled = LocalInspectorEnabled.current,
            modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-zoom-$tag"),
            menuContent = {
                for ((value, text) in choices) {
                    selectableItem(selected = current == value, onClick = { onPick(value) }) { Text(text, style = inspectorBodyStyle()) }
                }
            },
        ) { Text(choices.firstOrNull { it.first == current }?.second ?: current, style = inspectorBodyStyle()) }
    }
}
