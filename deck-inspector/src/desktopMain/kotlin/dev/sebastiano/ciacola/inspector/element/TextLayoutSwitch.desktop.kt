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
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.document.snapHalfUnit
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import kotlin.math.ceil
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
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

/** Switches every selected text node to a text box ([toBox]) or a text area, as one undo step. */
internal fun DocumentElementInspectorController.switchTextLayout(toBox: Boolean): Boolean {
    val slideId = activeSlide()?.id ?: return false
    val ids = editTargets().filter { it.resolved.text != null }.map { it.id }
    if (ids.isEmpty()) return false
    val measurer = textHeightMeasurer
    val bounds = stageBoundsProvider
    val label = if (toBox) "Make text box" else "Make text area"
    return applyMutation(label, useActiveGesture = false) { doc ->
        ids.fold(doc) { acc, id ->
            DocumentThemeResolver.updateNodeInSlide(acc, slideId, id) { node ->
                val text = node.text ?: return@updateNodeInSlide node
                if (toBox) {
                    val width = node.frame?.w
                    val textHeight = width?.let { w -> measurer?.heightAt(text.copy(layout = TextLayouts.BOX), w) }
                    node.switchedToTextBox(textHeight)
                } else {
                    val rendered = bounds?.invoke(id)
                    val width = node.frame?.w ?: rendered?.width?.toDouble()
                    val height = width?.let { w -> measurer?.heightAt(text, w) } ?: rendered?.height?.toDouble()
                    if (height == null) node else node.switchedToTextArea(width, height)
                }
            }
        }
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
