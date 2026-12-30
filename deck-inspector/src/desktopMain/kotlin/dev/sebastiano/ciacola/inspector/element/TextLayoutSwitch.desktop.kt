package dev.sebastiano.ciacola.inspector.element

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.state.ToggleableState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PhysicsBodyShapes
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.document.snapHalfUnit
import dev.sebastiano.ciacola.ui.InspectorChoiceControl
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.rememberInspectorRowSegmentedStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.jewel.ui.component.TriStateCheckboxRow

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
 * its place on the stage, also when the frame is turned or scaled: a bottom aligned area keeps its
 * bottom edge, and a middle aligned one its centre, using [textHeight], the height the text lays out
 * to at the frame's width. Text taller than the area is drawn from its top, so it keeps its top edge.
 */
internal fun NodeSpec.switchedToTextBox(textHeight: Double?): NodeSpec {
    val text = text ?: return this
    if (text.isTextBox) return this
    return copy(
        frame = textBoxFrame(frame ?: FrameSpec(), text.verticalAlign, textHeight),
        text = text.copy(layout = TextLayouts.BOX, verticalAlign = null, autofit = null),
    )
}

/**
 * The frame of the text box that this text area with frame [area] becomes, see [switchedToTextBox].
 *
 * A frame with only one coordinate is placed with the other at 0 (see [explicitPosition]), so the
 * missing one is written only when it changes. A frame with neither is placed by its parent's
 * alignment and keeps no position.
 */
private fun NodeSpec.textBoxFrame(area: FrameSpec, verticalAlign: String?, textHeight: Double?): FrameSpec {
    val box = area.copy(h = null)
    val position = area.explicitPosition ?: return box
    val areaHeight = area.h ?: return box
    if (textHeight == null) return box
    // How far down the text starts in the area, in the frame's own axes. Text taller than its area starts at the top.
    val shift = when (verticalAlign) {
        TextVerticalAligns.BOTTOM -> areaHeight - textHeight
        TextVerticalAligns.MIDDLE -> (areaHeight - textHeight) / 2.0
        else -> 0.0
    }.coerceAtLeast(0.0)
    val moved = turnedBoxPosition(position, areaHeight, textHeight, shift) ?: Vec2(position.x, snapHalfUnit(position.y + shift))
    return box.copy(
        x = moved.x.takeUnless { area.x == null && it == position.x },
        y = moved.y.takeUnless { area.y == null && it == position.y },
    )
}

/**
 * The position of a box that draws where the text of a turned (or scaled) area at [position] draws,
 * or `null` for a level, unscaled frame. A node turns and scales about its origin (its centre by
 * default), which sits at a share of the frame's height, so a new height moves the origin. This moves
 * the frame so the box's top-left corner lands where the text's top-left corner is drawn now. [widerBy]
 * is how much wider the box is than the area.
 */
internal fun NodeSpec.turnedBoxPosition(position: Vec2, areaHeight: Double, textHeight: Double, shift: Double, widerBy: Double = 0.0): Vec2? {
    val scaleX = scale?.scaleX ?: 1.0
    val scaleY = scale?.scaleY ?: 1.0
    if (abs(rotation % 360.0) < 1e-9 && scaleY == 1.0 && (scaleX == 1.0 || widerBy == 0.0)) return null
    val originY = origin?.y ?: 0.5
    val radians = rotation * PI / 180.0
    // The text's top-left corner, measured down the frame's y axis from the area's origin, minus
    // where the box's own origin puts it: the origin must move by that much, turned and scaled.
    val down = (shift + originY * (textHeight - areaHeight)) * scaleY
    // The same along the x axis, where the text starts at the area's left edge.
    val originRight = (origin?.x ?: 0.5) * widerBy
    val right = originRight * scaleX
    val x = position.x - originRight + cos(radians) * right - sin(radians) * down
    val y = position.y - originY * (textHeight - areaHeight) + sin(radians) * right + cos(radians) * down
    return Vec2(snapHalfUnit(x), snapHalfUnit(y))
}

/**
 * Switches every selected text node to a text box ([toBox]) or a text area, as one undo step: on this
 * build, or on every build with **All builds**. Each build is converted from what it shows, so an
 * element that moves or grows between builds still does, and its text stays in place on each of them.
 */
internal fun DocumentElementInspectorController.switchTextLayout(toBox: Boolean): Boolean {
    val at = nodeEditTarget(targetsFor(null)) ?: return false
    val shown = activeSlide() ?: return false
    val switches = at.nodeIds.any { id ->
        val node = DocumentThemeResolver.findNode(shown.nodes, id) ?: return@any false
        JsonMergePatch.resolveNodeAtBeat(node, at.beat).text?.let { it.isTextBox != toBox } == true
    }
    if (!switches) return false
    val measurer = textHeightMeasurer
    val rendered = at.nodeIds.associateWith { renderedFrameBox(it) }
    return applyMutation(if (toBox) "Make text box" else "Make text area", useActiveGesture = false) { doc ->
        val slide = doc.slides.firstOrNull { it.id == at.slideId }
        at.nodeIds.fold(doc) { acc, id ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, at.slideId, id) { node ->
                withTextLayout(node, at, anchorBeats) { was ->
                    val switched = was.switchedLayout(toBox, measurer, rendered[id])
                    // The weight in a row sets the width: what the box measures now does not become a width of its own.
                    val keepsShare = was.frame?.w == null && weightedSide(slide?.parentOf(id), was) == WeightedSide.Width
                    if (keepsShare) switched.copy(frame = switched.frame?.copy(w = null)) else switched
                }
            }
        }
    }
}

/**
 * Why the selected text areas cannot become text boxes, or `null` when they can. A physics body made
 * from an element takes its size from the element's own frame, so that frame cannot drop its height.
 * A switch on a later build alone leaves that frame as it is.
 */
private fun DocumentElementInspectorController.textBoxProblem(): String? {
    val at = nodeEditTarget(targetsFor(null)) ?: return null
    if (at.beat > 0 && !at.allBuilds) return null
    val nodes = activeSlide()?.nodes.orEmpty()
    val areaIds = at.nodeIds.filter { DocumentThemeResolver.findNode(nodes, it)?.text?.isTextBox == false }
    return "A physics body made from this text needs its height".takeIf { nodes.haveBodyMadeFrom(areaIds) }
}

/** Whether a physics body of these nodes, or of the ones inside them, is made from one of the elements [ids]. */
internal fun List<NodeSpec>.haveBodyMadeFrom(ids: Collection<String>): Boolean = any { node ->
    node.particles?.physics?.bodies.orEmpty().any { it.shape == PhysicsBodyShapes.NODE && it.node in ids } || node.children.haveBodyMadeFrom(ids)
}

/**
 * The box that the stage measured for [nodeId] on the active build, in the units of its frame: the scale and
 * rotation of its containers are taken out. `null` when the stage does not draw it.
 */
private fun DocumentElementInspectorController.renderedFrameBox(nodeId: String): Rect? {
    val measured = stageBoundsProvider?.invoke(nodeId) ?: return null
    val chain = DocumentElementArrangeOps.findAncestorChain(activeSlide()?.nodes.orEmpty(), nodeId) ?: return measured
    val layers = DocumentElementArrangeOps.ancestorLayers(this, chain, stageBoundsProvider)
    return boxBeforeLayers(measured, layers, JsonMergePatch.resolveNodeAtBeat(chain.last(), activeBeat).layoutFrame)
}

/** This node as one build shows it, switched. [rendered] is its [renderedFrameBox]. */
private fun NodeSpec.switchedLayout(toBox: Boolean, measurer: DocumentTextHeightMeasurer?, rendered: Rect?): NodeSpec {
    val text = text ?: return this
    if (toBox) {
        val textHeight = frame?.w?.let { w -> measurer?.heightAt(text.copy(layout = TextLayouts.BOX), w) }
        return switchedToTextBox(textHeight)
    }
    val width = frame?.w ?: rendered?.width?.toDouble()
    val height = width?.let { w -> measurer?.heightAt(text, w) } ?: rendered?.height?.toDouble()
    return height?.let { switchedToTextArea(width, it) } ?: this
}

private fun withTextLayout(
    node: NodeSpec,
    at: NodeEditTarget,
    anchorBeats: Set<Int>,
    switched: (NodeSpec) -> NodeSpec,
): NodeSpec {
    if (node.text == null) return node
    return editEachBuild(node, anchorBeats, firstBeat = if (at.allBuilds) 0 else at.beat) { was, now, isFirst ->
        // With `This build`, a later build follows the switch only if it takes its layout from this one.
        val follows = at.allBuilds || isFirst || now.text?.layout != was.text?.layout
        if (follows) textLayoutSwitchPatch(now, switched(was)) else null
    }
}

/**
 * The merge patch that turns [before] into [after] for the keys a layout switch changes: the
 * frame's position, width and height, and the text's layout, vertical alignment and autofit. A key the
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
        diff("x", before.frame?.x, after.frame?.x)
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
 * sits and whether it shrinks to fit. Both choices are [InspectorChoiceControl]s sized for the 24dp
 * row ([rememberInspectorRowSegmentedStyle]), so their labels are never cut, and they become
 * dropdowns when the inspector is too narrow for the segments. With several [texts], a value they do
 * not share shows as mixed, and the text area rows show and edit only the text areas.
 */
@Composable
internal fun TextLayoutControls(controller: DocumentElementInspectorController, texts: List<EditTarget>) {
    val enabled = LocalInspectorEnabled.current
    val segmentStyle = rememberInspectorRowSegmentedStyle()
    val boxProblem = controller.textBoxProblem()
    val typing = LocalPendingTextEdits.current
    InspectorLabeledRow("Layout") {
        InspectorChoiceControl(
            options = listOf(true, false),
            selected = texts.mapNotNull { it.resolved.text?.isTextBox }.distinct().singleOrNull(),
            label = { box -> if (box) "Text box" else "Text area" },
            onSelect = { box ->
                // The click takes no focus. The switch can move the frame, and a typed Y saved later would undo that.
                typing?.flushAll()
                controller.switchTextLayout(toBox = box)
            },
            modifier = Modifier.weight(1f),
            enabled = enabled,
            tag = { box -> if (box) "ciacola-doc-text-layout-box" else "ciacola-doc-text-layout-area" },
            isAvailable = { box -> !box || boxProblem == null },
            tooltip = { box -> boxProblem.takeIf { box } },
            placeholder = MIXED_VALUE_PLACEHOLDER,
            textStyle = inspectorBodyStyle(),
            segmentedButtonStyle = segmentStyle,
        )
    }
    val areas = texts.filter { it.resolved.text?.isTextBox == false }
    if (areas.isEmpty()) return
    val areaIds = areas.map { it.id }
    InspectorLabeledRow("Vertical") {
        InspectorChoiceControl(
            options = listOf(TextVerticalAligns.TOP, TextVerticalAligns.MIDDLE, TextVerticalAligns.BOTTOM),
            selected = areas.map { it.resolved.text?.verticalAlign ?: TextVerticalAligns.TOP }.distinct().singleOrNull(),
            label = { align -> align.replaceFirstChar { it.uppercase() } },
            onSelect = { align ->
                // Top is the default, so it is stored as no value.
                val value = if (align == TextVerticalAligns.TOP) JsonNull else JsonPrimitive(align)
                controller.setTextChoice("verticalAlign", value, align, ids = areaIds) { it.verticalAlign ?: TextVerticalAligns.TOP }
            },
            modifier = Modifier.weight(1f),
            enabled = enabled,
            tag = { align -> "ciacola-doc-text-vertical-$align" },
            placeholder = MIXED_VALUE_PLACEHOLDER,
            textStyle = inspectorBodyStyle(),
            segmentedButtonStyle = segmentStyle,
        )
    }
    val shrinks = sharedToggleState(areas.map { it.resolved.text?.autofit == true })
    TriStateCheckboxRow(
        text = "Shrink text to fit",
        state = shrinks,
        onClick = {
            val checked = shrinks != ToggleableState.On
            controller.setTextChoice("autofit", if (checked) JsonPrimitive(true) else JsonNull, checked, ids = areaIds) { it.autofit == true }
        },
        enabled = enabled,
        textStyle = inspectorBodyStyle(),
        modifier = Modifier.testTag("ciacola-doc-text-autofit"),
    )
}

/** The checkbox state for [values], one per selected element: in between when they differ. */
internal fun sharedToggleState(values: List<Boolean>): ToggleableState =
    values.distinct().singleOrNull()?.let(::ToggleableState) ?: ToggleableState.Indeterminate
