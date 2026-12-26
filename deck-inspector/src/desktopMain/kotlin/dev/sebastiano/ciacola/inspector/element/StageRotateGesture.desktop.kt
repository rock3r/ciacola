package dev.sebastiano.ciacola.inspector.element

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.inspector.document.snapHalfUnit
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.round
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Holding Shift while rotating snaps to steps of this many degrees, as in Keynote ("Rotate the object 45°"). */
internal const val ROTATE_SNAP_STEP_DEGREES = 45.0

/** The undo label of a stage rotate drag. It is the same as the Design pane's rotation field. */
internal const val ROTATE_UNDO_LABEL = "Edit rotation"

/** A pointer this close to the pivot (overlay px) has no stable angle, so the drag ignores it. */
private const val MIN_PIVOT_DISTANCE_PX = 2f

/**
 * Whether a handle drag rotates instead of resizing: the primary modifier (`⌘` on macOS, `Ctrl`
 * elsewhere) is down when the drag starts, as in Keynote.
 */
internal fun isStageRotateModifierDown(mods: PointerKeyboardModifiers): Boolean =
    DocumentElementArrangeOps.isPrimaryCommandDown(mods.isCtrlPressed, mods.isMetaPressed)

/**
 * The angle of [pointer] around [pivot], in degrees within (-180, 180]. The y axis points down, as
 * on screen, so a positive angle turns clockwise. The renderer's `rotation` turns the same way.
 */
internal fun pointerAngleDegrees(pivot: Offset, pointer: Offset): Double =
    atan2((pointer.y - pivot.y).toDouble(), (pointer.x - pivot.x).toDouble()) * 180.0 / PI

/** The shortest signed turn from angle [from] to angle [to], in degrees within (-180, 180]. */
internal fun angleStepDegrees(from: Double, to: Double): Double {
    var step = (to - from) % 360.0
    if (step > 180.0) step -= 360.0
    if (step <= -180.0) step += 360.0
    return step
}

/**
 * Follows the pointer around [pivot] and adds up how far it has turned since [start]. Small steps
 * are added one at a time, so a drag that goes past half a turn keeps counting (190°, not -170°).
 */
internal class RotateDragTracker(private val pivot: Offset, start: Offset) {
    private var lastAngle: Double? = angleOrNull(start)

    /** The total turn in degrees since the start. Clockwise on screen is positive. */
    var turnedDegrees: Double = 0.0
        private set

    fun moveTo(pointer: Offset): Double {
        val angle = angleOrNull(pointer) ?: return turnedDegrees
        lastAngle?.let { turnedDegrees += angleStepDegrees(it, angle) }
        lastAngle = angle
        return turnedDegrees
    }

    private fun angleOrNull(pointer: Offset): Double? =
        if ((pointer - pivot).getDistance() < MIN_PIVOT_DISTANCE_PX) null else pointerAngleDegrees(pivot, pointer)
}

/**
 * The rotation of each node after a turn of [turnedDegrees] from [startDegrees], snapped to the
 * half-unit grid as the rotation field does.
 *
 * With [snapToSteps] (Shift held), a single node lands on a multiple of [ROTATE_SNAP_STEP_DEGREES].
 * For several nodes the turn itself snaps, so every node keeps its angle relative to the others.
 *
 * The nodes of [mirrored] sit in mirrored containers, which draw their turn the other way round.
 */
internal fun rotatedAngles(
    startDegrees: Map<String, Double>,
    turnedDegrees: Double,
    snapToSteps: Boolean,
    mirrored: Set<String> = emptySet(),
): Map<String, Double> {
    fun step(value: Double) = round(value / ROTATE_SNAP_STEP_DEGREES) * ROTATE_SNAP_STEP_DEGREES
    val single = startDegrees.size == 1
    val turn = if (snapToSteps && !single) step(turnedDegrees) else turnedDegrees
    return startDegrees.mapValues { (id, start) ->
        val raw = if (id in mirrored) start - turn else start + turn
        snapHalfUnit(if (snapToSteps && single) step(raw) else raw)
    }
}

/** The angle readout text: `30°`, or `-7.5°`. A turn of several nodes shows its sign (`+15°`). */
internal fun formatRotationReadout(degrees: Double, signed: Boolean = false): String {
    val text = formatHalfUnit(degrees)
    return if (signed && snapHalfUnit(degrees) > 0.0) "+$text°" else "$text°"
}

/** Ephemeral state of a stage rotate drag: the stage reads it to show the angle readout. */
@Stable
internal class StageRotateState {
    /** The nodes being rotated, or empty when no rotate drag is running. */
    var nodeIds: Set<String> by mutableStateOf(emptySet())

    /** The text of the angle readout while a rotate drag runs. */
    var readout: String? by mutableStateOf(null)

    /** The pointer (overlay px) while a rotate drag runs: the angle readout shows beside it, as in Keynote. */
    var pointer: Offset? by mutableStateOf(null)

    /**
     * The overlay node and handle that started the running drag. The overlay keeps this handle
     * mounted until the drag ends: a turn can make its edge too short to show it, and removing it
     * would cancel the drag.
     */
    var activeHandle: Pair<String, StageResizeHandle>? by mutableStateOf(null)

    fun clear() {
        nodeIds = emptySet()
        readout = null
        pointer = null
        activeHandle = null
    }
}

/**
 * One rotate drag on the stage: every node in [startDegrees] turns about its own origin (its centre
 * by default) by the angle the pointer sweeps around [pivot]. The whole drag is ONE undo step,
 * labelled like the rotation field.
 *
 * With **All builds** on a later build, each node turns by the same amount on every build, so an
 * animation of its rotation stays. The active build lands on the angle that the readout shows.
 */
internal class StageRotateDrag(
    private val controller: DocumentElementInspectorController,
    private val state: StageRotateState?,
    pivot: Offset,
    start: Offset,
    private val startDegrees: Map<String, Double>,
) {
    private val tracker = RotateDragTracker(pivot, start)

    private val mirrored: Set<String> = controller.activeSlide().let { slide ->
        startDegrees.keys.filterTo(HashSet()) { ContainerSpace.of(slide, controller.activeBeat, it).mirrors }
    }

    /** Where the turn goes when it changes every build, as the drag began. `null` when it goes to the active build only. */
    private var everyBuild: NodeEditTarget? = null

    /** Opens the undo step. Returns `false` when nothing can rotate. */
    fun begin(): Boolean {
        if (startDegrees.isEmpty() || controller.store.isReadOnly) return false
        if (!controller.beginGesture(ROTATE_UNDO_LABEL)) return false
        everyBuild = controller.nodeEditTarget(startDegrees.keys.toList())?.takeIf { it.allBuilds }
        state?.nodeIds = startDegrees.keys
        return true
    }

    /** Turns the nodes to follow [pointer] (overlay px). [snapToSteps] is Shift. */
    fun update(pointer: Offset, snapToSteps: Boolean) {
        val turned = tracker.moveTo(pointer)
        val angles = rotatedAngles(startDegrees, turned, snapToSteps, mirrored)
        state?.pointer = pointer
        state?.readout = if (angles.size == 1) {
            formatRotationReadout(angles.values.single())
        } else {
            val first = startDegrees.entries.first()
            val turn = angles.getValue(first.key) - first.value
            formatRotationReadout(if (first.key in mirrored) -turn else turn, signed = true)
        }
        val target = everyBuild
        if (target != null) {
            controller.applyMutation(ROTATE_UNDO_LABEL, useActiveGesture = true) { doc -> turnEveryBuild(doc, target.slideId, angles) }
            return
        }
        controller.applyPatchesToNodes(
            label = ROTATE_UNDO_LABEL,
            patches = angles.mapValues { (_, degrees) -> buildJsonObject { put("rotation", degrees) } },
            useActiveGesture = true,
        )
    }

    /**
     * Turns each node on every build by what takes the active build from its start to its angle in
     * [angles]. [doc] is the document as the drag began. The turn is not rounded to half degrees again:
     * the active build would miss its angle when it follows a motion path that starts on another build.
     */
    private fun turnEveryBuild(doc: DeckDocument, slideId: String, angles: Map<String, Double>): DeckDocument =
        angles.entries.fold(doc) { acc, (id, degrees) ->
            val delta = degrees - startDegrees.getValue(id)
            if (delta == 0.0) return@fold acc
            DocumentThemeResolver.updateNodeInSlide(acc, slideId, id) { node ->
                turnedOnEachBuild(node, delta, ::roundToHundredths).takeUnless { showsTheSameOnEachBuild(node, it) } ?: node
            }
        }

    /** Ends the drag: [commit] keeps it as one undo step, otherwise the nodes go back to where they were. */
    fun end(commit: Boolean) {
        state?.clear()
        if (commit) controller.commitGesture() else controller.cancelGesture()
    }
}

/** Each node's rotation at the active build, for the nodes of [ids] on the active slide. */
internal fun DocumentElementInspectorController.resolvedRotations(ids: Collection<String>): Map<String, Double> {
    val slide = activeSlide() ?: return emptyMap()
    return ids.mapNotNull { id ->
        DocumentThemeResolver.findNode(slide.nodes, id)?.let { id to JsonMergePatch.resolveNodeAtBeat(it, activeBeat).rotation }
    }.toMap()
}
