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
import dev.sebastiano.ciacola.document.DeckDisplayNames
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.jewel.ui.component.Text

/** Writes `zoom.<field>` at the active beat (`null` clears it back to the default). */
internal fun DocumentElementInspectorController.setZoomField(field: String, value: JsonElement?): Boolean = applyPatchAtCurrentBeat(
    label = "Edit zoom ${InspectorDisplayNames.fieldWords(field)}",
    patch = JsonMergePatch.nestedPatch(listOf("zoom", field), value ?: JsonNull),
    useActiveGesture = false,
)

/**
 * `Zoom` section of the Design inspector for a zoom node: which slide it shows, whether at its
 * first or last beat, and whether it keeps that slide's background or blends into this one. The
 * rows edit every selected zoom, and show a value the zooms do not share as mixed.
 */
@Composable
internal fun DocumentZoomSection(controller: DocumentElementInspectorController, node: NodeSpec, targets: List<EditTarget>) {
    if (node.zoom == null) return
    val zooms = targets.mapNotNull { it.resolved.zoom }
    val slides = controller.store.document.slides
    val target = zooms.map { it.target }.distinct().singleOrNull()
    val ownSlideId = controller.activeSlide()?.id
    InspectorSection(title = "Zoom", testTag = "ciacola-doc-zoom-section") {
        ZoomChoiceRow(
            label = "Target",
            tag = "target",
            // A zoom goes to another slide that plays. A target that cannot work stays, so it shows by its name.
            choices = slides.filter { it.id == target || (it.reprise == null && !it.skipped && it.id != ownSlideId) }
                .map { it.id to DeckDisplayNames.slideLabel(slides, it.id) },
            current = target,
        ) { controller.setZoomField("target", JsonPrimitive(it)) }
        ZoomChoiceRow(
            label = "Shows",
            tag = "beat",
            choices = listOf("first" to "First build step", "last" to "Last build step"),
            current = zooms.map { it.beat.name.lowercase() }.distinct().singleOrNull(),
        ) { controller.setZoomField("beat", JsonPrimitive(it)) }
        ZoomChoiceRow(
            label = "Background",
            tag = "background",
            choices = listOf("target" to "Target slide's", "hub" to "This slide's"),
            current = zooms.map { it.background.name.lowercase() }.distinct().singleOrNull(),
        ) { controller.setZoomField("background", JsonPrimitive(it)) }
    }
}

/** One choice of the zooms. [current] is the value they share, or `null` when they differ. */
@Composable
private fun ZoomChoiceRow(label: String, tag: String, choices: List<Pair<String, String>>, current: String?, onPick: (String) -> Unit) {
    InspectorLabeledRow(label) {
        InspectorMenuComboBox(
            labelContent = { Text(choices.firstOrNull { it.first == current }?.second ?: current ?: MIXED_VALUE_PLACEHOLDER, style = inspectorBodyStyle()) },
            enabled = LocalInspectorEnabled.current,
            modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-zoom-$tag"),
            content = {
                for ((value, text) in choices) {
                    selectableItem(selected = current == value, onClick = { onPick(value) }) { Text(text, style = inspectorBodyStyle()) }
                }
            },
        )
    }
}
