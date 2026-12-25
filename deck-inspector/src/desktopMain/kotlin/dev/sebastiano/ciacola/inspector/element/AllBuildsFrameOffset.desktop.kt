package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.MotionPathEditing
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PathAlignment
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps.DEFAULT_H
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps.DEFAULT_W
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps.FrameDelta
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps.moved
import kotlin.math.round
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull

private val POSITION_KEYS = listOf("x", "y")

/**
 * Offsets the frame of [node] by [delta] on the first step and on every `change` build that sets it:
 * see [DocumentElementArrangeOps.offsetFrameAcrossAllBuilds].
 *
 * A step without `x` and `y` has no position: the container aligns the element there. Such a step
 * stays aligned, and only the steps with a position move. The exception is the place that the step
 * at [activeBeat] shows: the author moves that one, so it becomes a position, from [fallbackBounds].
 * The size changes on every step.
 */
internal fun offsetFrameOnEachBuild(
    node: NodeSpec,
    delta: FrameDelta,
    fallbackBounds: Rect,
    activeBeat: Int,
    snap: (Double) -> Double,
): NodeSpec {
    fun frameSetsKey(set: JsonObject, key: String): Boolean {
        val rawFrame = set["frame"] ?: return false
        return rawFrame is JsonNull || (rawFrame as? JsonObject)?.containsKey(key) == true
    }
    fun hasBeat0Override(key: String) = node.builds.any { b ->
        b is Build.Change && b.beat == 0 && frameSetsKey(b.set, key)
    }
    fun overriddenAtOrBeforeActiveBeat(key: String) = node.builds.any { b ->
        b is Build.Change && b.beat <= activeBeat && frameSetsKey(b.set, key)
    }
    val movingPos = moved(delta.dx) || moved(delta.dy)
    val aligned = AlignedSteps(node, activeBeat)
    val implicitlyAlignedBase = aligned.onBase && !hasBeat0Override("x") && !hasBeat0Override("y")
    val keepsBaseAligned = aligned.onBase && aligned.onFirstStep && !aligned.activeShowsBase
    val deltaByKey = mapOf(
        "x" to delta.dx,
        "y" to delta.dy,
        "w" to delta.dw,
        "h" to delta.dh,
    )
    val keys = listOf(
        Triple("x", delta.dx, fallbackBounds.left.toDouble()),
        Triple("y", delta.dy, fallbackBounds.top.toDouble()),
        Triple("w", delta.dw, fallbackBounds.width.toDouble()),
        Triple("h", delta.dh, fallbackBounds.height.toDouble()),
    ).filter { (key, d, _) ->
        if (key in POSITION_KEYS && keepsBaseAligned) return@filter false
        moved(d) || (implicitlyAlignedBase && movingPos && key in POSITION_KEYS)
    }
    if (keys.isEmpty() && !movingPos) return node
    fun adjust(key: String, value: Double, d: Double): Double {
        val next = snap(value + d)
        return if (key == "w" || key == "h") next.coerceAtLeast(1.0) else next
    }
    fun effectiveResetValue(key: String, atActivePlace: Boolean): Double = when (key) {
        "x" -> if (atActivePlace) fallbackBounds.left.toDouble() else 0.0
        "y" -> if (atActivePlace) fallbackBounds.top.toDouble() else 0.0
        "w" -> fallbackBounds.width.toDouble().takeIf { it > 0.0 } ?: DEFAULT_W
        else -> fallbackBounds.height.toDouble().takeIf { it > 0.0 } ?: DEFAULT_H
    }
    var frame = node.frame ?: FrameSpec()
    for ((key, d, fallback) in keys) {
        val base = when (key) { "x" -> frame.x; "y" -> frame.y; "w" -> frame.w; else -> frame.h }
        val isPosition = key in POSITION_KEYS
        val next = when {
            base != null -> adjust(key, base, d)
            hasBeat0Override(key) -> null
            !overriddenAtOrBeforeActiveBeat(key) || (isPosition && aligned.activeShowsBase) -> adjust(key, fallback, d)
            isPosition -> adjust(key, 0.0, d)
            else -> null
        }
        frame = when (key) {
            "x" -> frame.copy(x = next)
            "y" -> frame.copy(y = next)
            "w" -> frame.copy(w = next)
            else -> frame.copy(h = next)
        }
    }
    val nextFrame = if (frame == (node.frame ?: FrameSpec())) node.frame else frame
    val nextBuilds = node.builds.mapIndexed { buildIdx, build ->
        val change = build as? Build.Change ?: return@mapIndexed build
        val rawFrame = change.set["frame"] ?: return@mapIndexed build
        val frameObj: JsonObject = when (rawFrame) {
            is JsonObject -> rawFrame
            is JsonNull -> buildJsonObject {
                put("x", JsonNull)
                put("y", JsonNull)
                put("w", JsonNull)
                put("h", JsonNull)
            }
            else -> return@mapIndexed build
        }
        val showsActivePlace = buildIdx in aligned.shownAtActive
        val resetsPosition = movingPos && aligned.resetsPosition(buildIdx)
        val pinBothAxes = resetsPosition && showsActivePlace
        val keepsAligned = resetsPosition && !showsActivePlace
        fun translates(key: String): Boolean = when {
            key !in POSITION_KEYS -> moved(deltaByKey[key] ?: 0.0)
            keepsAligned -> false
            else -> pinBothAxes || moved(deltaByKey.getValue(key))
        }
        val touchesAnyKey = deltaByKey.keys.any { key ->
            if (!translates(key)) return@any false
            val v = frameObj[key]
            (v as? JsonPrimitive)?.doubleOrNull != null || v is JsonNull || (pinBothAxes && key in POSITION_KEYS)
        }
        if (!touchesAnyKey) return@mapIndexed build

        val atActivePlace = showsActivePlace || change.beat == activeBeat
        val newFrame = LinkedHashMap<String, JsonElement>()
        for ((k, v) in frameObj) {
            val d = deltaByKey[k] ?: 0.0
            val numeric = (v as? JsonPrimitive)?.doubleOrNull
            newFrame[k] = when {
                translates(k) && numeric != null -> JsonPrimitive(adjust(k, numeric, d))
                translates(k) && v is JsonNull -> JsonPrimitive(adjust(k, effectiveResetValue(k, atActivePlace), d))
                else -> v
            }
        }
        if (pinBothAxes) {
            for (axis in POSITION_KEYS) {
                if (axis !in newFrame) newFrame[axis] = JsonPrimitive(adjust(axis, effectiveResetValue(axis, atActivePlace), deltaByKey.getValue(axis)))
            }
        }
        change.withFrame(newFrame)
    }
    val offset = node.copy(frame = nextFrame, builds = nextBuilds)
    return if (movingPos) aligned.settle(offset) { axis -> adjust(axis, 0.0, deltaByKey.getValue(axis)) } else offset
}

/** Where the container aligns [node], because its frame has no position there. */
private class AlignedSteps(private val node: NodeSpec, activeBeat: Int) {

    /** The index of each `change` build, in the order they play. */
    private val changes = node.builds.indices.filter { node.builds[it] is Build.Change }.sortedBy { node.builds[it].beat }

    /** The `change` builds that leave the element aligned. */
    private val alignedAfter = changes.filterTo(HashSet()) { isAligned(JsonMergePatch.resolveNodeAfterBuild(node, it)) }

    /** Whether the stored frame of the element has no position, before any `change` build. */
    val onBase: Boolean = isAligned(node)

    /** Whether the first step shows the element aligned. */
    val onFirstStep: Boolean = isAligned(JsonMergePatch.resolveNodeAtBeat(node, 0))

    /** The `change` builds since the element got the aligned place that the active step shows. Empty when it shows a position. */
    val shownAtActive: Set<Int>

    /** Whether the active step shows the aligned place that the element has before any `change` build. */
    val activeShowsBase: Boolean

    init {
        val upToActive = changes.filter { node.builds[it].beat <= activeBeat }
        shownAtActive = upToActive.takeLastWhile { it in alignedAfter }.toSet()
        activeShowsBase = onBase && shownAtActive.size == upToActive.size
    }

    private fun isAligned(node: NodeSpec) = node.frame.explicitPosition == null

    /** Whether the `change` build at [index] resets the position, so the container aligns the element after it. */
    fun resetsPosition(index: Int): Boolean {
        if (index !in alignedAfter) return false
        val frame = (node.builds[index] as Build.Change).set["frame"]
        return frame is JsonNull || (frame is JsonObject && POSITION_KEYS.any { frame[it] is JsonNull })
    }

    /**
     * Corrects what each step of [offset], the moved [node], takes from the step before it, because
     * steps with a position move and aligned steps do not:
     * - A build that gives an aligned element only one coordinate leaves the other at zero, so it gets
     *   the coordinate that [fromZero] returns for that axis.
     * - A build that resets only one coordinate, because the other had no value, resets both.
     * - A motion path from an aligned place that did not move ends where its build now ends.
     * - A build that aligns to its path turns with a new rotation that it starts with.
     */
    fun settle(offset: NodeSpec, fromZero: (axis: String) -> Double): NodeSpec = changes.fold(offset) { result, index ->
        val was = JsonMergePatch.resolveNodeAfterBuild(node, index)
        val startsAligned = isAligned(JsonMergePatch.resolveNodeBeforeBuild(node, index))
        val now = JsonMergePatch.resolveNodeAfterBuild(result, index)
        val written = LinkedHashMap<String, JsonElement>()
        for (axis in POSITION_KEYS) {
            val value = now.coordinate(axis)
            when {
                index in alignedAfter ->
                    if (value != null && resetsPosition(index) && index !in shownAtActive) written[axis] = JsonNull
                startsAligned && was.coordinate(axis) == null -> {
                    val wanted = fromZero(axis)
                    if ((value ?: 0.0) != wanted) written[axis] = JsonPrimitive(wanted)
                }
            }
        }
        val settled = if (written.isEmpty()) result else result.withChange(index) { change ->
            change.withFrame((change.set["frame"] as? JsonObject).orEmpty() + written)
        }
        val keepsStart = startsAligned && isAligned(JsonMergePatch.resolveNodeBeforeBuild(settled, index))
        val ended = if (keepsStart && index !in alignedAfter) withMovedPathEnd(settled, index) else settled
        withTurnedPathEnd(ended, index)
    }

    /** [moved] with the path of the build at [index] ending as much further as the build itself does. */
    private fun withMovedPathEnd(moved: NodeSpec, index: Int): NodeSpec {
        val path = (moved.builds[index] as Build.Change).path?.let(MotionPath::parse) ?: return moved
        val was = JsonMergePatch.resolveNodeAfterBuild(node, index).frame.explicitPosition ?: return moved
        val now = JsonMergePatch.resolveNodeAfterBuild(moved, index).frame.explicitPosition ?: return moved
        val end = MotionPath.Point(path.end.x + now.x - was.x, path.end.y + now.y - was.y)
        val followed = MotionPathEditing.moveAnchor(path, MotionPathEditing.anchorIndexOf(path, path.segments.lastIndex), end) ?: return moved
        return moved.withChange(index) { change ->
            val aimed = if (change.alignToPath) change.withRotation(alignedEnd(moved, index, change, followed)) else change
            aimed.copy(path = followed.toSvg())
        }
    }

    /** [moved] with the end rotation of the build at [index] aimed again, when an earlier build now ends with another rotation. */
    private fun withTurnedPathEnd(moved: NodeSpec, index: Int): NodeSpec {
        val build = moved.builds[index] as Build.Change
        val path = build.path?.takeIf { build.alignToPath }?.let(MotionPath::parse) ?: return moved
        val end = alignedEnd(moved, index, build, path)
        return if (end == alignedEnd(node, index, build, path)) moved else moved.withChange(index) { it.withRotation(end) }
    }

    /** The rotation that [build], the one at [index] in [node], ends with on [path]. */
    private fun alignedEnd(node: NodeSpec, index: Int, build: Build.Change, path: MotionPath): Double =
        PathAlignment.alignedEndDeg(path, JsonMergePatch.resolveNodeBeforeBuild(node, index).rotation, build.alignOffset)
}

private fun NodeSpec.coordinate(axis: String): Double? = if (axis == "x") frame?.x else frame?.y

private fun NodeSpec.withChange(index: Int, edit: (Build.Change) -> Build.Change): NodeSpec =
    copy(builds = builds.toMutableList().also { it[index] = edit(it[index] as Build.Change) })

/** This build with [frame] as its `frame`, in the same place among the values that it sets. */
private fun Build.Change.withFrame(frame: Map<String, JsonElement>): Build.Change =
    copy(set = JsonObject(set + ("frame" to JsonObject(frame))))

private fun Build.Change.withRotation(degrees: Double): Build.Change =
    copy(set = JsonObject(set + ("rotation" to JsonPrimitive(round(degrees * 100.0) / 100.0))))
