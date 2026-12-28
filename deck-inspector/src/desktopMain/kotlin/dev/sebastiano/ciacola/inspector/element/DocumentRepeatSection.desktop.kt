package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RepeatColorRamp
import dev.sebastiano.ciacola.document.RepeatDefaults
import dev.sebastiano.ciacola.document.RepeatLayouts
import dev.sebastiano.ciacola.document.RepeatRamp
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.RepeaterMath
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorRowDefaults
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.InspectorNumberFormat
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.Text

/** The repeat a node gets when the author turns it on: a 30-copy depth stack. */
internal val DefaultRepeat: RepeatSpec = RepeatSpec(
    count = RepeatDefaults.LINE_COUNT,
    step = RepeatDefaults.LINE_STEP,
    colors = RepeatColorRamp(from = "accent", to = "#1A1426"),
)

/**
 * Rewrites the `repeat` of [target] with [transform] (`null` removes it), as one undo step or as part
 * of the active slider gesture. [target] is the node the section shows, which is not always the
 * primary selection: that one can be absent on this build.
 *
 * The repeat belongs to the node, not to a beat: builds animate it through the repeater presets, so these
 * edits write the base node. But when a `change` sets the repeat that the build shows, the base
 * is not what the author sees. Then the edit goes to this build, or to every build with **All builds**.
 */
internal fun DocumentElementInspectorController.editRepeat(
    label: String,
    useActiveGesture: Boolean = false,
    target: NodeEditTarget?,
    transform: (RepeatSpec?) -> RepeatSpec?,
): Boolean {
    if (target == null || target.nodeIds.isEmpty()) return false
    return applyMutation(label, useActiveGesture, at = target) { doc ->
        val slide = doc.slides.firstOrNull { it.id == target.slideId }
        val onlyBeat = target.beat.takeUnless { target.allBuilds }
        target.nodeIds.fold(doc) { acc, id ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, target.slideId, id) { node ->
                if (node.hasChangeOf("repeat", onlyBeat)) {
                    editPayloadOnBuilds(node, "repeat", onlyBeat, anchorBeats, { repeatJson(it.repeat) }) { repeatJson(transform(it.repeat)) }
                } else {
                    node.copy(repeat = transform(node.repeat))
                }
            }
        }
    }
}

private fun repeatJson(repeat: RepeatSpec?): JsonObject? =
    repeat?.let { Json.encodeToJsonElement(RepeatSpec.serializer(), it).jsonObject }

/** The size [node] has on the stage, before any container scales or turns it. `null` when the stage has not measured it. */
private fun DocumentElementInspectorController.measuredNodeSize(node: NodeSpec): Size? {
    val provider = stageBoundsProvider ?: return null
    if (provider(node.id) == null) return null
    val ops = DocumentElementArrangeOps
    val layout = ops.nodeChromeLayoutBounds(this, node.id, provider) ?: return null
    val chain = chromeSlide()?.let { ops.findAncestorChain(it.nodes, node.id) } ?: return layout.size
    return ops.measuredLocalMap(this, chain, node, layout, provider)?.second ?: layout.size
}

/**
 * The `repeat` inspector: turn copies on or off, pick a line or a grid, and set how far, how many,
 * and how the copies scale, turn and fade from the nearest to the farthest. Colour ramp ends are
 * edited in the deck file; here the ramp is on (accent to a dark tone, or the colours it had) or off.
 */
@Composable
internal fun DocumentRepeatSection(controller: DocumentElementInspectorController, node: NodeSpec) {
    val repeat = node.repeat
    // The number fields write here, not to whatever is selected when a typed edit is saved.
    // Only this node: the section shows one node's repeat.
    val target = controller.nodeEditTarget(listOf(node.id))
    // The document keeps no colours for a ramp that is off: the last ones shown here come back with it.
    var lastColors by remember(target?.slideId, node.id) { mutableStateOf(DefaultRepeat.colors) }
    SideEffect { repeat?.colors?.let { lastColors = it } }

    /**
     * One number row. A [format] of [InspectorNumberFormat.Percent] shows a 0..1 factor (scale,
     * opacity) as a percentage, like the Layout section's scale and opacity, and writes it back as a factor.
     */
    @Composable
    fun number(
        key: String,
        label: String,
        value: Double,
        range: ClosedFloatingPointRange<Float>,
        step: Float,
        default: Double?,
        format: InspectorNumberFormat = InspectorNumberFormat.forStep(step.toDouble()),
        onSet: (Double, RepeatSpec) -> RepeatSpec,
    ) {
        val factor = if (format == InspectorNumberFormat.Percent) 100.0 else 1.0
        DocumentNumberControl(
            label = label,
            value = value * factor,
            range = range.start * factor..range.endInclusive * factor,
            format = format,
            step = step * factor,
            tagPrefix = "repeat-$key",
            controller = controller,
            onChanged = { v, inTx -> controller.editRepeat("Edit repeat $label", inTx, target) { it?.let { r -> onSet(v / factor, r) } } },
            onReset = default?.let { d -> fun() { controller.editRepeat("Reset repeat $label", target = target) { it?.let { r -> onSet(d, r) } } } },
            editTarget = target,
            modified = default != null && value != default,
        )
    }

    InspectorSection(title = "Repeat", testTag = "ciacola-doc-repeat-section") {
        RepeatCheckRow("Repeat copies", "enabled", repeat != null) { on ->
            controller.editRepeat(if (on) "Add repeat" else "Remove repeat", target = target) { if (on) it ?: DefaultRepeat else null }
        }
        if (repeat == null) return@InspectorSection
        val isGrid = repeat.layout == RepeatLayouts.GRID
        InspectorLabeledRow("Layout") {
            InspectorMenuComboBox(
                labelContent = { Text(if (isGrid) "Grid" else "Line", style = inspectorBodyStyle()) },
                enabled = LocalInspectorEnabled.current,
                modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-repeat-layout"),
                content = {
                    selectableItem(selected = !isGrid, onClick = {
                        controller.editRepeat("Set repeat layout", target = target) { it?.copy(layout = RepeatLayouts.LINE, columns = null, rows = null, spacing = null) }
                    }) { Text("Line", style = inspectorBodyStyle()) }
                    selectableItem(selected = isGrid, onClick = {
                        controller.editRepeat("Set repeat layout", target = target) { it?.copy(layout = RepeatLayouts.GRID, count = null, step = null) }
                    }) { Text("Grid", style = inspectorBodyStyle()) }
                },
            )
        }
        if (isGrid) {
            number("columns", "Columns", (repeat.columns ?: RepeatDefaults.GRID_COLUMNS).toDouble(), 1f..40f, 1f, RepeatDefaults.GRID_COLUMNS.toDouble(), InspectorNumberFormat.Count) { v, r ->
                r.copy(columns = v.toInt())
            }
            number("rows", "Rows", (repeat.rows ?: RepeatDefaults.GRID_ROWS).toDouble(), 1f..40f, 1f, RepeatDefaults.GRID_ROWS.toDouble(), InspectorNumberFormat.Count) { v, r ->
                r.copy(rows = v.toInt())
            }
            // The stage spaces the grid by the size it draws. A text box is as high as its text, so ask the stage.
            val drawn = controller.measuredNodeSize(node)
            val pitchX = (node.frame?.w ?: drawn?.width?.toDouble())?.times(RepeatDefaults.GRID_PITCH) ?: 100.0
            val pitchY = (node.layoutFrame?.h ?: drawn?.height?.toDouble())?.times(RepeatDefaults.GRID_PITCH) ?: 100.0
            number("spacingX", "Spacing X", repeat.spacing?.x ?: pitchX, 0f..1920f, 1f, null, InspectorNumberFormat.Length) { v, r ->
                r.copy(spacing = Vec2(v, r.spacing?.y ?: pitchY))
            }
            number("spacingY", "Spacing Y", repeat.spacing?.y ?: pitchY, 0f..1080f, 1f, null, InspectorNumberFormat.Length) { v, r ->
                r.copy(spacing = Vec2(r.spacing?.x ?: pitchX, v))
            }
        } else {
            number("count", "Copies", (repeat.count ?: RepeatDefaults.LINE_COUNT).toDouble(), 0f..RepeatDefaults.COPY_BUDGET.toFloat(), 1f, RepeatDefaults.LINE_COUNT.toDouble(), InspectorNumberFormat.Count) { v, r ->
                r.copy(count = v.toInt())
            }
            val step = repeat.step ?: RepeatDefaults.LINE_STEP
            number("stepX", "Step X", step.x, -100f..100f, 0.5f, RepeatDefaults.LINE_STEP.x, InspectorNumberFormat.Length) { v, r ->
                r.copy(step = Vec2(v, (r.step ?: RepeatDefaults.LINE_STEP).y))
            }
            number("stepY", "Step Y", step.y, -100f..100f, 0.5f, RepeatDefaults.LINE_STEP.y, InspectorNumberFormat.Length) { v, r ->
                r.copy(step = Vec2((r.step ?: RepeatDefaults.LINE_STEP).x, v))
            }
        }
        number("scale", "Far scale", repeat.scale?.to ?: 1.0, 0.05f..3f, 0.01f, 1.0, InspectorNumberFormat.Percent) { v, r ->
            r.copy(scale = RepeatRamp(from = r.scale?.from, to = v))
        }
        number("rotation", "Far turn", repeat.rotation?.to ?: 0.0, -180f..180f, 1f, 0.0, InspectorNumberFormat.Angle) { v, r ->
            r.copy(rotation = RepeatRamp(from = r.rotation?.from, to = v))
        }
        number("opacity", "Far opacity", repeat.opacity?.to ?: 1.0, 0f..1f, 0.01f, 1.0, InspectorNumberFormat.Percent) { v, r ->
            r.copy(opacity = RepeatRamp(from = r.opacity?.from, to = v))
        }
        RepeatCheckRow("Color ramp", "colors", repeat.colors != null) { on ->
            controller.editRepeat("Toggle repeat colours", target = target) { it?.copy(colors = if (on) lastColors else null) }
        }
        repeat.colors?.let { colors ->
            Text(
                "${colors.from} to ${colors.to}",
                style = inspectorBodyStyle(),
                color = inspectorSecondaryTextColor(),
                modifier = Modifier.padding(start = InspectorRowDefaults.LabelInset).testTag("ciacola-repeat-colors-summary"),
            )
        }
        RepeatCheckRow("Draw original", "original", repeat.original) { on ->
            controller.editRepeat("Toggle repeat original", target = target) { it?.copy(original = on) }
        }
        val copies = RepeaterMath.copyCount(repeat)
        Text(
            if (copies > RepeatDefaults.COPY_BUDGET) "$copies copies: over the ${RepeatDefaults.COPY_BUDGET} copy budget" else "$copies copies",
            style = inspectorBodyStyle(),
            color = inspectorSecondaryTextColor(),
            modifier = Modifier.padding(start = InspectorRowDefaults.LabelInset).testTag("ciacola-repeat-copy-count"),
        )
    }
}

@Composable
private fun RepeatCheckRow(label: String, tag: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight).padding(start = InspectorRowDefaults.LabelInset).testTag("ciacola-repeat-$tag"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        CheckboxRow(text = label, checked = checked, onCheckedChange = onChange, textStyle = inspectorBodyStyle(), enabled = LocalInspectorEnabled.current)
    }
}
