package dev.sebastiano.ciacola.inspector.element

import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.icon.IconKey
import dev.sebastiano.ciacola.ui.rememberInspectorRowSegmentedStyle
import dev.sebastiano.ciacola.ui.InspectorChoiceControl
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.Divider
import androidx.compose.foundation.layout.padding
import dev.sebastiano.ciacola.ui.InspectorRowDefaults
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.document.snapHalfUnit
import dev.sebastiano.ciacola.inspector.stageAncestorIdsOf
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.CompactSliderRow
import dev.sebastiano.ciacola.ui.InspectorNumberField
import dev.sebastiano.ciacola.ui.InspectorNumberFormat
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusGroup
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rovingFocusItem
import dev.sebastiano.ciacola.ui.ModifiedDot
import dev.sebastiano.ciacola.ui.LocalInspectorEnabled
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorSecondaryTextColor
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.Text

/** A node being edited by the Design inspector: its base spec and its resolved spec at the active beat. */
internal data class EditTarget(val id: String, val base: NodeSpec, val resolved: NodeSpec)

/**
 * Where a section's number fields write: the slide, the nodes, the build ([step]) and whether the
 * edit goes to all builds. A section reads it when it composes, and its fields write to it. So an
 * edit typed before the selection or the build changes still lands where it was typed.
 * [GridPropertyField] captures one for its [EditTarget]s. It is also the fields' `editTarget`.
 */
data class NodeEditTarget(val slideId: String, val nodeIds: List<String>, val step: EditedStep, val allBuilds: Boolean) {
    /** The number of the build now: a reload that adds or removes builds can change it. */
    val beat: Int get() = step.beat

    /** Whether a reload removed the only build that this edit is for, so there is nowhere to save it. */
    val isGone: Boolean get() = step.isGone && !allBuilds
}

/** A [NodeEditTarget] for [nodeIds] on the active slide and build, or `null` when no slide is active. */
internal fun DocumentElementInspectorController.nodeEditTarget(nodeIds: List<String>): NodeEditTarget? {
    val slideId = activeSlide()?.id ?: return null
    // The first build sets the element's own values, so an edit there is for no other build after a reload.
    val step = if (activeBeat == 0) firstStep else editedStep
    return NodeEditTarget(slideId, nodeIds, step, editAllBuilds && activeBeat > 0)
}

/** Resolves every node in the multi-selection (primary first) at the active beat. */
internal fun DocumentElementInspectorController.editTargets(): List<EditTarget> {
    val slide = activeSlide() ?: return emptyList()
    return editTargetIds().mapNotNull { id ->
        val base = DocumentThemeResolver.findNode(slide.nodes, id) ?: return@mapNotNull null
        EditTarget(id, base, JsonMergePatch.resolveNodeAtBeat(base, activeBeat))
    }
}

/** This target as the document has it now, or as it was when its element is gone from the active slide. */
private fun EditTarget.latest(controller: DocumentElementInspectorController): EditTarget {
    val base = controller.activeSlide()?.let { DocumentThemeResolver.findNode(it.nodes, id) } ?: return this
    return if (base == this.base) this else EditTarget(id, base, JsonMergePatch.resolveNodeAtBeat(base, controller.activeBeat))
}

/** Whether a `change` build on [beat] explicitly sets [keyPath] to a non-null value. */
internal fun isKeyPatchedAtBeat(base: NodeSpec, beat: Int, keyPath: List<String>): Boolean =
    base.builds.any { build ->
        build is Build.Change && build.beat == beat && jsonPathValue(build.set, keyPath).let { it != null && it !is JsonNull }
    }

/** The value at [keyPath] in [obj], or `null` when a key is not there. */
internal fun jsonPathValue(obj: JsonObject, keyPath: List<String>): JsonElement? {
    var cursor: JsonElement = obj
    for (key in keyPath) {
        cursor = (cursor as? JsonObject)?.get(key) ?: return null
    }
    return cursor
}

/** Property definition for one compact numeric grid field. */
internal class GridProperty(
    val label: String,
    val tag: String,
    /** What a screen reader says for the field. Give a word when [label] is a short letter or a glyph. */
    val accessibleName: String = label,
    val undoLabel: String,
    val keyPath: List<String>,
    /** The key path on one target, for a property that each kind of element stores under its own key. */
    val keyPathFor: ((EditTarget) -> List<String>)? = null,
    val labelWidth: Dp = 18.dp,
    /** Drawn in place of the [label] text when set (#201); the [label] still names the property. */
    val labelIcon: IconKey? = null,
    val step: Double = 1.0,
    /** The smallest change that is saved, when [write] rounds to more than the decimals of [format]. */
    val smallestStep: Double? = null,
    val tooltip: String? = null,
    /**
     * How the field reads: the decimals it shows and rounds typed and scrubbed values to, and the unit
     * after the value. One of the shared [InspectorNumberFormat]s, so the same kind of value reads the
     * same in every section (#504).
     */
    val format: InspectorNumberFormat = InspectorNumberFormat.Length,
    /** Values a typed entry may take; anything outside is flagged instead of clamped. */
    val range: ClosedFloatingPointRange<Double> = -1e6..1e6,
    /**
     * Whether the element's own value can be reset. `false` for a property without a default: Reset then
     * only removes what the changes of later builds set, and never touches the element's own value.
     */
    val resetAtBase: Boolean = true,
    val defaultValue: Double? = null,
    /**
     * The default on one target, for a property whose default depends on the element. It replaces
     * [defaultValue] there, and a target that shows it is not modified, also when a later build sets it.
     */
    val defaultOn: ((DocumentElementInspectorController, EditTarget) -> Double?)? = null,
    /** Shown instead of "Mixed" when no target has a value (for example "Auto"); `null` keeps "Mixed". */
    val emptyPlaceholder: String? = null,
    val read: (DocumentElementInspectorController, EditTarget) -> Double?,
    val write: (Double) -> JsonObject,
    /** Per-target patch (preserving each node's other values); falls back to [write] when `null`. */
    val writeFor: ((DocumentElementInspectorController, Double, EditTarget) -> JsonObject)? = null,
    /**
     * Whole-selection patch builder when targets can share ancestor/descendant coordinate frames. It
     * gets the slide and build the values are for (or `null` for the active ones) and the stage
     * bounds measured there (see [DocumentElementArrangeOps.measuredStageBounds]).
     */
    val writeBatch: (
        (DocumentElementInspectorController, Map<String, Double>, NodeEditTarget?, Map<String, Rect>?) -> Map<String, JsonObject>
    )? = null,
    /**
     * Applies the values by node id (label, values, useActiveGesture, and the slide and build to
     * write to, or `null` for the active ones) in place of the patches, for a property that can't be
     * written as one merge patch per node. One undo step.
     */
    val apply: ((DocumentElementInspectorController, String, Map<String, Double>, Boolean, NodeEditTarget?) -> Boolean)? = null,
    /** For a value of the frame: the frame change of a step or a drag by an amount on every build (see [GridPropertyOffset]). */
    val frameOffset: ((Double) -> DocumentElementArrangeOps.FrameDelta)? = null,
    /**
     * Moves the value of a node by an amount on every build (see [GridPropertyOffset]), for a property
     * that [read] and [write] can't move alone. It also gets the beats that other nodes' builds refer to.
     */
    val offsetNode: ((NodeSpec, Double, Set<Int>) -> NodeSpec)? = null,
    /**
     * Resets the property on the nodes with the given ids (after the undo label), in place of removing
     * [keyPath], for a property that some builds or nodes can't reset alone. One undo step.
     */
    val reset: ((DocumentElementInspectorController, String, List<String>) -> Boolean)? = null,
)

internal fun GridProperty.patchFor(
    controller: DocumentElementInspectorController,
    value: Double,
    target: EditTarget,
): JsonObject = writeFor?.invoke(controller, value, target) ?: write(value)

/** Positions, sizes and rotation are saved in half units ([snapHalfUnit]). */
private const val HALF_UNIT = 0.5

private fun framePatch(key: String, value: Double, minimum: Double? = null): JsonObject = buildJsonObject {
    put("frame", buildJsonObject { put(key, snapHalfUnit(minimum?.let { value.coerceAtLeast(it) } ?: value)) })
}

/**
 * Writes the heights [values], by node id, as one undo step. A text box is as high as its text, so a
 * node that is one on the edited build is left out. With **All builds**, a node that is one only on
 * other builds gets no height there. [at] is the slide and build to write to, or `null` for the active ones.
 */
private fun DocumentElementInspectorController.setFrameHeights(
    label: String,
    values: Map<String, Double>,
    useActiveGesture: Boolean,
    at: NodeEditTarget?,
): Boolean {
    val target = at ?: nodeEditTarget(values.keys.toList()) ?: return false
    val slide = store.document.slides.firstOrNull { it.id == target.slideId } ?: return false
    val sized = values.keys.mapNotNull { DocumentThemeResolver.findNode(slide.nodes, it) }
        .filterNot { JsonMergePatch.resolveNodeAtBeat(it, target.beat).isTextBox }
    if (sized.isEmpty()) return false
    val heights = sized.associate { it.id to snapHalfUnit(values.getValue(it.id).coerceAtLeast(1.0)) }
    val patches = heights.mapValues { (_, height) -> framePatch("h", height) }
    val switching = if (target.allBuilds) sized.filter { node -> node.eachBuildState().any { it.isTextBox } }.map { it.id } else emptyList()
    val writeOthers = patchNodesTransform(patches - switching.toSet(), target)
    return applyMutation(label, useActiveGesture, at = target) { doc ->
        switching.fold(writeOthers?.invoke(doc) ?: doc) { acc, id ->
            val anchorBeats = JsonMergePatch.referencedNodeAnchorBeats(slide, id)
            DocumentThemeResolver.updateNodeInSlide(acc, target.slideId, id) { node ->
                editEachBuild(node, anchorBeats) { was, now, _ ->
                    patches.getValue(id).takeUnless { was.isTextBox || now.frame?.h == heights.getValue(id) }
                }
            }
        }
    }
}

private val NodeSpec.isTextBox: Boolean get() = text?.isTextBox == true

/**
 * A node's stage bounds, moved by a stage drag in progress so the fields follow it before release,
 * on the half-unit position the drag readout shows and the release commits.
 */
private fun bounds(c: DocumentElementInspectorController, t: EditTarget): Rect? {
    val rest = DocumentElementArrangeOps.nodeFrameBounds(c, t.id) ?: return null
    val slide = c.activeSlide() ?: return rest
    // The outermost dragged element moves; what is inside it moves along.
    val movedId = (stageAncestorIdsOf(slide.nodes, t.id) + t.id).firstOrNull { it in c.dragPreviewNodeIds } ?: return rest
    val space = ContainerSpace.of(slide, c.activeBeat, movedId)
    val move = space.toFrame(Offset(c.dragPreviewDeltaX.toFloat(), c.dragPreviewDeltaY.toFloat()))
    val left = space.snap(rest.left.toDouble() + move.x).toFloat()
    val top = space.snap(rest.top.toDouble() + move.y).toFloat()
    return Rect(left, top, left + rest.width, top + rest.height)
}

internal val LayoutXProperty = GridProperty(
    label = "X", accessibleName = "X position", tag = "ciacola-doc-frame-x", undoLabel = "Edit X", keyPath = listOf("frame", "x"), resetAtBase = false,
    tooltip = "Horizontal position (stage units). Drag to scrub: Shift ×10, Alt ×0.1. Saved in steps of 0.5",
    smallestStep = HALF_UNIT,
    read = { c, t -> bounds(c, t)?.left?.toDouble() },
    write = { framePatch("x", it) },
    writeFor = { c, v, t -> DocumentElementArrangeOps.stagePositionPatch(c, t.id, stageX = v) },
    writeBatch = { c, values, at, measured -> DocumentElementArrangeOps.stagePositionPatches(c, stageXById = values, at = at, measured = measured) },
    frameOffset = { DocumentElementArrangeOps.FrameDelta(dx = it) },
)
internal val LayoutYProperty = GridProperty(
    label = "Y", accessibleName = "Y position", tag = "ciacola-doc-frame-y", undoLabel = "Edit Y", keyPath = listOf("frame", "y"), resetAtBase = false,
    tooltip = "Vertical position (stage units). Drag to scrub: Shift ×10, Alt ×0.1. Saved in steps of 0.5",
    smallestStep = HALF_UNIT,
    read = { c, t -> bounds(c, t)?.top?.toDouble() },
    write = { framePatch("y", it) },
    writeFor = { c, v, t -> DocumentElementArrangeOps.stagePositionPatch(c, t.id, stageY = v) },
    writeBatch = { c, values, at, measured -> DocumentElementArrangeOps.stagePositionPatches(c, stageYById = values, at = at, measured = measured) },
    frameOffset = { DocumentElementArrangeOps.FrameDelta(dy = it) },
)
internal val LayoutWProperty = widthProperty(resetClears = false)
internal val LayoutHProperty = heightProperty(resetClears = false)

/** The own size of a child that has a weight too (see [sizeFieldOf]). It has none by default, so Reset clears it. */
private val WeightedWProperty = widthProperty(resetClears = true)
private val WeightedHProperty = heightProperty(resetClears = true)

/** With [resetClears], Reset removes the size itself. The default, no size, is 0 here, so the field shows as modified. */
private fun widthProperty(resetClears: Boolean) = GridProperty(
    label = "W", accessibleName = "Width", tag = "ciacola-doc-frame-w", undoLabel = "Edit width", keyPath = listOf("frame", "w"),
    resetAtBase = resetClears, defaultValue = 0.0.takeIf { resetClears },
    tooltip = "Width (stage units)", range = 1.0..1e6, smallestStep = HALF_UNIT,
    read = { c, t -> bounds(c, t)?.width?.toDouble() }, write = { framePatch("w", it, minimum = 1.0) },
    frameOffset = { DocumentElementArrangeOps.FrameDelta(dw = it) },
)
private fun heightProperty(resetClears: Boolean) = GridProperty(
    label = "H", accessibleName = "Height", tag = "ciacola-doc-frame-h", undoLabel = "Edit height", keyPath = listOf("frame", "h"),
    resetAtBase = resetClears, defaultValue = 0.0.takeIf { resetClears },
    tooltip = "Height (stage units)", range = 1.0..1e6, smallestStep = HALF_UNIT,
    read = { c, t -> bounds(c, t)?.height?.toDouble() }, write = { framePatch("h", it, minimum = 1.0) },
    apply = { c, label, values, inGesture, at -> c.setFrameHeights(label, values, inGesture, at) },
    frameOffset = { DocumentElementArrangeOps.FrameDelta(dh = it) },
)
internal val LayoutRotationProperty = GridProperty(
    label = "Rotation", labelIcon = InspectorIcons.Rotate, accessibleName = "Rotation", tag = "ciacola-doc-rotation", undoLabel = "Edit rotation", keyPath = listOf("rotation"),
    tooltip = "Rotation in degrees", defaultValue = 0.0, format = InspectorNumberFormat.Angle, smallestStep = HALF_UNIT,
    read = { _, t -> t.resolved.rotation }, write = { v -> buildJsonObject { put("rotation", snapHalfUnit(v)) } },
    offsetNode = { node, delta, _ -> turnedOnEachBuild(node, delta) },
)
internal val LayoutScaleProperty = GridProperty(
    label = "Scale", labelIcon = AllIconsKeys.General.ExpandComponent, accessibleName = "Scale", tag = "ciacola-doc-scale", undoLabel = "Edit scale", keyPath = listOf("scale"),
    tooltip = "Uniform scale in percent", defaultValue = 100.0, format = InspectorNumberFormat.Percent, range = 5.0..1000.0,
    read = { _, t -> (t.resolved.scale ?: ScaleValue.Identity).scaleX * 100.0 },
    write = { v -> buildJsonObject { put("scale", (v / 100.0).coerceIn(0.05, 10.0)) } },
    // A build with two scales changes both.
    offsetNode = { node, delta, anchorBeats -> scaledOnEachBuild(node, delta, delta, anchorBeats) },
)

/**
 * Writes absolute [value] to every target in ONE undo step (typed entry), or `start + delta`
 * per target (scrub / arrow step) so mixed selections keep their relative offsets, each inside the
 * property's range. With **All builds**
 * on a later build, a scrub or a step moves the value of each build: see [GridPropertyOffset].
 */
internal class GridPropertyEditor(
    private val controller: DocumentElementInspectorController,
    var property: GridProperty,
    /** Refreshed on every recomposition; scrub start values survive document updates mid-gesture. */
    var targets: List<EditTarget>,
) {
    private var scrubStart: Map<String, Double> = emptyMap()
    private var scrubOffset: GridPropertyOffset? = null
    private var scrubSlideId: String? = null

    /** Read from the document: a typed entry saved in this same event is not in [targets] yet. */
    private fun current(): Map<String, Double> =
        targets.mapNotNull { t -> property.read(controller, t.latest(controller))?.let { t.id to it } }.toMap()

    private fun patchesFor(
        desired: Map<String, Double>,
        from: List<EditTarget> = targets,
        at: NodeEditTarget? = null,
        measured: Map<String, Rect>? = null,
    ): Map<String, JsonObject> {
        property.writeBatch?.let { return it(controller, desired, at, measured) }
        return desired.mapNotNull { (id, v) ->
            from.firstOrNull { it.id == id }?.let { id to property.patchFor(controller, v, it) }
        }.toMap()
    }

    private fun applyValues(
        values: Map<String, Double>,
        from: List<EditTarget> = targets,
        useActiveGesture: Boolean = false,
        at: NodeEditTarget? = null,
        measured: Map<String, Rect>? = null,
    ) {
        property.apply?.let { it(controller, property.undoLabel, values, useActiveGesture, at); return }
        controller.applyPatchesToNodes(property.undoLabel, patchesFor(values, from, at, measured), useActiveGesture, at)
    }

    /**
     * Sets [value] on [to]: by default the current selection, or the one a typed entry was made for.
     * [at] is the slide and build the entry was typed on, or `null` for the active ones, and
     * [measured] the stage bounds measured there.
     */
    fun commit(value: Double, to: List<EditTarget> = targets, at: NodeEditTarget? = null, measured: Map<String, Rect>? = null) {
        applyValues(to.associate { it.id to value }, from = to, at = at, measured = measured)
    }

    private fun offsetOnEachBuild() = GridPropertyOffset.of(controller, property, targets.map { it.latest(controller) })

    fun step(delta: Double) {
        offsetOnEachBuild()?.let { it.apply(delta, useActiveGesture = false); return }
        applyValues(current().mapValues { (_, v) -> property.range.offset(v, delta) })
    }

    fun scrubStart() {
        scrubStart = current()
        scrubSlideId = controller.activeSlideId
        controller.beginGesture(property.undoLabel)
        scrubOffset = offsetOnEachBuild()
    }

    fun scrub(total: Double) {
        // The start values are of the slide where the drag began; another slide can have an element with the same ID.
        if (scrubStart.isEmpty() || scrubSlideId != controller.activeSlideId) return
        scrubOffset?.let { it.apply(total, useActiveGesture = true); return }
        applyValues(scrubStart.mapValues { (_, v) -> property.range.offset(v, total) }, useActiveGesture = true)
    }

    fun scrubEnd() {
        scrubStart = emptyMap()
        scrubOffset = null
        controller.commitGesture()
    }

    fun reset() {
        // Read from the document: leaving the field can save a typed entry just before this.
        property.resetOn(controller, targets.map { it.latest(controller) })
    }

    fun isModified(): Boolean = property.isModified(controller, targets)

    fun sharedValue(): Double? = property.sharedValue(controller, targets)

    /** The placeholder when [sharedValue] is `null`: the property's own one when no target has a value. */
    fun placeholder(): String = property.placeholder(controller, targets)
}

/** Whether any of [targets] sets this property on the active build, or differs from its default on the first. */
internal fun GridProperty.isModified(controller: DocumentElementInspectorController, targets: List<EditTarget>): Boolean {
    val beat = controller.activeBeat
    return targets.any { t ->
        val ownDefault = defaultOn?.invoke(controller, t)
        if (beat > 0) {
            isKeyPatchedAtBeat(t.base, beat, keyPathOn(t)) && (ownDefault == null || read(controller, t) != ownDefault)
        } else {
            val default = defaultValue?.let { ownDefault ?: it } ?: return@any false
            val v = read(controller, t) ?: return@any false
            kotlin.math.abs(v - default) > 1e-6
        }
    }
}

/**
 * The value every one of [targets] has, or `null` when they differ (Mixed) or none has one. A property
 * with an [GridProperty.emptyPlaceholder] shows that no value is a setting too (for example "Auto"), so
 * a target without a value then differs from one that has a value.
 */
internal fun GridProperty.sharedValue(controller: DocumentElementInspectorController, targets: List<EditTarget>): Double? {
    val values = targets.map { read(controller, it) }
    if (emptyPlaceholder != null && null in values) return null
    return sharedValueOrMixed(values.filterNotNull())
}

/** The placeholder when [sharedValue] is `null`: the property's own one when no target has a value. */
internal fun GridProperty.placeholder(controller: DocumentElementInspectorController, targets: List<EditTarget>): String =
    emptyPlaceholder?.takeIf { targets.all { read(controller, it) == null } } ?: MIXED_VALUE_PLACEHOLDER

/** What a [GridPropertyField] shows. Equal values recompose nothing below the field. */
@Immutable
private data class GridFieldShown(
    val value: Double?,
    val placeholder: String,
    val modified: Boolean,
    val canReset: Boolean,
    val enabled: Boolean,
)

/**
 * Where a typed entry goes: the elements, slide and build shown while it was typed. The field keeps
 * one for each edit target it shows, so an entry typed before the selection or the build changes
 * still lands where it was typed. Its commit lambda stays the same while the target does, so a
 * document edit that keeps the field's value does not recompose the field.
 */
private class GridTypedEntry(val editTarget: Any) {
    var targets: List<EditTarget> = emptyList()
    var at: NodeEditTarget? = null
    var measured: Map<String, Rect>? = null
}

@Composable
internal fun GridPropertyField(
    controller: DocumentElementInspectorController,
    property: GridProperty,
    targets: List<EditTarget>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tooltipOverride: String? = null,
) {
    val editor = remember(property.tag, controller) { GridPropertyEditor(controller, property, targets) }
    // What the field shows, read through one derived state: a stage drag or an edit that leaves the
    // value as it was does not recompose the field (a drag moves X and Y, not W or H).
    val shown by remember(controller, property, targets, enabled) {
        derivedStateOf(structuralEqualityPolicy()) {
            val effectiveEnabled = enabled && !controller.store.isReadOnly
            val canReset = effectiveEnabled && property.canReset(controller, targets)
            GridFieldShown(
                value = property.sharedValue(controller, targets),
                placeholder = property.placeholder(controller, targets),
                modified = canReset && property.isModified(controller, targets),
                canReset = canReset,
                enabled = effectiveEnabled,
            )
        }
    }
    val ids = targets.map { it.id }
    // The elements, slide and build shown now: a typed entry is saved there, also if they change first.
    val at = controller.nodeEditTarget(ids)
    val entry = remember(editor, at ?: ids) { GridTypedEntry(at ?: ids) }
    // X and Y place a node against the stage as measured on this build, so a typed entry keeps that.
    val measured = if (property.writeBatch != null) DocumentElementArrangeOps.measuredStageBounds(controller, ids) else null
    SideEffect {
        editor.targets = targets
        editor.property = property
        entry.targets = targets
        entry.at = at
        entry.measured = measured
    }
    val onValueChange: (Double, Boolean) -> Unit = remember(editor, entry) {
        { v, _ -> editor.commit(v, to = entry.targets, at = entry.at, measured = entry.measured) }
    }
    val onNudge: (Double, Boolean) -> Unit = remember(editor) {
        { delta, inGesture -> if (inGesture) editor.scrub(delta) else editor.step(delta) }
    }
    val onBeginGesture: () -> Unit = remember(editor) { editor::scrubStart }
    val onCommitGesture: () -> Unit = remember(editor) { editor::scrubEnd }
    val reset: () -> Unit = remember(editor) { editor::reset }
    val onReset = if (shown.canReset) reset else null
    InspectorNumberField(
        label = property.label,
        accessibleName = property.accessibleName.ifBlank { property.tag },
        value = shown.value ?: 0.0,
        mixed = shown.value == null,
        placeholder = shown.placeholder,
        // A typed value sets every selected element; drags and arrows move each one by the same amount.
        // A typed entry goes to the elements selected and the build shown when it was typed, also if
        // the selection or the build changes first.
        onValueChange = onValueChange,
        onNudge = onNudge,
        onBeginGesture = onBeginGesture,
        onCommitGesture = onCommitGesture,
        tag = property.tag,
        editTarget = entry.editTarget,
        modifier = modifier,
        labelWidth = property.labelWidth,
        labelIcon = property.labelIcon,
        step = property.step,
        smallestStep = property.smallestStep,
        range = property.range,
        format = property.format,
        leading = { ModifiedDot(modified = shown.modified, label = property.label, tag = property.tag, onReset = onReset) },
        onReset = onReset,
        onFocusChanged = { controller.textInputHasFocus = it },
        tooltip = tooltipOverride ?: property.tooltip,
        enabled = shown.enabled,
    )
}

/** `This step | All steps` toggle shown in the Layout section header on beats > 0. */
@Composable
internal fun ApplyScopeToggle(controller: DocumentElementInspectorController, modifier: Modifier = Modifier) {
    if (controller.activeBeat <= 0) return
    val scopeTooltip: (Boolean) -> String = {
        if (it) "Edits change the value on every Build Step of this slide" else "Edits only change ${buildLabel(controller.activeBeat)}"
    }
    InspectorChoiceControl(
        options = listOf(false, true),
        selected = controller.editAllBuilds,
        label = { if (it) "All steps" else "This step" },
        onSelect = { controller.editAllBuilds = it },
        modifier = modifier,
        // Natural width in the section header, so the two labels never fall back to a dropdown.
        fillWidth = false,
        controlTag = "ciacola-doc-apply-scope",
        description = scopeTooltip,
        tag = { if (it) "ciacola-doc-apply-scope-all" else "ciacola-doc-apply-scope-this" },
        textStyle = inspectorBodyStyle(),
        segmentedButtonStyle = rememberInspectorRowSegmentedStyle(),
        tooltip = scopeTooltip,
    )
}

/**
 * Compact `Layout` section: X/Y/W/H, rotation and scale fields, an opacity slider row, a 3×3
 * origin grid, and the Align & Distribute toolbar.
 */
@Composable
internal fun DocumentLayoutSection(
    controller: DocumentElementInspectorController,
    targets: List<EditTarget>,
    modifier: Modifier = Modifier,
) {
    if (targets.isEmpty()) return
    // Uniform vs non-uniform is decided across the WHOLE selection, not just the primary node.
    val nonUniform = targets.any { it.resolved.scale is ScaleValue.NonUniform }
    val anyPositionable = targets.any { !DocumentElementArrangeOps.isFlowChild(controller, it.id) }
    val flowPositionTooltip = if (anyPositionable) null else "Position is controlled by the parent row or column"
    val width = controller.sizeFieldOf(targets, WeightedSide.Width)
    val height = controller.sizeFieldOf(targets, WeightedSide.Height)
    val onlyTextBoxes = height.targets.all { it.resolved.isTextBox }
    val heightTooltip = if (height.enabled && onlyTextBoxes) "A text box is as high as its text" else height.tooltip
    InspectorSection(
        title = "Layout",
        testTag = "ciacola-doc-inspector-frame-section",
        modifier = modifier,
        trailing = { ApplyScopeToggle(controller) },
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GridPropertyField(controller, LayoutXProperty, targets, Modifier.weight(1f), enabled = anyPositionable, tooltipOverride = flowPositionTooltip)
            GridPropertyField(controller, LayoutYProperty, targets, Modifier.weight(1f), enabled = anyPositionable, tooltipOverride = flowPositionTooltip)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val w = if (width.resetClears) WeightedWProperty else LayoutWProperty
            val h = if (height.resetClears) WeightedHProperty else LayoutHProperty
            GridPropertyField(controller, w, width.targets, Modifier.weight(1f), enabled = width.enabled, tooltipOverride = width.tooltip)
            GridPropertyField(controller, h, height.targets, Modifier.weight(1f), enabled = height.enabled && !onlyTextBoxes, tooltipOverride = heightTooltip)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GridPropertyField(controller, LayoutRotationProperty, targets, Modifier.weight(1f))
            if (!nonUniform) {
                GridPropertyField(controller, LayoutScaleProperty, targets, Modifier.weight(1f))
            } else {
                Spacer(Modifier.weight(1f))
            }
        }
        OpacityRow(controller, targets)
        OriginAndScaleRow(controller, targets, nonUniform)
        AlignDistributeToolbar(
            controller,
            positionedCount = targets.count {
                !DocumentElementArrangeOps.isFlowChild(controller, it.id) && controller.nodeStageBounds(it.id) != null
            },
        )
    }
}

@Composable
private fun OpacityRow(controller: DocumentElementInspectorController, targets: List<EditTarget>) {
    val values = targets.map { it.resolved.opacity }
    val shared = sharedValueOrMixed(values)
    val beat = controller.activeBeat
    val modified = targets.any { t -> if (beat > 0) isKeyPatchedAtBeat(t.base, beat, listOf("opacity")) else t.resolved.opacity < 0.999 }
    CompactSliderRow(
        label = "Opacity",
        value = (shared ?: values.first()).toFloat(),
        valueRange = 0f..1f,
        valueText = shared?.let { InspectorNumberFormat.Percent.format(it * 100) } ?: MIXED_VALUE_PLACEHOLDER,
        valueUnit = if (shared != null) InspectorNumberFormat.Percent.unit else "",
        tagPrefix = "doc-opacity",
        editTarget = controller.nodeEditTarget(targets.map { it.id }),
        modified = modified,
        onReset = { controller.resetPropertyAtCurrentBeat("Reset opacity", listOf("opacity")) },
        onGestureStart = { controller.beginGesture("Adjust opacity") },
        onChange = { v ->
            val snapped = (v * 100f).roundToInt() / 100.0
            controller.applyPatchAtCurrentBeat("Edit opacity", buildJsonObject { put("opacity", snapped) }, useActiveGesture = true)
        },
        onGestureEnd = { controller.commitGesture() },
    )
}

@Composable
private fun OriginAndScaleRow(
    controller: DocumentElementInspectorController,
    targets: List<EditTarget>,
    nonUniform: Boolean,
) {
    // Mixed when the selected nodes' origins disagree: no single dot stands for all of them (#177).
    val origins = targets.map { it.resolved.origin ?: Vec2(0.5, 0.5) }.distinct()
    val origin = origins.singleOrNull()
    val colors = JewelTheme.globalColors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        // Starts in the label column, like Opacity above it.
        Column(Modifier.padding(start = InspectorRowDefaults.LabelInset), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Origin", style = inspectorBodyStyle(), color = colors.text.normal)
                if (origin == null) {
                    Text(
                        MIXED_VALUE_PLACEHOLDER,
                        style = inspectorBodyStyle(),
                        color = inspectorSecondaryTextColor(),
                        modifier = Modifier.testTag("ciacola-doc-origin-mixed"),
                    )
                }
            }
            AnchorGrid(
                originX = origin?.x,
                originY = origin?.y,
                tag = "ciacola-doc-origin-grid",
                onPick = { x, y ->
                    controller.applyPatchAtCurrentBeat(
                        "Edit origin",
                        buildJsonObject { put("origin", buildJsonObject { put("x", x); put("y", y) }) },
                    )
                },
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(InspectorTokens.RowGap)) {
            CheckboxRow(
                text = "Scale X/Y separately",
                checked = nonUniform,
                onCheckedChange = { separate ->
                    // Each node converts its OWN scale (never the primary's baked into all).
                    controller.setScaleMode(targets.map { it.id }, separate)
                },
                enabled = LocalInspectorEnabled.current,
                textStyle = inspectorBodyStyle(),
                modifier = Modifier.testTag("ciacola-doc-scale-non-uniform"),
            )
            if (nonUniform) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GridPropertyField(controller, NonUniformScaleXProperty, targets, Modifier.weight(1f))
                    GridPropertyField(controller, NonUniformScaleYProperty, targets, Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * The `Scale X/Y separately` checkbox: stores the scale of each node in [ids] as two values, or as one.
 * Each node and each build converts its own scale, so an element that grows still grows.
 */
internal fun DocumentElementInspectorController.setScaleMode(ids: List<String>, separate: Boolean): Boolean =
    editScales(
        "Edit scale",
        ids.associateWith {
            { own: ScaleValue? ->
                if (separate) (own ?: ScaleValue.Identity).let { ScaleValue.NonUniform(it.scaleX, it.scaleY) } else own?.let { ScaleValue.Uniform(it.scaleX) }
            }
        },
    )

/**
 * Changes the scale of each node in [edits], by its id, in one undo step. Each edit maps the scale
 * the node has on a build (`null` when it sets none) to the scale it should have there: on this build,
 * or on every build with **All builds**. [at] replaces the active slide, build and **All builds** choice.
 */
private fun DocumentElementInspectorController.editScales(
    label: String,
    edits: Map<String, (ScaleValue?) -> ScaleValue?>,
    useActiveGesture: Boolean = false,
    at: NodeEditTarget? = null,
): Boolean {
    if (edits.isEmpty()) return false
    val target = at ?: nodeEditTarget(edits.keys.toList()) ?: return false
    return applyMutation(label, useActiveGesture, at = target) { doc ->
        val slide = doc.slides.firstOrNull { it.id == target.slideId }
        edits.entries.fold(doc) { acc, (id, edit) ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, target.slideId, id) { node ->
                withScaleEdit(node, target.beat.takeUnless { target.allBuilds }, edit, anchorBeats)
            }
        }
    }
}

/** Applies [edit] to the scale of [node] on [onlyBeat], or on every build when it is `null`. */
private fun withScaleEdit(node: NodeSpec, onlyBeat: Int?, edit: (ScaleValue?) -> ScaleValue?, anchorBeats: Set<Int>): NodeSpec {
    fun patch(was: NodeSpec, now: NodeSpec) = edit(was.scale)?.takeIf { it != now.scale }?.let(::scalePatch)
    if (onlyBeat != null) {
        val shown = JsonMergePatch.resolveNodeAtBeat(node, onlyBeat)
        val patch = patch(shown, shown) ?: return node
        val target = if (edit(shown.scale) is ScaleValue.Uniform) withBothScaleAxes(node, afterBeat = onlyBeat) else node
        return JsonMergePatch.applyEditAtBeat(target, onlyBeat, patch, anchorBeats)
    }
    val wanted = node.eachBuildState().map { edit(it.scale) }
    // The same scale on every build: no build has to set it any more.
    wanted.distinct().singleOrNull()?.takeIf { wanted.size > 1 }?.let {
        return JsonMergePatch.applyToAllBeats(node, scalePatch(it), anchorBeats)
    }
    val target = if (wanted.any { it is ScaleValue.Uniform }) withBothScaleAxes(node, afterBeat = 0) else node
    return editEachBuild(target, anchorBeats) { was, now, _ -> patch(was, now) }
}

/** Adds [dx] and [dy] percent to the scale of [node] on every build. A build with one scale keeps one when they are the same. */
private fun scaledOnEachBuild(node: NodeSpec, dx: Double, dy: Double, anchorBeats: Set<Int>): NodeSpec {
    fun offset(scale: Double, delta: Double) = if (delta == 0.0) scale else (5.0..1000.0).offset(scale * 100.0, delta) / 100.0
    return withScaleEdit(
        node,
        onlyBeat = null,
        edit = { own ->
            val old = own ?: ScaleValue.Identity
            if (old is ScaleValue.Uniform && dx == dy) ScaleValue.Uniform(offset(old.value, dx)) else ScaleValue.NonUniform(offset(old.scaleX, dx), offset(old.scaleY, dy))
        },
        anchorBeats = anchorBeats,
    )
}

/**
 * [node] with both axes written in each `change` after [afterBeat] that sets only one of them. Such a
 * change takes the other axis from the build before it, which has none once its scale is one number.
 */
private fun withBothScaleAxes(node: NodeSpec, afterBeat: Int): NodeSpec = node.copy(
    builds = node.builds.mapIndexed { index, build ->
        if (build !is Build.Change || build.beat <= afterBeat || build.set["scale"] !is JsonObject) return@mapIndexed build
        val scale = JsonMergePatch.resolveNodeAfterBuild(node, index).scale ?: return@mapIndexed build
        build.copy(set = JsonObject(build.set + scalePatch(scale)))
    },
)

private fun scalePatch(scale: ScaleValue): JsonObject = buildJsonObject {
    when (scale) {
        is ScaleValue.Uniform -> put("scale", scale.value)
        is ScaleValue.NonUniform -> put("scale", buildJsonObject { put("x", scale.x); put("y", scale.y) })
    }
}

private fun nonUniformScaleProperty(isX: Boolean) = GridProperty(
    label = if (isX) "SX" else "SY",
    accessibleName = if (isX) "Horizontal scale" else "Vertical scale",
    tag = if (isX) "ciacola-doc-scale-x" else "ciacola-doc-scale-y",
    undoLabel = "Edit scale",
    keyPath = listOf("scale"),
    labelWidth = 20.dp,
    defaultValue = 100.0,
    format = InspectorNumberFormat.Percent,
    range = 5.0..1000.0,
    read = { _, t -> (t.resolved.scale ?: ScaleValue.Identity).let { if (isX) it.scaleX else it.scaleY } * 100.0 },
    write = { v -> buildJsonObject { put("scale", (v / 100.0).coerceIn(0.05, 10.0)) } },
    // Editing SX keeps the SY that each node has on each build (and vice versa).
    apply = { c, label, values, inGesture, at ->
        val edits = values.mapValues { (_, percent) ->
            val mine = (percent / 100.0).coerceIn(0.05, 10.0)
            val edit = { own: ScaleValue? ->
                val old = own ?: ScaleValue.Identity
                if (isX) ScaleValue.NonUniform(mine, old.scaleY) else ScaleValue.NonUniform(old.scaleX, mine)
            }
            edit
        }
        c.editScales(label, edits, inGesture, at)
    },
    offsetNode = { node, delta, anchorBeats ->
        scaledOnEachBuild(node, dx = if (isX) delta else 0.0, dy = if (isX) 0.0 else delta, anchorBeats)
    },
)

internal val NonUniformScaleXProperty = nonUniformScaleProperty(isX = true)
internal val NonUniformScaleYProperty = nonUniformScaleProperty(isX = false)

/** Align (6) and Distribute (2) icon toolbar with clear tooltips. */
@Composable
internal fun AlignDistributeToolbar(
    controller: DocumentElementInspectorController,
    positionedCount: Int,
    modifier: Modifier = Modifier,
) {
    val colors = JewelTheme.globalColors
    val toSlide = positionedCount == 1
    val editable = !controller.store.isReadOnly
    val alignments = NodeAlignment.entries
    val axes = DistributeAxis.entries
    val count = alignments.size + axes.size
    fun isEnabled(index: Int): Boolean = editable && if (index < alignments.size) positionedCount >= 1 else positionedCount >= 3
    fun activate(index: Int) {
        if (index < alignments.size) controller.alignSelectedNodes(alignments[index]) else controller.distributeSelectedNodes(axes[index - alignments.size])
    }
    val roving = rememberRovingFocusState()
    val ring = rememberAccessibleFocusRingColor()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(InspectorTokens.RowHeight)
            .rovingFocusGroup(
                state = roving,
                count = count,
                name = "Align and distribute",
                enabled = (0 until count).any(::isEnabled),
                isItemEnabled = ::isEnabled,
                itemLabel = { if (it < alignments.size) alignments[it].label else axes[it - alignments.size].label },
            ) { index, _ -> activate(index) }
            .testTag("ciacola-doc-align-toolbar"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        alignments.forEachIndexed { index, alignment ->
            InspectorToolbarIconButton(
                key = alignment.icon(),
                tooltip = alignment.label + if (toSlide) " to the slide" else " of the selection",
                tag = "ciacola-doc-align-${alignment.name.lowercase()}",
                enabled = isEnabled(index),
                onClick = {
                    roving.current = index
                    activate(index)
                },
                modifier = Modifier.rovingFocusItem(roving, index, ring),
            )
        }
        Spacer(Modifier.width(6.dp))
        Divider(Orientation.Vertical, Modifier.height(14.dp))
        Spacer(Modifier.width(6.dp))
        axes.forEachIndexed { i, axis ->
            val index = alignments.size + i
            val enabled = isEnabled(index)
            InspectorToolbarIconButton(
                key = axis.icon(),
                tooltip = if (enabled) axis.label else "${axis.label} (select 3 or more elements)",
                tag = "ciacola-doc-distribute-${axis.name.lowercase()}",
                enabled = enabled,
                onClick = {
                    roving.current = index
                    activate(index)
                },
                modifier = Modifier.rovingFocusItem(roving, index, ring),
            )
        }
        Spacer(Modifier.weight(1f))
        if (positionedCount > 1) {
            Text("$positionedCount selected", style = inspectorBodyStyle(), color = inspectorSecondaryTextColor())
        }
    }
}
