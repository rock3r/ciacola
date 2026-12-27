package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.InspectorRowDefaults
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.ModifiedDot
import dev.sebastiano.ciacola.ui.InspectorNumberFormat
import dev.sebastiano.ciacola.ui.inspectorAccent
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import kotlin.math.roundToInt
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.LoupeBitmapSampling
import dev.sebastiano.ciacola.document.LoupeCallout
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.LoupeShapes
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.inspector.design.humanizeTokenKey
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text

/** Writes `loupe.<field>` at the active beat (`null` clears it: for zoom and size, back to lift). */
internal fun DocumentElementInspectorController.setLoupeField(
    field: String,
    value: JsonElement?,
    useActiveGesture: Boolean = false,
    target: NodeEditTarget? = null,
): Boolean = applyPatchAtCurrentBeat(
    label = "Edit loupe ${InspectorDisplayNames.fieldWords(field)}",
    patch = JsonMergePatch.nestedPatch(listOf("loupe", field), value ?: JsonNull),
    useActiveGesture = useActiveGesture,
    at = target,
)

internal fun DocumentElementInspectorController.resetLoupeField(field: String, nodeIds: List<String>? = null): Boolean =
    resetPropertyAtCurrentBeat("Reset loupe ${InspectorDisplayNames.fieldWords(field)}", listOf("loupe", field), nodeIds = nodeIds)

/**
 * The anchor the lens is drawn at, in slide units: the explicit anchor, else the target's centre
 * (where `DocumentLoupeStage` places it), else the slide centre when the target has no known bounds.
 * Editing one axis keeps the other at this value, so the lens does not jump on the untouched axis.
 */
internal fun DocumentElementInspectorController.displayedLoupeAnchor(loupe: LoupePayload): Pair<Double, Double> {
    val at = loupe.anchor ?: loupeTargetCentre(loupe)
    return at.x to at.y
}

/**
 * The centre of what [loupe] magnifies, else the slide centre: where a lens without an anchor draws. The
 * target counts where it draws, through its own scale, rotation and offset and those of its containers.
 */
private fun DocumentElementInspectorController.loupeTargetCentre(loupe: LoupePayload): Vec2 {
    val centre = DocumentElementArrangeOps.nodeDrawnStageBounds(this, loupe.target)?.center
    val stage = store.document.stage
    return Vec2(
        x = centre?.x?.toDouble() ?: (stage.width.toDouble() / 2),
        y = centre?.y?.toDouble() ?: (stage.height.toDouble() / 2),
    )
}

/** [loupeTargetCentre] of each loupe in [nodeIds], by its id, as the stage shows them now. */
internal fun DocumentElementInspectorController.loupeTargetCentres(nodeIds: List<String>): Map<String, Vec2> {
    val slide = activeSlide() ?: return emptyMap()
    return nodeIds.mapNotNull { id ->
        val node = DocumentThemeResolver.findNode(slide.nodes, id) ?: return@mapNotNull null
        JsonMergePatch.resolveNodeAtBeat(node, activeBeat).loupe?.let { id to loupeTargetCentre(it) }
    }.toMap()
}

/**
 * Sets one axis of the anchor of each loupe in [target], in one undo step: X when [horizontal], else Y.
 * The other axis stays where each loupe has it, on each build. A lens without an anchor takes it from
 * [centres], the place where that lens draws, because an anchor needs both axes.
 */
internal fun DocumentElementInspectorController.setLoupeAnchorAxis(
    horizontal: Boolean,
    value: Double,
    useActiveGesture: Boolean = false,
    target: NodeEditTarget? = nodeEditTarget(targetsFor(null)),
    centres: Map<String, Vec2> = loupeTargetCentres(target?.nodeIds.orEmpty()),
): Boolean {
    if (target == null || target.nodeIds.isEmpty()) return false
    return applyMutation("Edit loupe ${InspectorDisplayNames.fieldWords("anchor")}", useActiveGesture, at = target) { doc ->
        val slide = doc.slides.firstOrNull { it.id == target.slideId }
        target.nodeIds.fold(doc) { acc, id ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, target.slideId, id) { node ->
                withLoupeAnchor(node, target.beat.takeUnless { target.allBuilds }, anchorBeats) { own ->
                    (own ?: centres[id])?.let { if (horizontal) it.copy(x = value) else it.copy(y = value) }
                }
            }
        }
    }
}

/**
 * Moves the anchor of the loupe in [target] from [from], where the lens draws on the edited step, to
 * [to]. On all builds each step keeps its own anchor, moved by the same distance, and a step without
 * one keeps following its target. Only the edited step always gets an anchor: the author drags it.
 */
internal fun DocumentElementInspectorController.moveLoupeAnchor(
    from: Vec2,
    to: Vec2,
    useActiveGesture: Boolean = false,
    target: NodeEditTarget? = nodeEditTarget(targetsFor(null)),
): Boolean {
    if (target == null || target.nodeIds.isEmpty()) return false
    return applyMutation(MOVE_LOUPE_ANCHOR_LABEL, useActiveGesture, at = target) { doc ->
        val slide = doc.slides.firstOrNull { it.id == target.slideId }
        target.nodeIds.fold(doc) { acc, id ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, target.slideId, id) { node ->
                if (target.allBuilds) {
                    withMovedLoupeAnchors(node, target.beat, anchorBeats, from, to)
                } else {
                    withLoupeAnchor(node, target.beat, anchorBeats) { to }
                }
            }
        }
    }
}

private const val MOVE_LOUPE_ANCHOR_LABEL = "Move loupe anchor"

/** Moves the anchor of the loupe [node] on every build: see [moveLoupeAnchor]. [beat] is the edited step. */
private fun withMovedLoupeAnchors(node: NodeSpec, beat: Int, anchorBeats: Set<Int>, from: Vec2, to: Vec2): NodeSpec {
    if (node.loupe == null) return node
    val anchors = node.eachBuildState().map { it.loupe?.anchor }
    // The edited step shows the last change up to it, or the first step.
    val edited = node.builds.count { it is Build.Change && it.beat in 1..beat }
    val wanted = anchors.mapIndexed { i, own ->
        when {
            i == edited -> to
            own == null -> null
            // Exactly [to], so steps with one anchor still have one after the move.
            own == anchors[edited] -> to
            else -> Vec2(own.x + (to.x - from.x), own.y + (to.y - from.y))
        }
    }
    fun patch(anchor: Vec2?) = JsonMergePatch.nestedPatch(listOf("loupe", "anchor"), anchor?.let(::anchorJson) ?: JsonNull)
    // The same anchor on every build: no build has to set it any more.
    wanted.distinct().singleOrNull()?.let { return JsonMergePatch.applyToAllBeats(node, patch(it), anchorBeats) }
    val next = wanted.iterator()
    return editEachBuild(node, anchorBeats) { _, now, _ ->
        val anchor = next.next()
        if (anchor == now.loupe?.anchor) null else patch(anchor)
    }
}

private fun anchorJson(anchor: Vec2) = buildJsonObject {
    put("x", anchor.x)
    put("y", anchor.y)
}

/** Applies [edit] to the anchor of the loupe [node] on [onlyBeat], or on every build when it is `null`. */
private fun withLoupeAnchor(node: NodeSpec, onlyBeat: Int?, anchorBeats: Set<Int>, edit: (Vec2?) -> Vec2?): NodeSpec {
    if (node.loupe == null) return node
    fun patch(anchor: Vec2) = JsonMergePatch.nestedPatch(listOf("loupe", "anchor"), anchorJson(anchor))
    fun change(was: NodeSpec, now: NodeSpec) = edit(was.loupe?.anchor)?.takeIf { it != now.loupe?.anchor }?.let(::patch)
    if (onlyBeat != null) {
        val shown = JsonMergePatch.resolveNodeAtBeat(node, onlyBeat)
        return change(shown, shown)?.let { JsonMergePatch.applyEditAtBeat(node, onlyBeat, it, anchorBeats) } ?: node
    }
    val wanted = node.eachBuildState().map { edit(it.loupe?.anchor) }
    // The same anchor on every build: no build has to set it any more.
    wanted.distinct().singleOrNull()?.takeIf { wanted.size > 1 }?.let {
        return JsonMergePatch.applyToAllBeats(node, patch(it), anchorBeats)
    }
    return editEachBuild(node, anchorBeats) { was, now, _ -> change(was, now) }
}

/** Whether [field] is overridden by the author rather than following lift (zoom / size only). */
internal fun LoupePayload.overridesLift(field: String): Boolean = isGlass && lift != null && when (field) {
    "zoom" -> zoom != null
    "size" -> size != null
    else -> false
}

/**
 * The `loupe` inspector: mode, and for glass the lens shape, size, lift (with its zoom and size
 * curves), optics, anchor and bitmap sampling. Every edit follows the active beat like the other
 * sections, so a beat > 0 writes a `change` build.
 *
 * With several loupes selected, a row shows and edits the ones that use it on this build: a glass
 * setting leaves callouts alone. A value those loupes do not share shows as mixed.
 */
@Composable
internal fun DocumentLoupeSection(controller: DocumentElementInspectorController, node: NodeSpec, targets: List<EditTarget>) {
    if (node.loupe == null) return
    val all = targets.mapNotNull { target -> target.resolved.loupe?.let { SelectedLoupe(target, it) } }
    val (glass, callouts) = all.partition { it.loupe.isGlass }
    val rounded = glass.filter { it.loupe.shape == LoupeShapes.ROUNDED_RECT }
    val beat = controller.activeBeat
    fun modified(field: String, loupes: List<SelectedLoupe>): Boolean = loupes.any { (target) ->
        if (beat > 0) isKeyPatchedAtBeat(target.base, beat, listOf("loupe", field)) else target.base.loupe?.let { field in loupeFieldsSet(it) } == true
    }

    /** One number of [loupes]. Nothing when none of the selected loupes uses it. */
    @Composable
    fun number(
        field: String,
        label: String,
        loupes: List<SelectedLoupe>,
        range: ClosedFloatingPointRange<Float>,
        step: Float,
        format: InspectorNumberFormat = InspectorNumberFormat.forStep(step.toDouble()),
        key: String = field,
        onSet: (Double, Boolean, NodeEditTarget?) -> Unit = { v, inTx, at -> controller.setLoupeField(field, JsonPrimitive(v), inTx, at) },
        isSet: (LoupePayload) -> Boolean = { true },
        read: (LoupePayload) -> Double,
    ) {
        if (loupes.isEmpty()) return
        val ids = loupes.map { it.target.id }
        val values = loupes.map { read(it.loupe) }
        val anySet = loupes.any { isSet(it.loupe) }
        // The field writes to these loupes, on this build, not to whatever is selected when a typed edit is saved.
        val at = controller.nodeEditTarget(ids)
        DocumentNumberControl(
            label = label,
            value = values.first(),
            mixed = !anySet || loupes.map { isSet(it.loupe) to read(it.loupe) }.distinct().size > 1,
            placeholder = if (anySet) MIXED_VALUE_PLACEHOLDER else "Not set",
            range = range.start.toDouble()..range.endInclusive.toDouble(),
            format = format,
            step = step.toDouble(),
            tagPrefix = "loupe-$field",
            controller = controller,
            onChanged = { v, inTx -> onSet(v, inTx, at) },
            onReset = { controller.resetLoupeField(key, ids) },
            editTarget = at,
            modified = modified(key, loupes),
        )
    }

    @Composable
    fun choice(label: String, field: String, choices: List<String>, loupes: List<SelectedLoupe>, shown: (LoupePayload) -> String) {
        if (loupes.isNotEmpty()) LoupeChoiceRow(label, field, choices, loupes, modified(field, loupes), controller, shown)
    }

    InspectorSection(title = "Loupe", testTag = "ciacola-doc-loupe-section") {
        choice("Mode", "mode", LoupeModes.ALL.toList(), all) { it.mode ?: LoupeModes.CALLOUT }
        choice("Shape", "shape", LoupeShapes.ALL.toList(), glass) { it.shape ?: LoupeShapes.CIRCLE }
        number("cornerRadius", "Corners", rounded, 0f..200f, 1f, InspectorNumberFormat.Length) { it.cornerRadius ?: LoupeGlass.DEFAULT_CORNER_RADIUS }
        number("aspectRatio", "Aspect", rounded, 0.25f..4f, 0.05f) { it.aspectRatio ?: 1.6 }

        // Without a lift the lens has a zoom of its own, so no lift is shown. The first step starts from that zoom.
        number("lift", "Lift", glass, 0f..1f, 0.01f, isSet = { it.lift != null }) { it.lift ?: LoupeGlass.liftForZoom(it.resolvedZoom, it.resolvedMaxZoom) }
        number("maxZoom", "Max zoom", glass, 1f..16f, 0.5f, InspectorNumberFormat.plain(2)) { it.resolvedMaxZoom }
        // One curve, so only when the loupes share all that it draws.
        glass.map { it.loupe }.distinctBy(::liftPreviewValues).singleOrNull()?.let { LoupeLiftPreview(it) }
        number("zoom", "Zoom", all, 0.25f..16f, 0.05f) { it.resolvedZoom }
        FollowLiftRow(glass, "zoom", "Zoom", controller)
        number("diameter", "Diameter", callouts, 40f..1200f, 1f, InspectorNumberFormat.Length) { it.diameter ?: LoupeCallout.DEFAULT_DIAMETER }
        number("baseSize", "Base size", glass, 40f..1200f, 1f, InspectorNumberFormat.Length) { it.baseSize ?: LoupeGlass.DEFAULT_SIZE }
        number("size", "Size", glass, 40f..1200f, 1f, InspectorNumberFormat.Length) { it.resolvedSize }
        FollowLiftRow(glass, "size", "Size", controller)

        number("thickness", "Thickness", glass, 0f..1f, 0.01f) { it.thickness ?: 1.0 }
        number("ior", "IOR", glass, 1f..2.5f, 0.01f) { it.ior ?: 1.5 }
        number("dispersion", "Dispersion", glass, 0f..12f, 0.1f) { it.dispersion ?: 2.5 }

        val stageWidth = controller.store.document.stage.width.toDouble().coerceAtLeast(1.0)
        val stageHeight = controller.store.document.stage.height.toDouble().coerceAtLeast(1.0)
        // Read now: a typed edit can be saved after the stage has moved to another build or slide.
        val centres = controller.loupeTargetCentres(glass.map { it.target.id })
        number("anchorX", "Anchor X", glass, 0f..stageWidth.toFloat(), 1f, InspectorNumberFormat.Length, key = "anchor", onSet = { v, inTx, at ->
            controller.setLoupeAnchorAxis(horizontal = true, v, inTx, at, centres)
        }) { controller.displayedLoupeAnchor(it).first }
        number("anchorY", "Anchor Y", glass, 0f..stageHeight.toFloat(), 1f, InspectorNumberFormat.Length, key = "anchor", onSet = { v, inTx, at ->
            controller.setLoupeAnchorAxis(horizontal = false, v, inTx, at, centres)
        }) { controller.displayedLoupeAnchor(it).second }
        val anchored = glass.filter { it.loupe.anchor != null }.map { it.target.id }
        if (anchored.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().height(InspectorTokens.RowHeight), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    enabled = LocalInspectorEnabled.current,
                    onClick = { controller.setLoupeField("anchor", null, target = controller.nodeEditTarget(anchored)) },
                    modifier = Modifier.testTag("ciacola-loupe-anchor-target"),
                ) { Text("Centre on target", style = inspectorBodyStyle()) }
            }
        }
        choice("Bitmaps", "bitmapSampling", LoupeBitmapSampling.ALL.toList(), glass) { it.bitmapSampling ?: LoupeBitmapSampling.SMOOTH }
    }
}

/** A selected loupe and its settings on the active build. */
private data class SelectedLoupe(val target: EditTarget, val loupe: LoupePayload)

/** What [LoupeLiftPreview] draws of a loupe. */
private fun liftPreviewValues(loupe: LoupePayload): List<Any?> = listOf(
    loupe.lift,
    loupe.resolvedMaxZoom,
    loupe.baseSize ?: LoupeGlass.DEFAULT_SIZE,
    loupe.overridesLift("zoom"),
    loupe.overridesLift("size"),
)

private fun loupeFieldsSet(loupe: LoupePayload): Set<String> = buildSet {
    if (loupe.mode != null) add("mode")
    if (loupe.zoom != null) add("zoom")
    if (loupe.diameter != null) add("diameter")
    if (loupe.shape != null) add("shape")
    if (loupe.cornerRadius != null) add("cornerRadius")
    if (loupe.aspectRatio != null) add("aspectRatio")
    if (loupe.size != null) add("size")
    if (loupe.baseSize != null) add("baseSize")
    if (loupe.lift != null) add("lift")
    if (loupe.maxZoom != null) add("maxZoom")
    if (loupe.anchor != null) add("anchor")
    if (loupe.thickness != null) add("thickness")
    if (loupe.ior != null) add("ior")
    if (loupe.dispersion != null) add("dispersion")
    if (loupe.bitmapSampling != null) add("bitmapSampling")
}

/** One choice of [loupes]. [shown] reads it, with the default of a value the deck leaves out. */
@Composable
private fun LoupeChoiceRow(
    label: String,
    field: String,
    choices: List<String>,
    loupes: List<SelectedLoupe>,
    modified: Boolean,
    controller: DocumentElementInspectorController,
    shown: (LoupePayload) -> String,
) {
    val ids = loupes.map { it.target.id }
    val current = loupes.map { shown(it.loupe) }.distinct().singleOrNull()
    InspectorLabeledRow(label, modified = modified, dotTag = "ciacola-loupe-$field", onReset = { controller.resetLoupeField(field, ids) }) {
        InspectorMenuComboBox(
            labelContent = { Text(current?.let(::humanizeTokenKey) ?: MIXED_VALUE_PLACEHOLDER, style = inspectorBodyStyle()) },
            enabled = LocalInspectorEnabled.current,
            modifier = Modifier.weight(1f).height(InspectorTokens.RowHeight).testTag("ciacola-loupe-$field"),
            content = {
                for (choice in choices) {
                    selectableItem(
                        selected = current == choice,
                        onClick = { controller.setLoupeField(field, JsonPrimitive(choice), target = controller.choiceTarget(choice, ids) { it.loupe?.let(shown) }) },
                    ) { Text(humanizeTokenKey(choice), style = inspectorBodyStyle()) }
                }
            },
        )
    }
}

/** Says when [field] of any of [loupes] is pinned instead of following lift, with a one-click hand-back. */
@Composable
private fun FollowLiftRow(loupes: List<SelectedLoupe>, field: String, label: String, controller: DocumentElementInspectorController) {
    val pinned = loupes.filter { it.loupe.overridesLift(field) }.map { it.target.id }
    if (pinned.isEmpty()) return
    Row(
        modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight).padding(start = InspectorRowDefaults.LabelInset),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            "$label is pinned, not following lift",
            style = inspectorBodyStyle(),
            color = inspectorAccent(),
            modifier = Modifier.weight(1f).testTag("ciacola-loupe-$field-pinned"),
        )
        OutlinedButton(
            enabled = LocalInspectorEnabled.current,
            onClick = { controller.setLoupeField(field, null, target = controller.nodeEditTarget(pinned)) },
            modifier = Modifier.testTag("ciacola-loupe-$field-follow-lift"),
        ) { Text("Follow lift", style = inspectorBodyStyle()) }
    }
}

/** Lift (x) against zoom and size (y, each normalised to its own range). */
internal data class LoupeLiftCurves(val zoom: List<Offset>, val size: List<Offset>)

internal fun loupeLiftCurves(maxZoom: Double, baseSize: Double, samples: Int = 32): LoupeLiftCurves {
    val zoomTop = maxZoom.coerceAtLeast(1.0 + 1e-6)
    val sizeTop = LoupeGlass.sizeForLift(1.0, baseSize)
    val zoom = ArrayList<Offset>(samples + 1)
    val size = ArrayList<Offset>(samples + 1)
    for (i in 0..samples) {
        val lift = i / samples.toDouble()
        val z = LoupeGlass.zoomForLift(lift, maxZoom)
        val s = LoupeGlass.sizeForLift(lift, baseSize)
        zoom += Offset(lift.toFloat(), ((z - 1.0) / (zoomTop - 1.0)).toFloat())
        size += Offset(lift.toFloat(), ((s - baseSize) / (sizeTop - baseSize).coerceAtLeast(1e-6)).toFloat())
    }
    return LoupeLiftCurves(zoom, size)
}

@Composable
private fun LoupeLiftPreview(loupe: LoupePayload) {
    val accent = inspectorAccent()
    val secondary = inspectorSecondaryTextColor()
    val maxZoom = loupe.resolvedMaxZoom
    val baseSize = loupe.baseSize ?: LoupeGlass.DEFAULT_SIZE
    val curves = loupeLiftCurves(maxZoom, baseSize)
    val lift = loupe.lift?.coerceIn(0.0, 1.0)?.toFloat()
    val description = "Lift curve: zoom 1x to ${"%.1f".format(maxZoom)}x, size ${baseSize.toInt()} to " +
        "${LoupeGlass.sizeForLift(1.0, baseSize).toInt()}" +
        (if (lift == null) ", lift not set" else "") +
        (if (loupe.overridesLift("zoom")) ", zoom pinned" else "") +
        (if (loupe.overridesLift("size")) ", size pinned" else "")
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(start = InspectorRowDefaults.LabelInset, top = 4.dp, bottom = 4.dp)
            .semantics { contentDescription = description }
            .testTag("ciacola-loupe-lift-preview"),
    ) {
        fun toPx(p: Offset) = Offset(p.x * size.width, (1f - p.y) * size.height)
        fun curve(points: List<Offset>, color: Color, dashed: Boolean) {
            val path = Path()
            points.forEachIndexed { i, p -> toPx(p).let { if (i == 0) path.moveTo(it.x, it.y) else path.lineTo(it.x, it.y) } }
            drawPath(
                path,
                color,
                style = Stroke(width = 1.5.dp.toPx(), pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(4f, 4f)) else null),
            )
        }
        // A pinned property is drawn dashed: lift no longer moves it.
        curve(curves.size, secondary, dashed = loupe.overridesLift("size"))
        curve(curves.zoom, accent, dashed = loupe.overridesLift("zoom"))
        val x = (lift ?: return@Canvas) * size.width
        drawLine(secondary.copy(alpha = 0.6f), Offset(x, 0f), Offset(x, size.height), strokeWidth = 1.dp.toPx())
    }
}

/**
 * On-stage handle for a selected glass loupe's anchor (the zoom centre). Dragging it moves
 * `loupe.anchor` at the active beat, or on every build by the same distance, as one undo step
 * ([moveLoupeAnchor]). Without an explicit anchor it sits at the centre of the target, as the lens does.
 * [drawnBox] gives where the whole box of a node draws, also when the node (a code card that hugs its
 * code) fills only a part of it.
 */
@Composable
internal fun LoupeAnchorHandle(
    controller: DocumentElementInspectorController,
    node: NodeSpec,
    stageScale: Float,
    drawnBox: (NodeSpec) -> Rect?,
) {
    val loupe = node.loupe?.takeIf { it.isGlass } ?: return
    val anchor = loupe.anchor?.let { Offset(it.x.toFloat(), it.y.toFloat()) }
        ?: controller.activeSlide()
            ?.let { DocumentThemeResolver.findNode(it.nodes, loupe.target) }
            ?.let(drawnBox)
            ?.center
        ?: return
    val current by rememberUpdatedState(anchor)
    val currentAnchor by rememberUpdatedState(loupe.anchor)
    val scale by rememberUpdatedState(stageScale)
    val accent = inspectorAccent()
    Box(
        Modifier
            .offset {
                val half = 7.dp.toPx()
                IntOffset((anchor.x * stageScale - half).roundToInt(), (anchor.y * stageScale - half).roundToInt())
            }
            .size(14.dp)
            .background(Color.White.copy(alpha = 0.85f), CircleShape)
            .border(2.dp, accent, CircleShape)
            .semantics { contentDescription = "Loupe anchor" }
            .testTag("ciacola-loupe-anchor-handle")
            .pointerInput(node.id) {
                var start = Offset.Zero
                var shown = Vec2(0.0, 0.0)
                var moved = Offset.Zero
                var open = false
                var target: NodeEditTarget? = null
                detectDragGestures(
                    onDragStart = {
                        start = current
                        shown = currentAnchor ?: Vec2(start.x.toDouble(), start.y.toDouble())
                        moved = Offset.Zero
                        target = controller.nodeEditTarget(listOf(node.id))
                        open = controller.beginGesture(MOVE_LOUPE_ANCHOR_LABEL)
                    },
                    onDrag = { change, delta ->
                        change.consume()
                        // Esc cancelled the gesture: the rest of this drag does nothing. Without this
                        // check the next move would open a new gesture and the release would commit it.
                        if (open && !controller.hasActiveTransaction) open = false
                        if (open) {
                            moved += delta / scale.coerceAtLeast(0.05f)
                            val p = start + moved
                            controller.moveLoupeAnchor(
                                from = shown,
                                to = Vec2(p.x.roundToInt().toDouble(), p.y.roundToInt().toDouble()),
                                useActiveGesture = true,
                                target = target,
                            )
                        }
                    },
                    onDragEnd = { if (open) controller.commitGesture() },
                    onDragCancel = { if (open) controller.cancelGesture() },
                )
            },
    )
}
