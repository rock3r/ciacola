package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.CrossSlideGeometry
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DecomposedTransform
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.explicitPosition
import dev.sebastiano.ciacola.document.layoutFrameHeight
import dev.sebastiano.ciacola.document.parseBoxAlignment
import dev.sebastiano.ciacola.effects.v2.LayerState
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The live motion blur of one element or slide at one moment, in the space of its parent. The blur
 * covers a straight line of ([dx], [dy]) with the element in the middle.
 *
 * It comes only from the time in the segment, never from the frame drawn before. So scrubbing, backward
 * play and a video show the same picture for the same moment.
 */
@Immutable
internal data class MotionSmear(
    val dx: Float,
    val dy: Float,
    /** Holds all that the element draws, without the blur. `null` when that is not known. */
    val bounds: Rect? = null,
    /** Set for a whole slide: the slide itself, whose edges stay sharp and solid. */
    val slide: Rect? = null,
) {
    companion object {
        /** A shorter way than this, in stage pixels, is not blurred at all. */
        const val MIN_LENGTH: Float = 1f

        /** From [MIN_LENGTH] to this length the blur grows from nothing, so that it never appears at once. */
        const val FULL_LENGTH: Float = 3f

        /** The longest blur. With more, the few samples of the blur would show as separate copies. */
        const val MAX_LENGTH: Float = 32f

        /**
         * The blur of a box with these corners (`x, y` of each, see [layerCorners]) half a shutter time
         * [before] now, [now], and half a shutter time [after]. `null` when it is too slow to blur.
         *
         * Only the way that all corners go together counts: a box that turns or grows on the spot has no
         * blur. The shorter of the two halves counts, twice. So the blur starts and ends at nothing with
         * the move, and a jump (a cut, a held step, a loop that starts again) does not look like speed.
         *
         * [lengthOnStage] is how long a way in the space of the corners is on the stage: a container that
         * is scaled makes it longer or shorter.
         */
        fun of(
            before: DoubleArray,
            now: DoubleArray,
            after: DoubleArray,
            bounds: Rect? = null,
            slide: Rect? = null,
            lengthOnStage: (x: Double, y: Double) -> Double = ::hypot,
        ): MotionSmear? {
            val inX = sharedWay(before, now, 0)
            val inY = sharedWay(before, now, 1)
            val outX = sharedWay(now, after, 0)
            val outY = sharedWay(now, after, 1)
            // Not `<=`, so that a number that is not usable also ends here.
            if (!(inX * outX + inY * outY > 0.0)) return null
            val isInShorter = hypot(inX, inY) < hypot(outX, outY)
            val x = if (isInShorter) inX else outX
            val y = if (isInShorter) inY else outY
            val length = (2 * lengthOnStage(x, y)).toFloat()
            if (!(length > MIN_LENGTH) || !length.isFinite()) return null
            val grown = ((length - MIN_LENGTH) / (FULL_LENGTH - MIN_LENGTH)).coerceAtMost(1f)
            val drawn = min(length * grown, MAX_LENGTH)
            // The corners are only half a shutter time away from now.
            val scale = 2 * drawn / length
            return MotionSmear((x * scale).toFloat(), (y * scale).toFloat(), bounds, slide)
        }

        /** How far all corners go along one [axis] (0 is x, 1 is y): 0 when they go different ways. */
        private fun sharedWay(from: DoubleArray, to: DoubleArray, axis: Int): Double {
            var shared = to[axis] - from[axis]
            for (i in axis until from.size step 2) {
                val way = to[i] - from[i]
                if (way * shared <= 0.0) return 0.0
                if (abs(way) < abs(shared)) shared = way
            }
            return shared
        }
    }
}

/** This clock [offsetMs] earlier or later, inside the same segment. A resting clock does not move. */
internal fun DeckClock.near(offsetMs: Float): DeckClock =
    if (isResting) this else copy(t = (t + offsetMs).coerceIn(0f, max(effMs, 0f)))

/** This hold [offsetMs] earlier or later, but not before it began. */
internal fun HeldLoop.near(offsetMs: Float): HeldLoop =
    copy(timeMs = max(timeMs + offsetMs, min(timeMs, plan.segmentMs.toFloat())))

/** The stack that holds an element, as far as it decides where an element without a position goes. */
@Immutable
internal data class StackPlaces(val size: IntSize, val defaultAlign: String?, val layoutDirection: LayoutDirection) {
    /** The place of [node], which has this [nodeSize]. */
    fun placeOf(node: NodeSpec, nodeSize: IntSize): Vec2 {
        val position = node.frame.explicitPosition
        if (position != null) return position
        val aligned = parseBoxAlignment(node.align ?: defaultAlign).align(nodeSize, size, layoutDirection)
        return Vec2(aligned.x.toDouble(), aligned.y.toDouble())
    }

    fun placeOf(blend: PlacementBlend, nodeSize: IntSize): Vec2 =
        Vec2(blend.lerp { placeOf(it, nodeSize).x }, blend.lerp { placeOf(it, nodeSize).y })
}

/**
 * Where the parent puts the element, before its own transform. [measured] is its size where the frame has
 * none. The place counts only when the element is [placedByFrame]: a row or a column places it elsewhere.
 * `null` when it is not known here, and then it does not move in this segment: [stack] is known as soon as
 * the element goes from or to an alignment.
 */
internal fun EvaluatedNodeFrame.placeInParent(measured: Size, placedByFrame: Boolean, stack: StackPlaces?): Vec2? {
    if (!placedByFrame) return null
    val size = IntSize(widthIn(measured).roundToInt(), heightIn(measured).roundToInt())
    val blend = placementBlend ?: return stack?.placeOf(resolvedNode, size) ?: resolvedNode.frame.explicitPosition
    return stack?.placeOf(blend, size)
}

private fun EvaluatedNodeFrame.widthIn(measured: Size): Double = resolvedNode.frame?.w ?: measured.width.toDouble()

private fun EvaluatedNodeFrame.heightIn(measured: Size): Double = resolvedNode.layoutFrameHeight ?: measured.height.toDouble()

/** The corners of the element in its parent. See [placeInParent] for the parameters. */
internal fun EvaluatedNodeFrame.cornersInParent(measured: Size, placedByFrame: Boolean, stack: StackPlaces? = null): DoubleArray {
    val node = resolvedNode
    val position = placeInParent(measured, placedByFrame, stack)
    val w = widthIn(measured)
    val h = heightIn(measured)
    return layerCorners(
        w = w,
        h = h,
        layer = layerState,
        place = CrossSlideGeometry.nodeLocalTransform(node, x = position?.x ?: 0.0, y = position?.y ?: 0.0, w = w, h = h),
        deltaX = motionPathDelta.x.toDouble(),
        deltaY = motionPathDelta.y.toDouble(),
    )
}

/** A way inside this element, as its parent sees it: turned and scaled with the element. */
internal fun EvaluatedNodeFrame.wayInParent(x: Double, y: Double): Vec2 {
    // The build of a loupe moves its lens, not its children.
    val layer = if (resolvedNode.kind == NodeKind.Loupe) LayerState.Identity else layerState
    val box = layerCorners(PROBE_PX, PROBE_PX, layer, CrossSlideGeometry.nodeLocalTransform(resolvedNode, x = 0.0, y = 0.0, w = PROBE_PX, h = PROBE_PX))
    return Vec2(
        x = (x * (box[2] - box[0]) + y * (box[6] - box[0])) / PROBE_PX,
        y = (x * (box[3] - box[1]) + y * (box[7] - box[1])) / PROBE_PX,
    )
}

private const val PROBE_PX = 100.0

/** The corners of a [size] box that a Magic Move draws with this transform, [dx] and [dy] further. */
internal fun DecomposedTransform.cornersOf(size: Size, dx: Float, dy: Float): DoubleArray =
    layerCorners(size.width.toDouble(), size.height.toDouble(), LayerState.Identity, toAffine(), dx.toDouble(), dy.toDouble())

/** The blur of a whole slide of [size] that a transition moves. A slide that turns has none. */
internal fun slideSmear(before: LayerState, now: LayerState, after: LayerState, size: Size): MotionSmear? {
    if (listOf(before, now, after).any { it.rotationX != 0f || it.rotationY != 0f || it.rotationZ != 0f || it.perspective != null }) return null
    fun corners(layer: LayerState) = layerCorners(size.width.toDouble(), size.height.toDouble(), layer, Affine2D.Identity)
    val drawn = corners(now)
    return MotionSmear.of(corners(before), drawn, corners(after), slide = drawn.cornerBox())
}

/** The box around corners. */
internal fun DoubleArray.cornerBox(): Rect {
    var left = Double.POSITIVE_INFINITY
    var top = Double.POSITIVE_INFINITY
    var right = Double.NEGATIVE_INFINITY
    var bottom = Double.NEGATIVE_INFINITY
    for (i in indices step 2) {
        left = min(left, this[i])
        right = max(right, this[i])
        top = min(top, this[i + 1])
        bottom = max(bottom, this[i + 1])
    }
    return Rect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
}
