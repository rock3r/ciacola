package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.ui.InspectorNumberFormat
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorRowDefaults
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import kotlin.math.roundToInt

/**
 * Writes `mark.<field>` at the active beat (`null` clears it back to the default), or on the
 * slide, marks and build in [at].
 */
internal fun DocumentElementInspectorController.setMarkField(
    field: String,
    value: JsonElement?,
    inGesture: Boolean = false,
    at: NodeEditTarget? = null,
): Boolean =
    applyPatchAtCurrentBeat(
        label = "Edit mark ${InspectorDisplayNames.fieldWords(field)}",
        patch = JsonMergePatch.nestedPatch(listOf("mark", field), value ?: JsonNull),
        useActiveGesture = inGesture,
        at = at,
    )

private val StyleChoices = listOf(
    MarkStyles.HIGHLIGHTER to "Highlight",
    MarkStyles.UNDERLINE to "Underline",
    MarkStyles.STRIKE to "Strike",
    MarkStyles.BOX to "Box",
)

private val ShapeChoices = listOf(MarkStyles.SHAPE_MARKER to "Marker", MarkStyles.SHAPE_RECT to "Rectangle")

// What the rows show for a mark, with the default of a value the deck leaves out.
private fun shownStyle(mark: MarkPayload): String = MarkStyles.styleOf(mark) ?: MarkStyles.HIGHLIGHTER

private fun shownShape(mark: MarkPayload): String = MarkStyles.shapeOf(mark) ?: MarkStyles.SHAPE_MARKER

private fun shownColor(mark: MarkPayload): String = mark.color ?: MarkStyles.defaultColor(shownStyle(mark))

/**
 * The plain text of [anchor] on [slide] as shown on [beat], or `null` when it is not a text node
 * there. A mark's range counts characters of this text, which a later step can change.
 */
internal fun markAnchorTextAt(slide: SlideSpec?, anchor: String, beat: Int): String? =
    slide?.let { DocumentThemeResolver.findNode(it.nodes, anchor) }
        ?.let { JsonMergePatch.resolveNodeAtBeat(it, beat) }
        ?.text?.value?.plainText

/**
 * `Mark` section of the Design inspector for a highlight or underline: the characters it marks,
 * its style, colour and look. The range counts characters of the anchored text; an empty end
 * marks to the end of the text.
 */
@Composable
internal fun DocumentMarkSection(controller: DocumentElementInspectorController, node: NodeSpec) {
    val mark = node.mark ?: return
    val anchorText = markAnchorTextAt(controller.activeSlide(), mark.anchor, controller.activeBeat)
    val length = anchorText?.length ?: 0
    val style = shownStyle(mark)
    // The number fields write to the marks selected now, on this build, not to whatever is
    // selected when a typed edit is saved.
    val target = controller.nodeEditTarget(controller.targetsFor(null))
    InspectorSection(title = "Mark", testTag = "ciacola-doc-mark-section") {
        if (anchorText == null) {
            Text(
                "The text this mark is on is not on this slide.",
                style = inspectorCaptionStyle(),
                color = JewelTheme.globalColors.text.warning,
                modifier = Modifier.padding(start = InspectorRowDefaults.LabelInset).testTag("ciacola-mark-missing-anchor"),
            )
        }
        MarkChoiceRow("Style", "style", StyleChoices, style) { picked ->
            controller.setMarkField("style", JsonPrimitive(picked), at = controller.choiceTarget(picked) { it.mark?.let(::shownStyle) })
        }
        if (style == MarkStyles.HIGHLIGHTER) {
            MarkChoiceRow("Shape", "shape", ShapeChoices, shownShape(mark)) { picked ->
                controller.setMarkField("shape", JsonPrimitive(picked), at = controller.choiceTarget(picked) { it.mark?.let(::shownShape) })
            }
        }
        InspectorColorRow(
            label = "Color",
            currentValue = shownColor(mark),
            controller = controller,
            tagPrefix = "doc-mark-color",
            modified = mark.color != null,
            onChanged = { color, inGesture ->
                controller.setMarkField("color", color?.let(::JsonPrimitive), inGesture, controller.choiceTarget(color) { it.mark?.let(::shownColor) })
            },
            onReset = { controller.setMarkField("color", null) },
        )
        // An opacity, so a percentage like the Layout section's (#504); stored as a 0..1 factor.
        MarkNumber(controller, target, "Opacity", "opacity", MarkStyles.opacityOf(mark, style), 0.0..1.0, step = 0.05, decimals = 2, percent = true)
        MarkRange(controller, target, mark, length)
        when (style) {
            MarkStyles.HIGHLIGHTER -> {
                MarkNumber(controller, target, "Height", "extent", mark.extent ?: MarkStyles.DEFAULT_EXTENT, 0.05..2.0, step = 0.05, decimals = 2)
                MarkNumber(controller, target, "Overhang", "padding", mark.padding ?: MarkStyles.DEFAULT_PADDING, -0.5..2.0, step = 0.02, decimals = 2)
            }
            else -> {
                MarkNumber(controller, target, "Thickness", "thickness", mark.thickness ?: MarkStyles.DEFAULT_THICKNESS, 0.005..1.0, step = 0.01, decimals = 3)
                if (style == MarkStyles.UNDERLINE) {
                    MarkNumber(controller, target, "Offset", "offset", mark.offset ?: MarkStyles.DEFAULT_OFFSET, -1.0..2.0, step = 0.02, decimals = 2)
                }
            }
        }
        if (style == MarkStyles.HIGHLIGHTER && MarkStyles.shapeOf(mark) != MarkStyles.SHAPE_RECT) {
            InspectorNumberField(
                value = mark.seed ?: 1,
                onValueChange = { v, inGesture -> controller.setMarkField("seed", JsonPrimitive(v), inGesture, target) },
                tag = "ciacola-mark-seed",
                editTarget = target,
                label = "Variation",
                step = 1,
                range = 0..9999,
                enabled = LocalInspectorEnabled.current,
                onBeginGesture = { controller.beginGesture("Edit mark seed") },
                onCommitGesture = { controller.commitGesture() },
            )
        }
    }
}

/** Start and end of the marked characters. An end at the text's length is written as "to the end". */
@Composable
private fun MarkRange(controller: DocumentElementInspectorController, target: NodeEditTarget?, mark: MarkPayload, length: Int) {
    val max = length.coerceAtLeast(0)
    InspectorNumberField(
        value = mark.start.coerceIn(0, max),
        onValueChange = { v, inGesture -> controller.setMarkField("start", JsonPrimitive(v.coerceIn(0, max)), inGesture, target) },
        tag = "ciacola-mark-start",
        editTarget = target,
        label = "From",
        step = 1,
        range = 0..max,
        enabled = LocalInspectorEnabled.current,
        onBeginGesture = { controller.beginGesture("Edit mark range") },
        onCommitGesture = { controller.commitGesture() },
    )
    InspectorNumberField(
        value = (mark.end ?: max).coerceIn(0, max),
        onValueChange = { v, inGesture ->
            val end = v.coerceIn(0, max)
            controller.setMarkField("end", if (end >= max) null else JsonPrimitive(end), inGesture, target)
        },
        tag = "ciacola-mark-end",
        editTarget = target,
        label = "To",
        step = 1,
        range = 0..max,
        enabled = LocalInspectorEnabled.current,
        onBeginGesture = { controller.beginGesture("Edit mark range") },
        onCommitGesture = { controller.commitGesture() },
    )
}

@Composable
private fun MarkNumber(
    controller: DocumentElementInspectorController,
    target: NodeEditTarget?,
    label: String,
    field: String,
    value: Double,
    range: ClosedFloatingPointRange<Double>,
    step: Double,
    decimals: Int,
    percent: Boolean = false,
) {
    val factor = if (percent) 100.0 else 1.0
    InspectorNumberField(
        value = value * factor,
        onValueChange = { v, inGesture ->
            val rounded = ((v / factor).coerceIn(range) * POW10[decimals]).roundToInt() / POW10[decimals]
            controller.setMarkField(field, JsonPrimitive(rounded), inGesture, target)
        },
        tag = "ciacola-mark-$field",
        editTarget = target,
        label = label,
        step = step * factor,
        range = range.start * factor..range.endInclusive * factor,
        format = if (percent) InspectorNumberFormat.Percent else InspectorNumberFormat.plain(decimals),
        enabled = LocalInspectorEnabled.current,
        onBeginGesture = { controller.beginGesture("Edit mark ${InspectorDisplayNames.fieldWords(field)}") },
        onCommitGesture = { controller.commitGesture() },
        onReset = { controller.setMarkField(field, null) },
    )
}

private val POW10 = doubleArrayOf(1.0, 10.0, 100.0, 1000.0)

@Composable
private fun MarkChoiceRow(label: String, tag: String, choices: List<Pair<String, String>>, current: String, onPick: (String) -> Unit) {
    InspectorLabeledRow(label) {
        InspectorMenuComboBox(
            labelContent = { Text(choices.firstOrNull { it.first == current }?.second ?: current, style = inspectorBodyStyle()) },
            enabled = LocalInspectorEnabled.current,
            modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-mark-$tag"),
            content = {
                for ((value, text) in choices) {
                    selectableItem(selected = current == value, onClick = { onPick(value) }) { Text(text, style = inspectorBodyStyle()) }
                }
            },
        )
    }
}
