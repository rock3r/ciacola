package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.ui.rememberInspectorRowSegmentedStyle
import dev.sebastiano.ciacola.ui.InspectorChoiceControl
import dev.sebastiano.ciacola.ui.InspectorNumberFormat
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.HeadStyle
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.effectiveStroke
import dev.sebastiano.ciacola.document.withGeometry
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.jewel.ui.component.InlineInformationBanner
import org.jetbrains.jewel.ui.component.Text

/** The geometries Studio can set; a custom path is drawn in the deck file. */
private val EditableGeometries = listOf(ShapeGeometry.Rect, ShapeGeometry.Ellipse, ShapeGeometry.Line)

private fun ShapeGeometry.label(): String = when (this) {
    ShapeGeometry.Rect -> "Rectangle"
    ShapeGeometry.Ellipse -> "Ellipse"
    ShapeGeometry.Line -> "Line"
    is ShapeGeometry.Path -> "Path"
}

private fun ShapeGeometry.key(): String = when (this) {
    ShapeGeometry.Rect -> "rect"
    ShapeGeometry.Ellipse -> "ellipse"
    ShapeGeometry.Line -> "line"
    is ShapeGeometry.Path -> "path"
}

private fun HeadStyle.label(): String = when (this) {
    HeadStyle.None -> "None"
    HeadStyle.Open -> "Open"
    HeadStyle.Filled -> "Filled"
}

/** Whether this shape draws its fill: a line has no area. */
internal val ShapePayload.drawsFill: Boolean get() = geometry != ShapeGeometry.Line

/** Whether this shape has two ends, which show its heads and its stroke cap: a line or a path. */
internal val ShapePayload.hasEnds: Boolean get() = geometry == ShapeGeometry.Line || geometry is ShapeGeometry.Path

/** The selected shapes on this build that [supports] accepts: a row edits only the shapes it is for. */
internal fun DocumentElementInspectorController.shapeTargetIds(supports: (ShapePayload) -> Boolean): List<String> {
    val ids = targetsFor(null).toSet()
    return editTargets().filter { it.id in ids && it.resolved.shape?.let(supports) == true }.map { it.id }
}

/**
 * Sets the selection's geometry to a rectangle, an ellipse or a line (a custom path is set in the
 * deck file). [withGeometry] keeps every property, so a line without a stroke draws with the
 * default line stroke and switching back gives the shape as it was. One undo step.
 */
internal fun DocumentElementInspectorController.setShapeGeometry(geometry: ShapeGeometry): Boolean {
    if (geometry is ShapeGeometry.Path) return false
    // The nodes present on this build, as every other inspector edit targets.
    val present = DocumentElementArrangeOps.presentTargetIds(this).toSet()
    val targets = editTargets().filter { (present.isEmpty() || it.id in present) && it.resolved.shape != null }
    if (editAllBuilds && activeBeat > 0) {
        if (targets.isEmpty()) return false
        val slideId = activeSlide()?.id ?: return false
        return applyMutation("Edit geometry", useActiveGesture = false) { doc ->
            val slide = doc.slides.firstOrNull { it.id == slideId }
            targets.fold(doc) { acc, target ->
                val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, target.id) }.orEmpty()
                DocumentThemeResolver.updateNodeInSlide(acc, slideId, target.id) { node ->
                    if (node.shape == null) node else withGeometryOnAllBuilds(node, geometry, anchorBeats)
                }
            }
        }
    }
    val patches = targets.associate { target -> target.id to shapeGeometryPatch(checkNotNull(target.resolved.shape), geometry) }
    return applyPatchesToNodes("Edit geometry", patches)
}

/**
 * Sets [target] on every build of [node], and gives each build the stroke that
 * `withGeometry(target)` gives it there. Only the geometry goes to every build. A build that needs
 * the default line stroke to stay visible gets it on that build alone, so no build loses its own
 * stroke.
 */
internal fun withGeometryOnAllBuilds(node: NodeSpec, target: ShapeGeometry, anchorBeats: Set<Int>): NodeSpec {
    val edited = editEachBuild(node, anchorBeats) { was, now, _ ->
        val want = was.shape?.withGeometry(target) ?: return@editEachBuild null
        val shape = buildJsonObject {
            put("geometry", target.key())
            if (now.shape?.stroke != want.stroke) put("stroke", want.stroke?.let(::strokePatch) ?: JsonNull)
        }
        buildJsonObject { put("shape", shape) }
    }
    // Every build has the geometry now, so the later builds do not have to set it any more.
    return JsonMergePatch.applyToAllBeats(edited, buildJsonObject { put("shape", buildJsonObject { put("geometry", target.key()) }) }, anchorBeats)
}

/** The merge patch that turns [current] into `current.withGeometry(target)`. */
internal fun shapeGeometryPatch(current: ShapePayload, target: ShapeGeometry): JsonObject {
    val next = current.withGeometry(target)
    return buildJsonObject {
        put(
            "shape",
            buildJsonObject {
                put("geometry", target.key())
                if (next.stroke != current.stroke) {
                    put("stroke", next.stroke?.let(::strokePatch) ?: JsonNull)
                }
            },
        )
    }
}

/** Every field of [stroke], so the merge patch leaves none of the old stroke's fields behind. */
private fun strokePatch(stroke: StrokeSpec): JsonObject = buildJsonObject {
    put("color", stroke.color)
    put("width", stroke.width)
    put("dash", stroke.dash?.let { dash -> JsonArray(dash.map(::JsonPrimitive)) } ?: JsonNull)
    put("cap", stroke.cap?.let(::JsonPrimitive) ?: JsonNull)
    put("join", stroke.join?.let(::JsonPrimitive) ?: JsonNull)
}

/** The stroke caps, by their deck-file name. The renderer draws a missing cap as `round`. */
private val StrokeCaps = listOf("butt", "round", "square")

private fun shownCap(stroke: StrokeSpec): String = stroke.cap?.lowercase()?.takeIf { it in StrokeCaps } ?: "round"

/**
 * Sets the stroke cap of every selected line and path that draws a stroke. One undo step. The other
 * shapes have no Cap row, so a cap stored there could not be seen or changed back.
 */
internal fun DocumentElementInspectorController.setShapeStrokeCap(cap: String): Boolean {
    val present = DocumentElementArrangeOps.presentTargetIds(this).toSet()
    val ids = editTargets()
        .filter { (present.isEmpty() || it.id in present) && it.resolved.shape?.takeIf { shape -> shape.hasEnds }?.effectiveStroke != null }
        // With `This build`, a stroke that already shows this cap gets no change on the build.
        .filter { editAllBuilds || activeBeat == 0 || it.resolved.shape?.effectiveStroke?.let(::shownCap) != cap }
        .map { it.id }
    return editShapeStrokes("Edit stroke cap", ids.associateWith { { stroke: StrokeSpec -> stroke.copy(cap = cap) } })
}

/**
 * Changes the stroke each shape in [edits] draws with, by its id, in one undo step. Each edit maps
 * the stroke a build draws to the stroke it should draw.
 *
 * On this build, or on every build with **All builds**, Studio writes only the fields that change.
 * A build that draws an implicit stroke (a line without one) gets a full stroke on that build
 * alone, so a stroke patch never leaves a stroke without a colour and never overwrites the colour
 * or width that another build sets. [at] replaces the active slide, build and **All builds** choice.
 */
internal fun DocumentElementInspectorController.editShapeStrokes(
    label: String,
    edits: Map<String, (StrokeSpec) -> StrokeSpec>,
    useActiveGesture: Boolean = false,
    at: NodeEditTarget? = null,
): Boolean {
    if (edits.isEmpty()) return false
    val slideId = at?.slideId ?: activeSlide()?.id ?: return false
    val onlyBeat = if (at != null) at.beat.takeUnless { at.allBuilds } else activeBeat.takeUnless { editAllBuilds && it > 0 }
    return applyMutation(label, useActiveGesture, at = at) { doc ->
        val slide = doc.slides.firstOrNull { it.id == slideId }
        edits.entries.fold(doc) { acc, (id, edit) ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, slideId, id) { node ->
                if (node.shape == null) node else withStrokeEdit(node, onlyBeat, edit, anchorBeats)
            }
        }
    }
}

/**
 * Applies [edit] to the stroke [node] draws on [onlyBeat], or on every build when it is `null`.
 * A build that draws no stroke keeps none, even when it would inherit a stroke that this edit
 * writes on an earlier build.
 */
internal fun withStrokeEdit(
    node: NodeSpec,
    onlyBeat: Int?,
    edit: (StrokeSpec) -> StrokeSpec,
    anchorBeats: Set<Int>,
): NodeSpec {
    val editable = if (onlyBeat == null || onlyBeat == 0) withFirstStrokeInBase(node, "shape", { it.shape?.stroke }, anchorBeats) else node
    val edited = editBuilds(editable, onlyBeat, anchorBeats) { was, now ->
        val want = (was.shape ?: return@editBuilds null).effectiveStroke?.let(edit)
        val current = now.shape?.stroke
        if (current == want) return@editBuilds null
        val change = when {
            want == null -> JsonNull
            current == null -> strokePatch(want)
            else -> changedStrokeFields(current, want)
        }
        JsonMergePatch.nestedPatch(listOf("shape", "stroke"), change)
    }
    return if (edited === editable) node else edited
}

/**
 * [node] with the stroke of its first step in its base values, when only a change on that step sets it.
 * An edit of the first step goes to the base, and one stroke field without a colour there is no stroke.
 */
internal fun withFirstStrokeInBase(
    node: NodeSpec,
    payloadKey: String,
    strokeOf: (NodeSpec) -> StrokeSpec?,
    anchorBeats: Set<Int>,
): NodeSpec {
    if (strokeOf(node) != null) return node
    val first = strokeOf(JsonMergePatch.resolveNodeAtBeat(node, 0)) ?: return node
    return JsonMergePatch.applyEditAtBeat(node, 0, JsonMergePatch.nestedPatch(listOf(payloadKey, "stroke"), strokePatch(first)), anchorBeats)
}

/** The width of the stroke a shape without one gets when its stroke colour is picked. */
private const val NEW_STROKE_WIDTH = 2.0

/**
 * Sets the stroke colour of each shape in [at], in one undo step. Each shape keeps the width it has on
 * each build; a build without a stroke gets one.
 */
internal fun DocumentElementInspectorController.setShapeStrokeColor(
    color: String,
    at: NodeEditTarget?,
    useActiveGesture: Boolean = false,
): Boolean {
    if (at == null || at.nodeIds.isEmpty()) return false
    return applyMutation("Edit stroke", useActiveGesture, at = at) { doc ->
        val slide = doc.slides.firstOrNull { it.id == at.slideId }
        at.nodeIds.fold(doc) { acc, id ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, at.slideId, id) { node ->
                if (node.shape == null) node else withStrokeColor(node, color, at, anchorBeats)
            }
        }
    }
}

private fun withStrokeColor(node: NodeSpec, color: String, at: NodeEditTarget, anchorBeats: Set<Int>): NodeSpec {
    val colored = editBuilds(node, at.beat.takeUnless { at.allBuilds }, anchorBeats) { was, now ->
        val shape = was.shape ?: return@editBuilds null
        val want = shape.effectiveStroke?.copy(color = color) ?: StrokeSpec(color, NEW_STROKE_WIDTH)
        val current = now.shape?.stroke
        if (current == want) return@editBuilds null
        val change = if (current == null) strokePatch(want) else changedStrokeFields(current, want)
        JsonMergePatch.nestedPatch(listOf("shape", "stroke"), change)
    }
    if (!at.allBuilds) return colored
    // Every build has the colour now, so the later builds do not have to set it any more.
    return JsonMergePatch.applyToAllBeats(colored, JsonMergePatch.nestedPatch(listOf("shape", "stroke", "color"), JsonPrimitive(color)), anchorBeats)
}

/**
 * Resets the stroke width of the nodes [nodeIds] to the default, in one undo step: on this build, or on
 * every build with **All builds**. The colour, cap and dash stay. [strokeOf] reads the stroke that
 * [payloadKey] stores. A build without a stroke is left alone, because a stroke needs a colour.
 */
internal fun DocumentElementInspectorController.resetStrokeWidths(
    label: String,
    payloadKey: String,
    nodeIds: List<String> = targetsFor(null),
    strokeOf: (NodeSpec) -> StrokeSpec?,
): Boolean {
    val at = nodeEditTarget(nodeIds) ?: return false
    if (at.nodeIds.isEmpty()) return false
    return applyMutation(label, useActiveGesture = false) { doc ->
        val slide = doc.slides.firstOrNull { it.id == at.slideId }
        at.nodeIds.fold(doc) { acc, id ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, at.slideId, id) { node ->
                withDefaultStrokeWidth(node, payloadKey, strokeOf, at, anchorBeats)
            }
        }
    }
}

private fun withDefaultStrokeWidth(
    node: NodeSpec,
    payloadKey: String,
    strokeOf: (NodeSpec) -> StrokeSpec?,
    at: NodeEditTarget,
    anchorBeats: Set<Int>,
): NodeSpec {
    val widthPath = listOf(payloadKey, "stroke", "width")
    val noWidth = JsonMergePatch.nestedPatch(widthPath, JsonNull)
    fun isDefault(stroke: StrokeSpec) = stroke.width == StrokeSpec(stroke.color).width
    if (!at.allBuilds) {
        val stroke = strokeOf(JsonMergePatch.resolveNodeAtBeat(node, at.beat)) ?: return node
        if (isDefault(stroke) && !isKeyPatchedAtBeat(node, at.beat, widthPath)) return node
        val editable = if (at.beat == 0) withFirstStrokeInBase(node, payloadKey, strokeOf, anchorBeats) else node
        return resetOnBuild(editable, at.beat, widthPath, anchorBeats)
    }
    val editable = withFirstStrokeInBase(node, payloadKey, strokeOf, anchorBeats)
    // A stroke on every build: no build has to set a width any more.
    if (editable.eachBuildState().all { strokeOf(it) != null }) return JsonMergePatch.applyToAllBeats(editable, noWidth, anchorBeats)
    return editEachBuild(editable, anchorBeats) { _, now, _ -> noWidth.takeIf { strokeOf(now)?.let(::isDefault) == false } }
}

/**
 * Removes the stroke of each shape in [at], in one undo step. A later build that changes only the
 * width or the cap of that stroke loses it too: without a colour it is no stroke, and the store
 * refuses it. A later build with a colour of its own keeps its stroke as it was, also the width and the
 * dash that it took from the removed one.
 */
internal fun DocumentElementInspectorController.clearShapeStroke(
    label: String,
    at: NodeEditTarget?,
    useActiveGesture: Boolean = false,
): Boolean {
    if (at == null || at.nodeIds.isEmpty()) return false
    return applyMutation(label, useActiveGesture, at = at) { doc ->
        val slide = doc.slides.firstOrNull { it.id == at.slideId }
        at.nodeIds.fold(doc) { acc, id ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, at.slideId, id) { node ->
                if (node.shape == null) node else withoutStroke(node, at, anchorBeats)
            }
        }
    }
}

private fun withoutStroke(node: NodeSpec, at: NodeEditTarget, anchorBeats: Set<Int>): NodeSpec {
    val clear = JsonMergePatch.nestedPatch(listOf("shape", "stroke"), JsonNull)
    if (at.allBuilds) return JsonMergePatch.applyToAllBeats(node, clear, anchorBeats)
    val cleared = JsonMergePatch.applyEditAtBeat(node, at.beat, clear, anchorBeats)
    return buildBeats(node).filter { it > at.beat }.fold(cleared) { result, beat ->
        // Read as JSON: a stroke without a colour does not decode.
        val shape = JsonMergePatch.resolveNodeJsonAtBeat(result, beat)["shape"] as? JsonObject
        val stroke = shape?.get("stroke") as? JsonObject
        if (stroke == null) return@fold result
        if ("color" !in stroke) return@fold JsonMergePatch.applyEditAtBeat(result, beat, clear, anchorBeats)
        val was = JsonMergePatch.resolveNodeAtBeat(node, beat).shape?.stroke
        val now = JsonMergePatch.resolveNodeAtBeat(result, beat).shape?.stroke
        if (was == null || now == null || now == was) return@fold result
        JsonMergePatch.applyEditAtBeat(result, beat, JsonMergePatch.nestedPatch(listOf("shape", "stroke"), changedStrokeFields(now, was)), anchorBeats)
    }
}

/** The base (beat 0) and every beat on which a build changes [node]. */
internal fun buildBeats(node: NodeSpec): List<Int> =
    (listOf(0) + node.builds.filterIsInstance<Build.Change>().map { it.beat }).distinct().sorted()

/** A stroke merge patch with only the fields that differ between [current] and [want]. */
private fun changedStrokeFields(current: StrokeSpec, want: StrokeSpec): JsonObject = buildJsonObject {
    val full = strokePatch(want)
    if (want.color != current.color) put("color", full.getValue("color"))
    if (want.width != current.width) put("width", full.getValue("width"))
    if (want.dash != current.dash) put("dash", full.getValue("dash"))
    if (want.cap != current.cap) put("cap", full.getValue("cap"))
    if (want.join != current.join) put("join", full.getValue("join"))
}

/** The **Cap** row for the [strokes] of the selected lines and paths: butt, round or square ends. */
@Composable
internal fun ShapeStrokeCapRow(controller: DocumentElementInspectorController, strokes: List<StrokeSpec>) {
    InspectorLabeledRow("Cap") {
        InspectorChoiceControl(
            options = StrokeCaps,
            // No cap is selected when the strokes have different ones.
            selected = strokes.map(::shownCap).distinct().singleOrNull(),
            placeholder = MIXED_VALUE_PLACEHOLDER,
            label = { it.replaceFirstChar(Char::uppercaseChar) },
            onSelect = { controller.setShapeStrokeCap(it) },
            modifier = Modifier.weight(1f).testTag("ciacola-doc-shape-stroke-cap"),
            controlTag = "ciacola-doc-shape-stroke-cap",
            tag = { "ciacola-doc-shape-stroke-cap-$it" },
            textStyle = inspectorBodyStyle(),
            segmentedButtonStyle = rememberInspectorRowSegmentedStyle(),
        )
    }
}

/**
 * Sets the head at the [start] or the end of every selected line and path. Another shape draws no
 * heads: one stored there would show only later, when the shape becomes a line.
 */
internal fun DocumentElementInspectorController.setShapeHead(start: Boolean, style: HeadStyle): Boolean {
    val key = if (start) "start" else "end"
    val patch = JsonMergePatch.nestedPatch(listOf("shape", "heads", key), JsonPrimitive(style.name.lowercase()))
    val at = choiceTarget(style, shapeTargetIds { it.hasEnds }) { node ->
        node.shape?.let { (if (start) it.heads?.start else it.heads?.end) ?: HeadStyle.None }
    }
    return applyPatchAtCurrentBeat("Edit line head", patch, at = at)
}

/**
 * The **Shape** section (#154): the geometry (rectangle, ellipse or line), a rectangle's corner
 * radius, and the heads of a line or path. A custom path's points are not editable in Studio, so a
 * banner says so instead of leaving nothing there. A row shows when any shape in [targets] has its
 * property, and it shows and edits only those shapes.
 */
@Composable
internal fun DocumentShapeSection(controller: DocumentElementInspectorController, node: NodeSpec, targets: List<EditTarget>) {
    if (node.shape == null) return
    val shapes = targets.mapNotNull { it.resolved.shape }
    val geometries = shapes.map { it.geometry }.distinct()
    InspectorSection(title = "Shape", testTag = "ciacola-doc-inspector-shape-section") {
        InspectorLabeledRow("Geometry") {
            InspectorChoiceControl(
                options = EditableGeometries,
                selected = geometries.singleOrNull()?.takeIf { it in EditableGeometries },
                placeholder = if (geometries.size > 1) MIXED_VALUE_PLACEHOLDER else "Default",
                label = { it.label() },
                onSelect = { controller.setShapeGeometry(it) },
                modifier = Modifier.weight(1f).testTag("ciacola-doc-shape-geometry"),
                controlTag = "ciacola-doc-shape-geometry",
                tag = { "ciacola-doc-shape-geometry-${it.key()}" },
                textStyle = inspectorBodyStyle(),
                segmentedButtonStyle = rememberInspectorRowSegmentedStyle(),
            )
        }
        if (geometries.any { it is ShapeGeometry.Path }) {
            InlineInformationBanner(
                text = "A custom path: its points aren't editable in Studio yet. Choosing a geometry above replaces it.",
                modifier = Modifier.fillMaxWidth().testTag("ciacola-doc-shape-path-notice"),
            )
        }
        val rectangles = targets.filter { it.resolved.shape?.geometry == ShapeGeometry.Rect }
        if (rectangles.isNotEmpty()) {
            val radius = remember {
                GridProperty(
                    label = "Radius",
                    tag = "ciacola-doc-shape-corner-radius",
                    undoLabel = "Edit corner radius",
                    keyPath = listOf("shape", "cornerRadius"),
                    labelWidth = 72.dp,
                    format = InspectorNumberFormat.Length,
                    range = 0.0..1e6,
                    defaultValue = 0.0,
                    read = { _, t -> t.resolved.shape?.cornerRadius ?: 0.0 },
                    write = { v -> buildJsonObject { put("shape", buildJsonObject { put("cornerRadius", roundToLength(v.coerceAtLeast(0.0))) }) } },
                )
            }
            // The other shapes keep their radius: they can become rectangles again.
            GridPropertyField(controller, radius, rectangles)
        }
        val withEnds = shapes.filter { it.hasEnds }
        if (withEnds.isNotEmpty()) {
            for (start in listOf(true, false)) {
                // `null` when the shapes have different heads.
                val current = withEnds.map { (if (start) it.heads?.start else it.heads?.end) ?: HeadStyle.None }.distinct().singleOrNull()
                InspectorLabeledRow(if (start) "Start" else "End") {
                    InspectorMenuComboBox(
                        labelContent = { Text(current?.label() ?: MIXED_VALUE_PLACEHOLDER, style = inspectorBodyStyle()) },
                        enabled = LocalInspectorEnabled.current,
                        modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight)
                            .testTag("ciacola-doc-shape-head-${if (start) "start" else "end"}"),
                        content = {
                            for (style in HeadStyle.entries) {
                                selectableItem(
                                    selected = current == style,
                                    onClick = { controller.setShapeHead(start, style) },
                                ) { Text(style.label(), style = inspectorBodyStyle()) }
                            }
                        },
                    )
                }
            }
        }
    }
}
