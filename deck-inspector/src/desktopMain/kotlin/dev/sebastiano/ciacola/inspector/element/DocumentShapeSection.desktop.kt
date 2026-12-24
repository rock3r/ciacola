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
    val beats = buildBeats(node)
    val wanted = beats.associateWith { beat -> JsonMergePatch.resolveNodeAtBeat(node, beat).shape?.withGeometry(target) }
    val geometryOnly = buildJsonObject { put("shape", buildJsonObject { put("geometry", target.key()) }) }
    var result = JsonMergePatch.applyToAllBeats(node, geometryOnly, anchorBeats)
    // Beats in order: a stroke written on one build reaches the later builds, which are checked next.
    for (beat in beats) {
        val want = wanted[beat] ?: continue
        val stroke = JsonMergePatch.resolveNodeAtBeat(result, beat).shape?.stroke
        if (stroke == want.stroke) continue
        val strokeEdit = buildJsonObject {
            put("shape", buildJsonObject { put("stroke", want.stroke?.let(::strokePatch) ?: JsonNull) })
        }
        result = JsonMergePatch.applyEditAtBeat(result, beat, strokeEdit, anchorBeats)
    }
    return result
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

/** Sets the stroke cap of every selected shape that draws a stroke. One undo step. */
internal fun DocumentElementInspectorController.setShapeStrokeCap(cap: String): Boolean {
    val present = DocumentElementArrangeOps.presentTargetIds(this).toSet()
    val ids = editTargets()
        .filter { (present.isEmpty() || it.id in present) && it.resolved.shape?.effectiveStroke != null }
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
    return applyMutation(label, useActiveGesture) { doc ->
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
    val beats = onlyBeat?.let(::listOf) ?: buildBeats(node)
    val shapes = beats.associateWith { beat -> JsonMergePatch.resolveNodeAtBeat(node, beat).shape }
    var result = node
    // Beats in order: a field written on one build reaches the later builds, which are checked next.
    for (beat in beats) {
        val shape = shapes[beat] ?: continue
        val want = shape.effectiveStroke?.let(edit)
        val current = JsonMergePatch.resolveNodeAtBeat(result, beat).shape?.stroke
        if (current == want) continue
        val change = when {
            want == null -> JsonNull
            current == null -> strokePatch(want)
            else -> changedStrokeFields(current, want)
        }
        if (beat == 0) result = withFirstStrokeInBase(result, "shape", { it.shape?.stroke }, anchorBeats)
        result = JsonMergePatch.applyEditAtBeat(result, beat, buildJsonObject { put("shape", buildJsonObject { put("stroke", change) }) }, anchorBeats)
    }
    return result
}

/**
 * [node] with the stroke of its first step in its base values, when only a change on that step sets it.
 * An edit of the first step goes to the base, and one stroke field without a colour there is no stroke.
 */
private fun withFirstStrokeInBase(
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
    return applyMutation("Edit stroke", useActiveGesture) { doc ->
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
    val beats = if (at.allBuilds) buildBeats(node) else listOf(at.beat)
    val wanted = beats.associateWith { beat ->
        JsonMergePatch.resolveNodeAtBeat(node, beat).shape?.let { it.effectiveStroke?.copy(color = color) ?: StrokeSpec(color, NEW_STROKE_WIDTH) }
    }
    // Beats in order: a colour written on one build reaches the later builds, which are checked next.
    val colored = beats.fold(node) { result, beat ->
        val want = wanted[beat] ?: return@fold result
        val current = JsonMergePatch.resolveNodeAtBeat(result, beat).shape?.stroke
        if (current == want) return@fold result
        val change = if (current == null) strokePatch(want) else changedStrokeFields(current, want)
        JsonMergePatch.applyEditAtBeat(result, beat, JsonMergePatch.nestedPatch(listOf("shape", "stroke"), change), anchorBeats)
    }
    if (!at.allBuilds) return colored
    // Every build has the colour now, so the later builds do not have to set it any more.
    return JsonMergePatch.applyToAllBeats(colored, JsonMergePatch.nestedPatch(listOf("shape", "stroke", "color"), JsonPrimitive(color)), anchorBeats)
}

/**
 * Resets the stroke width of the selected nodes to the default, in one undo step: on this build, or on
 * every build with **All builds**. The colour, cap and dash stay. [strokeOf] reads the stroke that
 * [payloadKey] stores. A build without a stroke is left alone, because a stroke needs a colour.
 */
internal fun DocumentElementInspectorController.resetStrokeWidths(
    label: String,
    payloadKey: String,
    strokeOf: (NodeSpec) -> StrokeSpec?,
): Boolean {
    val at = nodeEditTarget(targetsFor(null)) ?: return false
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
        return JsonMergePatch.applyEditAtBeat(editable, at.beat, noWidth, anchorBeats)
    }
    val editable = withFirstStrokeInBase(node, payloadKey, strokeOf, anchorBeats)
    // A stroke on every build: no build has to set a width any more.
    if (editable.eachBuildState().all { strokeOf(it) != null }) return JsonMergePatch.applyToAllBeats(editable, noWidth, anchorBeats)
    return editEachBuild(editable, anchorBeats) { _, now, _ -> noWidth.takeIf { strokeOf(now)?.let(::isDefault) == false } }
}

/**
 * Removes the stroke of each shape in [at], in one undo step. A later build that changes only the
 * width or the cap of that stroke loses it too: without a colour it is no stroke, and the store
 * refuses it. A later build with a colour of its own keeps its stroke.
 */
internal fun DocumentElementInspectorController.clearShapeStroke(
    label: String,
    at: NodeEditTarget?,
    useActiveGesture: Boolean = false,
): Boolean {
    if (at == null || at.nodeIds.isEmpty()) return false
    return applyMutation(label, useActiveGesture) { doc ->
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
        if (stroke == null || "color" in stroke) result else JsonMergePatch.applyEditAtBeat(result, beat, clear, anchorBeats)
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

/** The **Cap** row of a line's or a path's stroke: butt, round or square ends. */
@Composable
internal fun ShapeStrokeCapRow(controller: DocumentElementInspectorController, stroke: StrokeSpec) {
    InspectorLabeledRow("Cap") {
        InspectorChoiceControl(
            options = StrokeCaps,
            selected = shownCap(stroke),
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

/** Sets the head at the [start] or the end of a line or path. */
internal fun DocumentElementInspectorController.setShapeHead(start: Boolean, style: HeadStyle): Boolean {
    val key = if (start) "start" else "end"
    val patch = JsonMergePatch.nestedPatch(listOf("shape", "heads", key), JsonPrimitive(style.name.lowercase()))
    val at = choiceTarget(style) { node ->
        node.shape?.let { (if (start) it.heads?.start else it.heads?.end) ?: HeadStyle.None }
    }
    return applyPatchAtCurrentBeat("Edit line head", patch, at = at)
}

/**
 * The **Shape** section (#154): the geometry (rectangle, ellipse or line), a rectangle's corner
 * radius, and the heads of a line or path. A custom path's points are not editable in Studio, so a
 * banner says so instead of leaving nothing there.
 */
@Composable
internal fun DocumentShapeSection(controller: DocumentElementInspectorController, node: NodeSpec) {
    val shape = node.shape ?: return
    val geometry = shape.geometry
    InspectorSection(title = "Shape", testTag = "ciacola-doc-inspector-shape-section") {
        InspectorLabeledRow("Geometry") {
            InspectorChoiceControl(
                options = EditableGeometries,
                selected = geometry.takeIf { it in EditableGeometries },
                label = { it.label() },
                onSelect = { controller.setShapeGeometry(it) },
                modifier = Modifier.weight(1f).testTag("ciacola-doc-shape-geometry"),
                controlTag = "ciacola-doc-shape-geometry",
                tag = { "ciacola-doc-shape-geometry-${it.key()}" },
                textStyle = inspectorBodyStyle(),
                segmentedButtonStyle = rememberInspectorRowSegmentedStyle(),
            )
        }
        if (geometry is ShapeGeometry.Path) {
            InlineInformationBanner(
                text = "A custom path: its points aren't editable in Studio yet. Choosing a geometry above replaces it.",
                modifier = Modifier.fillMaxWidth().testTag("ciacola-doc-shape-path-notice"),
            )
        }
        if (geometry == ShapeGeometry.Rect) {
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
            GridPropertyField(controller, radius, controller.editTargets().filter { it.resolved.shape?.geometry == ShapeGeometry.Rect })
        }
        if (geometry == ShapeGeometry.Line || geometry is ShapeGeometry.Path) {
            for (start in listOf(true, false)) {
                val current = if (start) shape.heads?.start else shape.heads?.end
                InspectorLabeledRow(if (start) "Start" else "End") {
                    InspectorMenuComboBox(
                        labelContent = { Text((current ?: HeadStyle.None).label(), style = inspectorBodyStyle()) },
                        enabled = LocalInspectorEnabled.current,
                        modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight)
                            .testTag("ciacola-doc-shape-head-${if (start) "start" else "end"}"),
                        content = {
                            for (style in HeadStyle.entries) {
                                selectableItem(
                                    selected = (current ?: HeadStyle.None) == style,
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
