package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.fillMaxWidth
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
import dev.sebastiano.ciacola.document.clampedRange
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
import org.jetbrains.jewel.ui.component.InlineInformationBanner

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

/** A selected mark on the active build, and the length of the text it is on (0 when that text is not there). */
private class SelectedMark(val id: String, val mark: MarkPayload, val textLength: Int) {
    val style: String = shownStyle(mark)
    val isHighlight: Boolean = style == MarkStyles.HIGHLIGHTER
}

/**
 * `Mark` section of the Design inspector for a highlight or underline: the characters it marks,
 * its style, colour and look. The range counts characters of the anchored text; an empty end
 * marks to the end of the text.
 *
 * With several marks selected, a row shows and edits the ones that use it on this build, and shows a
 * value they do not share as mixed. A range counts the characters of one text, so From and To lock
 * when the marks are on different texts.
 */
@Composable
internal fun DocumentMarkSection(controller: DocumentElementInspectorController, node: NodeSpec, targets: List<EditTarget>) {
    val mark = node.mark ?: return
    val slide = controller.activeSlide()
    val marks = targets.mapNotNull { target ->
        target.resolved.mark?.let { SelectedMark(target.id, it, markAnchorTextAt(slide, it.anchor, controller.activeBeat)?.length ?: 0) }
    }
    val highlights = marks.filter { it.isHighlight }
    InspectorSection(title = "Mark", testTag = "ciacola-doc-mark-section") {
        if (markAnchorTextAt(slide, mark.anchor, controller.activeBeat) == null) {
            Text(
                "The text this mark is on is not on this slide.",
                style = inspectorCaptionStyle(),
                color = JewelTheme.globalColors.text.warning,
                modifier = Modifier.padding(start = InspectorRowDefaults.LabelInset).testTag("ciacola-mark-missing-anchor"),
            )
        }
        MarkChoiceRow(controller, "Style", "style", StyleChoices, marks, ::shownStyle)
        MarkChoiceRow(controller, "Shape", "shape", ShapeChoices, highlights, ::shownShape)
        val colors = marks.map { shownColor(it.mark) }.distinct()
        InspectorColorRow(
            label = "Color",
            currentValue = colors.firstOrNull(),
            mixed = colors.size > 1,
            controller = controller,
            tagPrefix = "doc-mark-color",
            modified = marks.any { it.mark.color != null },
            onChanged = { color, inGesture ->
                controller.setMarkField("color", color?.let(::JsonPrimitive), inGesture, controller.choiceTarget(color) { it.mark?.let(::shownColor) })
            },
            onReset = { controller.setMarkField("color", null) },
        )
        // An opacity, so a percentage like the Layout section's (#504); stored as a 0..1 factor.
        MarkNumber(controller, marks, "Opacity", "opacity", 0.0..1.0, step = 0.05, decimals = 2, percent = true) { MarkStyles.opacityOf(it, shownStyle(it)) }
        MarkRange(controller, marks)
        MarkNumber(controller, highlights, "Height", "extent", 0.05..2.0, step = 0.05, decimals = 2) { it.extent ?: MarkStyles.DEFAULT_EXTENT }
        MarkNumber(controller, highlights, "Overhang", "padding", -0.5..2.0, step = 0.02, decimals = 2) { it.padding ?: MarkStyles.DEFAULT_PADDING }
        MarkNumber(controller, marks - highlights.toSet(), "Thickness", "thickness", 0.005..1.0, step = 0.01, decimals = 3) {
            it.thickness ?: MarkStyles.DEFAULT_THICKNESS
        }
        MarkNumber(controller, marks.filter { it.style == MarkStyles.UNDERLINE }, "Offset", "offset", -1.0..2.0, step = 0.02, decimals = 2) {
            it.offset ?: MarkStyles.DEFAULT_OFFSET
        }
        val uneven = highlights.filter { MarkStyles.shapeOf(it.mark) != MarkStyles.SHAPE_RECT }
        if (uneven.isNotEmpty()) {
            val seeds = uneven.map { it.mark.seed ?: 1 }
            val target = controller.nodeEditTarget(uneven.map { it.id })
            InspectorNumberField(
                value = seeds.first(),
                mixed = seeds.distinct().size > 1,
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

/**
 * Start and end of the marked characters. An end at the text's length is written as "to the end".
 * With **All builds**, every step moves by the same number of characters ([setMarkEdge]). Both lock
 * when [marks] are on different texts.
 */
@Composable
private fun MarkRange(controller: DocumentElementInspectorController, marks: List<SelectedMark>) {
    val oneText = marks.distinctBy { it.mark.anchor }.size == 1
    val enabled = LocalInspectorEnabled.current && oneText
    val max = marks.maxOf { it.textLength }
    val target = controller.nodeEditTarget(marks.map { it.id })
    if (!oneText) {
        InlineInformationBanner(
            text = "Select marks on one text to change the characters they mark.",
            modifier = Modifier.fillMaxWidth().testTag("ciacola-mark-range-notice"),
        )
    }
    val starts = marks.map { it.mark.start.coerceIn(0, it.textLength) }
    InspectorNumberField(
        value = starts.first(),
        mixed = starts.distinct().size > 1,
        onValueChange = { v, inGesture -> controller.setMarkEdge(MarkEdge.Start, v, max, inGesture, target) },
        tag = "ciacola-mark-start",
        editTarget = target,
        label = "From",
        step = 1,
        range = 0..max,
        enabled = enabled,
        onBeginGesture = { controller.beginGesture("Edit mark range") },
        onCommitGesture = { controller.commitGesture() },
    )
    val ends = marks.map { (it.mark.end ?: it.textLength).coerceIn(0, it.textLength) }
    InspectorNumberField(
        value = ends.first(),
        mixed = ends.distinct().size > 1,
        onValueChange = { v, inGesture -> controller.setMarkEdge(MarkEdge.End, v, max, inGesture, target) },
        tag = "ciacola-mark-end",
        editTarget = target,
        label = "To",
        step = 1,
        range = 0..max,
        enabled = enabled,
        onBeginGesture = { controller.beginGesture("Edit mark range") },
        onCommitGesture = { controller.commitGesture() },
    )
    // Below the fields, so they stay under the pointer while a drag shows and hides it.
    if (oneText && max > 0 && marks.any { it.mark.clampedRange(it.textLength) == null }) {
        InlineInformationBanner(
            text = "A mark shows when From is less than To.",
            modifier = Modifier.fillMaxWidth().testTag("ciacola-mark-range-empty"),
        )
    }
}

/** One number of [marks]. Nothing when none of the selected marks uses it. */
@Composable
private fun MarkNumber(
    controller: DocumentElementInspectorController,
    marks: List<SelectedMark>,
    label: String,
    field: String,
    range: ClosedFloatingPointRange<Double>,
    step: Double,
    decimals: Int,
    percent: Boolean = false,
    read: (MarkPayload) -> Double,
) {
    if (marks.isEmpty()) return
    val factor = if (percent) 100.0 else 1.0
    val values = marks.map { read(it.mark) }
    // The field writes to these marks, on this build, not to whatever is selected when a typed edit is saved.
    val target = controller.nodeEditTarget(marks.map { it.id })
    InspectorNumberField(
        value = values.first() * factor,
        mixed = values.distinct().size > 1,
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
        onReset = { controller.setMarkField(field, null, at = target) },
    )
}

private val POW10 = doubleArrayOf(1.0, 10.0, 100.0, 1000.0)

/** One choice of [marks]. [shown] reads it, with the default of a value the deck leaves out. Nothing when none uses it. */
@Composable
private fun MarkChoiceRow(
    controller: DocumentElementInspectorController,
    label: String,
    field: String,
    choices: List<Pair<String, String>>,
    marks: List<SelectedMark>,
    shown: (MarkPayload) -> String,
) {
    if (marks.isEmpty()) return
    val ids = marks.map { it.id }
    val current = marks.map { shown(it.mark) }.distinct().singleOrNull()
    InspectorLabeledRow(label) {
        InspectorMenuComboBox(
            labelContent = { Text(choices.firstOrNull { it.first == current }?.second ?: MIXED_VALUE_PLACEHOLDER, style = inspectorBodyStyle()) },
            enabled = LocalInspectorEnabled.current,
            modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-mark-$field"),
            content = {
                for ((value, text) in choices) {
                    selectableItem(
                        selected = current == value,
                        onClick = { controller.setMarkField(field, JsonPrimitive(value), at = controller.choiceTarget(value, ids) { it.mark?.let(shown) }) },
                    ) { Text(text, style = inspectorBodyStyle()) }
                }
            },
        )
    }
}
