package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.HeadStyle
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.effectiveStroke
import dev.sebastiano.ciacola.document.withGeometry
import dev.sebastiano.ciacola.inspector.design.InspectorSegmented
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
    val patches = editTargets().filter { present.isEmpty() || it.id in present }.mapNotNull { target ->
        val shape = target.resolved.shape ?: return@mapNotNull null
        target.id to shapeGeometryPatch(shape, geometry)
    }.toMap()
    return applyPatchesToNodes("Edit geometry", patches)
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

/**
 * Sets the stroke cap of every selected shape. A shape with a stroke in its base and on this build
 * changes only its cap. Otherwise the patch also carries the drawn stroke's colour and width, so it
 * never creates a stroke without a colour. A line without a stroke gets the default line stroke
 * with the new cap. One undo step.
 */
internal fun DocumentElementInspectorController.setShapeStrokeCap(cap: String): Boolean {
    val present = DocumentElementArrangeOps.presentTargetIds(this).toSet()
    val patches = editTargets().filter { present.isEmpty() || it.id in present }.mapNotNull { target ->
        val shape = target.resolved.shape ?: return@mapNotNull null
        val drawn = shape.effectiveStroke ?: return@mapNotNull null
        val stroke = buildJsonObject {
            // A stroke patch must carry a colour wherever it creates the stroke: on this build, and
            // on the base when the stroke only comes from a build (an "All builds" edit reaches it).
            if (shape.stroke == null || target.base.shape?.stroke == null) {
                put("color", drawn.color)
                put("width", drawn.width)
            }
            put("cap", cap)
        }
        target.id to buildJsonObject { put("shape", buildJsonObject { put("stroke", stroke) }) }
    }.toMap()
    return applyPatchesToNodes("Edit stroke cap", patches)
}

/** The **Cap** row of a line's or a path's stroke: butt, round or square ends. */
@Composable
internal fun ShapeStrokeCapRow(controller: DocumentElementInspectorController, stroke: StrokeSpec) {
    InspectorLabeledRow("Cap") {
        InspectorSegmented(
            options = StrokeCaps,
            selected = stroke.cap?.lowercase()?.takeIf { it in StrokeCaps } ?: "round",
            label = { it.replaceFirstChar(Char::uppercaseChar) },
            testTag = { "ciacola-doc-shape-stroke-cap-$it" },
            onSelect = { controller.setShapeStrokeCap(it) },
            modifier = Modifier.weight(1f).testTag("ciacola-doc-shape-stroke-cap"),
            name = "Cap",
        )
    }
}

/** Sets the head at the [start] or the end of a line or path. */
internal fun DocumentElementInspectorController.setShapeHead(start: Boolean, style: HeadStyle): Boolean {
    val key = if (start) "start" else "end"
    return applyPatchAtCurrentBeat("Edit line head", JsonMergePatch.nestedPatch(listOf("shape", "heads", key), JsonPrimitive(style.name.lowercase())))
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
            InspectorSegmented(
                options = EditableGeometries,
                selected = geometry.takeIf { it in EditableGeometries },
                label = { it.label() },
                testTag = { "ciacola-doc-shape-geometry-${it.key()}" },
                onSelect = { controller.setShapeGeometry(it) },
                modifier = Modifier.weight(1f).testTag("ciacola-doc-shape-geometry"),
                name = "Geometry",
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
                    decimals = 0,
                    range = 0.0..1e6,
                    defaultValue = 0.0,
                    read = { _, t -> t.resolved.shape?.cornerRadius ?: 0.0 },
                    write = { v -> buildJsonObject { put("shape", buildJsonObject { put("cornerRadius", v.coerceAtLeast(0.0)) }) } },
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
