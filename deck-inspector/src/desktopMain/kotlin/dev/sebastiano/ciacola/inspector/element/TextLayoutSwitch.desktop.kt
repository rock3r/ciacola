package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
import dev.sebastiano.ciacola.inspector.document.snapHalfUnit
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import kotlin.math.ceil
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.SegmentedControl
import org.jetbrains.jewel.ui.component.SegmentedControlButtonData
import org.jetbrains.jewel.ui.component.Text

/**
 * This node as a text area: the frame keeps the size the text box renders at ([renderedWidth] when
 * the box has no width, and [renderedHeight]), and the text shrinks to fit from now on.
 */
internal fun NodeSpec.switchedToTextArea(renderedWidth: Double?, renderedHeight: Double): NodeSpec {
    val text = text ?: return this
    if (!text.isTextBox) return this
    val frame = frame ?: FrameSpec()
    val width = frame.w ?: renderedWidth
    return copy(
        frame = frame.copy(w = width?.let(::snapHalfUnit), h = ceil(renderedHeight * 2.0) / 2.0),
        text = text.copy(layout = TextLayouts.AREA, autofit = true),
    )
}

/**
 * This node as a text box: the frame drops its height, so it hugs the text again. The text keeps
 * its place on the stage: a bottom aligned area keeps its bottom edge, and a middle aligned one its
 * centre, using [textHeight], the height the text lays out to at the frame's width.
 */
internal fun NodeSpec.switchedToTextBox(textHeight: Double?): NodeSpec {
    val text = text ?: return this
    if (text.isTextBox) return this
    val frame = frame ?: FrameSpec()
    val areaHeight = frame.h
    val shift = if (areaHeight != null && textHeight != null) {
        when (text.verticalAlign) {
            TextVerticalAligns.BOTTOM -> areaHeight - textHeight
            TextVerticalAligns.MIDDLE -> (areaHeight - textHeight) / 2.0
            else -> 0.0
        }
    } else {
        0.0
    }
    val y = frame.y?.let { snapHalfUnit(it + shift) } ?: frame.y
    return copy(
        frame = frame.copy(y = y, h = null),
        text = text.copy(layout = TextLayouts.BOX, verticalAlign = null, autofit = null),
    )
}

/**
 * Switches every selected text node to a text box ([toBox]) or a text area, as one undo step. The
 * conversion starts from each node as it resolves at the active build, and the result goes through
 * the beat-aware patch path, so it honours the active build and the `All builds` toggle like every
 * other edit.
 */
internal fun DocumentElementInspectorController.switchTextLayout(toBox: Boolean): Boolean {
    val measurer = textHeightMeasurer
    val bounds = stageBoundsProvider
    val patches = editTargets().mapNotNull { target ->
        val node = target.resolved
        val text = node.text ?: return@mapNotNull null
        val switched = if (toBox) {
            val width = node.frame?.w
            val textHeight = width?.let { w -> measurer?.heightAt(text.copy(layout = TextLayouts.BOX), w) }
            node.switchedToTextBox(textHeight)
        } else {
            val rendered = bounds?.invoke(target.id)
            val width = node.frame?.w ?: rendered?.width?.toDouble()
            val height = width?.let { w -> measurer?.heightAt(text, w) } ?: rendered?.height?.toDouble()
            height?.let { node.switchedToTextArea(width, it) } ?: node
        }
        textLayoutSwitchPatch(node, switched)?.let { target.id to it }
    }.toMap()
    if (patches.isEmpty()) return false
    return applyPatchesToNodes(if (toBox) "Make text box" else "Make text area", patches)
}

/**
 * The merge patch that turns [before] into [after] for the keys a layout switch changes: the
 * frame's y, width and height, and the text's layout, vertical alignment and autofit. A key the
 * switch clears becomes an explicit `null`. `null` when nothing changes.
 */
internal fun textLayoutSwitchPatch(before: NodeSpec, after: NodeSpec): JsonObject? {
    fun JsonObjectBuilder.diff(key: String, old: Any?, new: Any?) {
        if (old == new) return
        when (new) {
            null -> put(key, JsonNull)
            is Double -> put(key, new)
            is Boolean -> put(key, new)
            else -> put(key, new.toString())
        }
    }
    val frame = buildJsonObject {
        diff("y", before.frame?.y, after.frame?.y)
        diff("w", before.frame?.w, after.frame?.w)
        diff("h", before.frame?.h, after.frame?.h)
    }
    val text = buildJsonObject {
        diff("layout", before.text?.layout, after.text?.layout)
        diff("verticalAlign", before.text?.verticalAlign, after.text?.verticalAlign)
        diff("autofit", before.text?.autofit, after.text?.autofit)
    }
    if (frame.isEmpty() && text.isEmpty()) return null
    return buildJsonObject {
        if (frame.isNotEmpty()) put("frame", frame)
        if (text.isNotEmpty()) put("text", text)
    }
}

/**
 * The Text section's layout controls: a text box or a text area, and for a text area where its text
 * sits and whether it shrinks to fit.
 */
@Composable
internal fun TextLayoutControls(controller: DocumentElementInspectorController, text: TextPayload) {
    val enabled = LocalInspectorEnabled.current
    InspectorLabeledRow("Layout") {
        Box(Modifier.fillMaxWidth()) {
            SegmentedControl(
                enabled = enabled,
                buttons = listOf(true, false).map { box ->
                    SegmentedControlButtonData(
                        selected = text.isTextBox == box,
                        content = { _ ->
                            Text(
                                if (box) "Text box" else "Text area",
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.testTag(if (box) "ciacola-doc-text-layout-box" else "ciacola-doc-text-layout-area"),
                            )
                        },
                        onSelect = { if (text.isTextBox != box) controller.switchTextLayout(toBox = box) },
                    )
                },
            )
        }
    }
    if (text.isTextBox) return
    val current = text.verticalAlign ?: TextVerticalAligns.TOP
    InspectorLabeledRow("Vertical") {
        Box(Modifier.fillMaxWidth()) {
            SegmentedControl(
                enabled = enabled,
                buttons = listOf(TextVerticalAligns.TOP, TextVerticalAligns.MIDDLE, TextVerticalAligns.BOTTOM).map { align ->
                    SegmentedControlButtonData(
                        selected = current == align,
                        content = { _ ->
                            Text(
                                align.replaceFirstChar { it.uppercase() },
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.testTag("ciacola-doc-text-vertical-$align"),
                            )
                        },
                        onSelect = {
                            if (current != align) {
                                // Top is the default, so it is stored as no value.
                                val value = if (align == TextVerticalAligns.TOP) JsonNull else JsonPrimitive(align)
                                controller.setTextProperty("verticalAlign", value)
                            }
                        },
                    )
                },
            )
        }
    }
    CheckboxRow(
        text = "Shrink text to fit",
        checked = text.autofit == true,
        onCheckedChange = { checked ->
            controller.setTextProperty("autofit", if (checked) JsonPrimitive(true) else JsonNull)
        },
        enabled = enabled,
        textStyle = inspectorBodyStyle(),
        modifier = Modifier.testTag("ciacola-doc-text-autofit"),
    )
}
