package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.ui.InspectorNumberFormat
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.effects.ConnectorAnchor
import dev.sebastiano.ciacola.effects.ConnectorStyle
import dev.sebastiano.ciacola.effects.connectorAnchorOf
import dev.sebastiano.ciacola.effects.connectorHeadsOf
import dev.sebastiano.ciacola.effects.connectorStyleOf
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.HeadStyle
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.effectiveStroke
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorRowDefaults
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.InlineInformationBanner
import org.jetbrains.jewel.ui.component.Text

/** The anchors Studio writes (canonical names, see `connectorAnchorOf`); `null` is Auto, the facing edges. */
private val ConnectorAnchors = listOf(
    null to "Auto",
    "top" to "Top",
    "bottom" to "Bottom",
    "start" to "Left",
    "end" to "Right",
    "center" to "Center",
)

/** The styles Studio writes (canonical names, see `connectorStyleOf`); `null` is Arrow. */
private val ConnectorStyles = listOf(
    null to "Arrow",
    "line" to "Line",
    "curvedArrow" to "Curved arrow",
    "orthogonal" to "Orthogonal",
    "treeEdge" to "Tree edge",
)

/** The names of the sides and styles in the pickers, for a message that lists the choices. */
internal val connectorSideNames: List<String> get() = ConnectorAnchors.map { it.second }
internal val connectorStyleNames: List<String> get() = ConnectorStyles.map { it.second }

/** A stored value as the picker shows it, and a note when Studio does not recognise it. */
private class PickerValue(val label: String, val note: String? = null)

/** How a stored anchor reads: its side (DECK-SCHEMA's older names included), or the raw value and Auto. */
private fun anchorValue(raw: String?): PickerValue = when (connectorAnchorOf(raw)) {
    null -> PickerValue("$raw · Auto", "\u201C$raw\u201D isn\u2019t a side Studio knows, so Studio draws it as Auto.")
    ConnectorAnchor.Auto -> PickerValue("Auto")
    ConnectorAnchor.Top -> PickerValue("Top")
    ConnectorAnchor.Bottom -> PickerValue("Bottom")
    ConnectorAnchor.Start -> PickerValue("Left")
    ConnectorAnchor.End -> PickerValue("Right")
    ConnectorAnchor.Center -> PickerValue("Center")
}

/** How a stored style reads: its style (DECK-SCHEMA's older names included), or the raw value and Arrow. */
private fun styleValue(raw: String?): PickerValue = when (connectorStyleOf(raw)) {
    null -> PickerValue("$raw · Arrow", "\u201C$raw\u201D isn\u2019t a style Studio knows, so Studio draws it as Arrow.")
    ConnectorStyle.Arrow -> PickerValue("Arrow")
    ConnectorStyle.Line -> PickerValue("Line")
    ConnectorStyle.CurvedArrow -> PickerValue("Curved arrow")
    ConnectorStyle.Orthogonal -> PickerValue("Orthogonal")
    ConnectorStyle.TreeEdge -> PickerValue("Tree edge")
}

/**
 * Writes one field of the `connector` payload at the current build, in one undo step: to [nodeId]
 * only, or to every selected connector when it is `null`. [at] replaces the connectors, slide and build.
 */
internal fun DocumentElementInspectorController.setConnectorField(
    field: List<String>,
    value: JsonElement,
    label: String,
    nodeId: String? = null,
    at: NodeEditTarget? = null,
): Boolean = applyPatchAtCurrentBeat(label, JsonMergePatch.nestedPatch(listOf("connector") + field, value), nodeId, at = at)

private fun flatten(nodes: List<NodeSpec>): List<NodeSpec> = nodes.flatMap { listOf(it) + flatten(it.children) }

/**
 * The **Connector** section (#154): the two elements it joins and the anchor on each, its style,
 * stroke, heads and gap. The ends belong to one connector, so they lock with several selected; the
 * rest applies to every selected connector, and shows a value they do not share as mixed. Studio
 * draws the route from the style, so a banner says the bends cannot be placed by hand.
 */
@Composable
internal fun DocumentConnectorSection(controller: DocumentElementInspectorController, node: NodeSpec, targets: List<EditTarget>) {
    val connector = node.connector ?: return
    val connectors = targets.filter { it.resolved.connector != null }

    /** What a picker shows: the value the selected connectors share, or `null` when they differ. */
    fun shared(read: (ConnectorPayload) -> PickerValue): PickerValue? =
        connectors.mapNotNull { it.resolved.connector?.let(read) }.distinctBy { it.label }.singleOrNull()
    val single = controller.selectedNodeIds.size <= 1
    val ends = flatten(controller.activeSlide()?.nodes.orEmpty()).filter { it.kind != NodeKind.Connector && it.id != node.id }
    InspectorSection(title = "Connector", testTag = "ciacola-doc-inspector-connector-section") {
        Text(
            "Position comes from the connected elements.",
            style = inspectorCaptionStyle(),
            color = JewelTheme.globalColors.text.info,
            modifier = Modifier.padding(start = InspectorRowDefaults.LabelInset).testTag("ciacola-doc-connector-position-note"),
        )
        if (!single) {
            InlineInformationBanner(
                text = "Select one connector to change the elements it joins.",
                modifier = Modifier.fillMaxWidth().testTag("ciacola-doc-connector-single-notice"),
            )
        }
        for (from in listOf(true, false)) {
            val end = if (from) "from" else "to"
            val current = if (from) connector.from else connector.to
            val other = if (from) connector.to else connector.from
            InspectorLabeledRow(if (from) "From" else "To") {
                InspectorMenuComboBox(
                    labelContent = {
                        val target = ends.firstOrNull { it.id == current }
                        Text(
                            target?.let { controller.displayNameOf(it) } ?: "$current (missing)",
                            style = inspectorBodyStyle(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    enabled = single && LocalInspectorEnabled.current,
                    modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-doc-connector-$end"),
                    content = {
                        for (target in ends) {
                            // A line from an element to itself has no route around it.
                            if (target.id == other && target.id != current) continue
                            selectableItem(
                                selected = target.id == current,
                                // This connector only: its ends are its own.
                                onClick = { controller.setConnectorField(listOf(end), JsonPrimitive(target.id), "Edit connector end", nodeId = node.id) },
                            ) { Text(controller.displayNameOf(target), style = inspectorBodyStyle()) }
                        }
                    },
                )
            }
            fun anchor(connector: ConnectorPayload) = anchorValue(if (from) connector.fromAnchor else connector.toAnchor)
            ConnectorPicker(
                label = if (from) "From side" else "To side",
                tag = "ciacola-doc-connector-$end-anchor",
                current = shared(::anchor),
                options = ConnectorAnchors,
                onPick = { value ->
                    val at = controller.choiceTarget(anchorValue(value).label) { node -> node.connector?.let { anchor(it).label } }
                    controller.setConnectorField(listOf("${end}Anchor"), value?.let(::JsonPrimitive) ?: JsonNull, "Edit connector side", at = at)
                },
            )
        }
        ConnectorPicker(
            label = "Style",
            tag = "ciacola-doc-connector-style",
            current = shared { styleValue(it.style) },
            options = ConnectorStyles,
            onPick = { value ->
                val at = controller.choiceTarget(styleValue(value).label) { node -> node.connector?.let { styleValue(it.style).label } }
                controller.setConnectorField(listOf("style"), value?.let(::JsonPrimitive) ?: JsonNull, "Edit connector style", at = at)
            },
        )
        ConnectorStroke(controller, connectors)
        for (start in listOf(true, false)) {
            fun head(connector: ConnectorPayload) = connectorHeadsOf(connector).let { if (start) it.start else it.end }
            ConnectorPicker(
                label = if (start) "Start" else "End",
                tag = "ciacola-doc-connector-head-${if (start) "start" else "end"}",
                current = shared { PickerValue(head(it).name) },
                options = HeadStyle.entries.map { it to it.name },
                onPick = { value ->
                    val at = controller.choiceTarget(value) { node -> node.connector?.let(::head) }
                    controller.setConnectorHead(start, value, at)
                },
            )
        }
        val gap = remember {
            GridProperty(
                label = "Gap",
                tag = "ciacola-doc-connector-gap",
                undoLabel = "Edit connector gap",
                keyPath = listOf("connector", "gap"),
                labelWidth = 72.dp,
                format = InspectorNumberFormat.Length,
                range = 0.0..1e4,
                defaultValue = 0.0,
                read = { _, t -> t.resolved.connector?.gap ?: 0.0 },
                write = { v -> buildJsonObject { put("connector", buildJsonObject { put("gap", roundToLength(v.coerceAtLeast(0.0))) }) } },
            )
        }
        GridPropertyField(controller, gap, connectors)
        InlineInformationBanner(
            text = "Studio draws the route from the style; its bends can't be placed by hand.",
            modifier = Modifier.fillMaxWidth().testTag("ciacola-doc-connector-route-notice"),
        )
    }
}

/**
 * A labelled picker whose [options] pair the stored value (`null` to leave it out) with its label.
 * The picker keeps one line; a [PickerValue.note] goes in a caption under the row. Without a
 * [current] value the selected connectors differ, and the picker reads `Mixed`.
 */
@Composable
private fun <T> ConnectorPicker(label: String, tag: String, current: PickerValue?, options: List<Pair<T, String>>, onPick: (T) -> Unit) {
    InspectorLabeledRow(label) {
        InspectorMenuComboBox(
            labelContent = { Text(current?.label ?: MIXED_VALUE_PLACEHOLDER, style = inspectorBodyStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            enabled = LocalInspectorEnabled.current,
            modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag(tag),
            content = {
                for ((value, text) in options) {
                    selectableItem(selected = text == current?.label, onClick = { onPick(value) }) { Text(text, style = inspectorBodyStyle()) }
                }
            },
        )
    }
    current?.note?.let { note ->
        Text(
            note,
            style = inspectorCaptionStyle(),
            color = JewelTheme.globalColors.text.warning,
            modifier = Modifier.padding(start = InspectorRowDefaults.LabelInset + InspectorRowDefaults.LabelWidth + InspectorRowDefaults.Gap)
                .testTag("$tag-note"),
        )
    }
}

/**
 * Sets the stroke width of each connector in [widths], by its id, in one undo step: on this build,
 * or on every build with **All builds**. A build without a stroke of its own keeps the default line.
 * [at] replaces the active slide, build and **All builds** choice.
 */
internal fun DocumentElementInspectorController.setConnectorWidths(
    label: String,
    widths: Map<String, Double>,
    useActiveGesture: Boolean = false,
    at: NodeEditTarget? = null,
): Boolean {
    if (widths.isEmpty()) return false
    val target = at ?: nodeEditTarget(widths.keys.toList()) ?: return false
    return applyMutation(label, useActiveGesture, at = target) { doc ->
        val slide = doc.slides.firstOrNull { it.id == target.slideId }
        widths.entries.fold(doc) { acc, (id, width) ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, target.slideId, id) { node ->
                withConnectorWidth(node, target.beat.takeUnless { target.allBuilds }, anchorBeats) { width.coerceAtLeast(0.0) }
            }
        }
    }
}

/** Applies [edit] to the stroke width of [node] on [onlyBeat], or on every build when it is `null`. */
private fun withConnectorWidth(node: NodeSpec, onlyBeat: Int?, anchorBeats: Set<Int>, edit: (Double) -> Double): NodeSpec {
    val editable = if (onlyBeat == null || onlyBeat == 0) withFirstStrokeInBase(node, "connector", { it.connector?.stroke }, anchorBeats) else node
    val edited = editBuilds(editable, onlyBeat, anchorBeats) { was, now ->
        val width = edit(was.connector?.stroke?.width ?: return@editBuilds null)
        JsonMergePatch.nestedPatch(listOf("connector", "stroke", "width"), JsonPrimitive(width))
            .takeIf { now.connector?.stroke?.let { it.width != width } == true }
    }
    return if (edited === editable) node else edited
}

/**
 * Sets the stroke colour of each connector in [at], in one undo step. Each connector keeps the width it
 * draws on each build. One without a stroke draws the default line, so it gets that line's width too.
 */
internal fun DocumentElementInspectorController.setConnectorStrokeColor(
    color: String,
    at: NodeEditTarget?,
    useActiveGesture: Boolean = false,
): Boolean {
    if (at == null || at.nodeIds.isEmpty()) return false
    return applyMutation("Edit connector stroke", useActiveGesture, at = at) { doc ->
        val slide = doc.slides.firstOrNull { it.id == at.slideId }
        at.nodeIds.fold(doc) { acc, id ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, at.slideId, id) { node ->
                if (node.connector == null) node else withConnectorStrokeColor(node, color, at, anchorBeats)
            }
        }
    }
}

private fun withConnectorStrokeColor(node: NodeSpec, color: String, at: NodeEditTarget, anchorBeats: Set<Int>): NodeSpec {
    val firstBeat = if (at.allBuilds) 0 else at.beat
    val editable = if (firstBeat == 0) withFirstStrokeInBase(node, "connector", { it.connector?.stroke }, anchorBeats) else node
    val colored = editEachBuild(editable, anchorBeats, firstBeat) { was, now, isFirst ->
        val drawn = was.connector?.effectiveStroke ?: return@editEachBuild null
        val current = now.connector ?: return@editEachBuild null
        val picks = at.allBuilds || isFirst
        // A later build takes the picked colour from the edited one, unless it sets its own. Its width stays.
        val want = if (picks) drawn.copy(color = color) else drawn.copy(color = current.effectiveStroke.color)
        val stored = current.stroke
        val unchanged = if (picks) stored == want else current.effectiveStroke == want
        if (unchanged) return@editEachBuild null
        val stroke = buildJsonObject {
            if (stored?.color != want.color) put("color", want.color)
            if (stored?.width != want.width) put("width", want.width)
        }
        JsonMergePatch.nestedPatch(listOf("connector", "stroke"), stroke)
    }
    if (colored === editable) return node
    if (!at.allBuilds) return colored
    // Every build has the colour now, so the later builds do not have to set it any more.
    return JsonMergePatch.applyToAllBeats(colored, JsonMergePatch.nestedPatch(listOf("connector", "stroke", "color"), JsonPrimitive(color)), anchorBeats)
}

/**
 * Sets the start or end head of each connector in [at], in one undo step. The other end keeps the head
 * it draws: a connector without `heads` draws the default of its style, and writing one end alone
 * would remove it. The later builds keep the other end they draw too.
 */
internal fun DocumentElementInspectorController.setConnectorHead(start: Boolean, style: HeadStyle, at: NodeEditTarget?): Boolean {
    if (at == null || at.nodeIds.isEmpty()) return false
    return applyMutation("Edit connector head", useActiveGesture = false, at = at) { doc ->
        val slide = doc.slides.firstOrNull { it.id == at.slideId }
        at.nodeIds.fold(doc) { acc, id ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, at.slideId, id) { node ->
                withConnectorHead(node, start, style, at, anchorBeats)
            }
        }
    }
}

private fun withConnectorHead(node: NodeSpec, start: Boolean, style: HeadStyle, at: NodeEditTarget, anchorBeats: Set<Int>): NodeSpec =
    editEachBuild(node, anchorBeats, firstBeat = if (at.allBuilds) 0 else at.beat) { was, current, isFirst ->
        val drawn = was.connector?.let(::connectorHeadsOf) ?: return@editEachBuild null
        val connector = current.connector ?: return@editEachBuild null
        val now = connectorHeadsOf(connector)
        // A later build takes the picked head from the edited one, unless it sets its own.
        val picked = if (at.allBuilds || isFirst) style else if (start) now.start else now.end
        val want = if (start) drawn.copy(start = picked) else drawn.copy(end = picked)
        if (now == want) return@editEachBuild null
        val stored = connector.heads
        val heads = buildJsonObject {
            if (stored?.start != want.start) put("start", want.start.name.lowercase())
            if (stored?.end != want.end) put("end", want.end.name.lowercase())
        }
        JsonMergePatch.nestedPatch(listOf("connector", "heads"), heads)
    }

/** The colour the lines draw with, and the width of those that store a stroke (a stroke needs a colour). */
@Composable
private fun ConnectorStroke(controller: DocumentElementInspectorController, connectors: List<EditTarget>) {
    val colors = connectors.map { it.resolved.connector?.effectiveStroke?.color }.distinct()
    InspectorColorRow(
        label = "Stroke",
        currentValue = colors.firstOrNull(),
        mixed = colors.size > 1,
        controller = controller,
        tagPrefix = "doc-connector-stroke",
        modified = false,
        onChanged = { color, inGesture ->
            if (color != null) {
                val at = controller.choiceTarget(color) { it.connector?.effectiveStroke?.color }
                controller.setConnectorStrokeColor(color, at, useActiveGesture = inGesture)
            }
        },
        onReset = null,
        allowClear = false,
    )
    val width = remember {
        GridProperty(
            label = "Width",
            tag = "ciacola-doc-connector-width",
            undoLabel = "Edit connector width",
            keyPath = listOf("connector", "stroke", "width"),
            labelWidth = 72.dp,
            step = 0.5,
            format = InspectorNumberFormat.Length,
            range = 0.0..1e3,
            read = { _, t -> t.resolved.connector?.stroke?.width },
            write = { v ->
                buildJsonObject {
                    put("connector", buildJsonObject { put("stroke", buildJsonObject { put("width", v.coerceAtLeast(0.0)) }) })
                }
            },
            // Only on the builds that have a stroke: a width alone, without a colour, is no stroke.
            apply = { c, label, values, inGesture, at -> c.setConnectorWidths(label, values, inGesture, at) },
            offsetNode = { node, delta, anchorBeats -> withConnectorWidth(node, onlyBeat = null, anchorBeats) { (0.0..1e3).offset(it, delta) } },
            reset = { c, label, ids -> c.resetStrokeWidths(label, "connector", ids) { it.connector?.stroke } },
        )
    }
    val stroked = connectors.filter { it.resolved.connector?.stroke != null }
    if (stroked.isNotEmpty()) GridPropertyField(controller, width, stroked)
}
