package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.effects.v2.EffectClip
import dev.sebastiano.ciacola.effects.v2.LayerState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Where an element is and how much of it shows at one time, for the motion audit.
 *
 * The corners say everything about place: an element that moves, turns or grows moves its corners, and a
 * turn of 360 degrees puts them back where they were.
 */
internal class MotionPose(
    /** `x, y` of the four corners in the parent's space, going round the box. */
    val corners: DoubleArray,
    /** How many stage pixels one unit of the parent's space takes. */
    val stageScale: Double,
    /** How much of the element shows, from 0 (nothing) to 1: opacity, clips, drawn length, size and stage edges. */
    val visibility: Double,
) {
    /** The renderer draws with 32-bit numbers, so a number that is too large for them is not usable either. */
    val isUsable: Boolean =
        corners.all { it.toFloat().isFinite() } && stageScale.toFloat().isFinite() && visibility.isFinite()

    /** The longest way that one corner goes from this pose to [other], in stage pixels. */
    fun distanceTo(other: MotionPose): Double {
        var longest = 0.0
        for (i in corners.indices step 2) {
            longest = max(longest, hypot(other.corners[i] - corners[i], other.corners[i + 1] - corners[i + 1]))
        }
        return longest * max(stageScale, other.stageScale)
    }
}

/** The corners of a [w] x [h] box, moved by [layer] inside the element and then by [place], in the space of [place]. */
internal fun layerCorners(w: Double, h: Double, layer: LayerState, place: Affine2D, deltaX: Double = 0.0, deltaY: Double = 0.0): DoubleArray {
    val pivotX = layer.transformOrigin.pivotFractionX * w
    val pivotY = layer.transformOrigin.pivotFractionY * h
    val angle = layer.rotationZ * PI / 180.0
    val cosZ = cos(angle)
    val sinZ = sin(angle)
    // A flat layer that turns around its x or y axis looks shorter. The camera's perspective is left out.
    val turnX = layer.scaleX * cos(layer.rotationY * PI / 180.0)
    val turnY = layer.scaleY * cos(layer.rotationX * PI / 180.0)
    val homography = layer.perspective?.homography(layer.translationX, layer.translationY)
    val out = DoubleArray(CORNER_X.size * 2)
    for (i in CORNER_X.indices) {
        val dx = (CORNER_X[i] * w - pivotX) * turnX
        val dy = (CORNER_Y[i] * h - pivotY) * turnY
        val rx = dx * cosZ - dy * sinZ
        val ry = dx * sinZ + dy * cosZ
        val x: Double
        val y: Double
        if (homography != null) {
            val depth = homography[6] * rx + homography[7] * ry + homography[8]
            x = (homography[0] * rx + homography[1] * ry + homography[2]) / depth
            y = (homography[3] * rx + homography[4] * ry + homography[5]) / depth
        } else {
            x = rx + layer.translationX
            y = ry + layer.translationY
        }
        val point = place.mapPoint(pivotX + x, pivotY + y)
        out[i * 2] = point.x + deltaX
        out[i * 2 + 1] = point.y + deltaY
    }
    return out
}

/**
 * How much of a [w] x [h] element [layer] shows, from 0 to 1: its opacity, its clip, and its size when it is
 * drawn smaller. An element that grows out of a point is as good as hidden when it starts, also without a fade.
 */
internal fun layerVisibility(layer: LayerState, w: Double, h: Double): Double {
    var share = layer.alpha.toDouble().clampShare()
    for (shape in layer.clip.shapes) share *= shapeShare(shape)
    layer.clip.restBounds?.let { rest ->
        share *= axisOverlap(layer.translationX.toDouble(), w, -rest.padLeft.toDouble(), w + rest.padRight)
        share *= axisOverlap(layer.translationY.toDouble(), h, -rest.padTop.toDouble(), h + rest.padBottom)
    }
    val tiltX = layer.rotationX + (layer.perspective?.rotationX ?: 0f)
    val tiltY = layer.rotationY + (layer.perspective?.rotationY ?: 0f)
    var facing = abs(cos(tiltX * PI / 180.0) * cos(tiltY * PI / 180.0))
    layer.perspective?.outer?.let { facing *= abs(cos(it.rotationX * PI / 180.0) * cos(it.rotationY * PI / 180.0)) }
    val area = abs(layer.scaleX.toDouble() * layer.scaleY.toDouble()) * facing
    return share * sqrt(area).clampShare()
}

/** How much of the box around [corners] is inside a [stageW] x [stageH] stage, from 0 to 1. */
internal fun stageShare(corners: DoubleArray, stageW: Double, stageH: Double): Double {
    var left = Double.POSITIVE_INFINITY
    var top = Double.POSITIVE_INFINITY
    var right = Double.NEGATIVE_INFINITY
    var bottom = Double.NEGATIVE_INFINITY
    for (i in corners.indices step 2) {
        left = min(left, corners[i])
        right = max(right, corners[i])
        top = min(top, corners[i + 1])
        bottom = max(bottom, corners[i + 1])
    }
    return axisOverlap(left, right - left, 0.0, stageW) * axisOverlap(top, bottom - top, 0.0, stageH)
}

/** [corners] mapped by [transform]. */
internal fun mapCorners(corners: DoubleArray, transform: Affine2D): DoubleArray {
    val out = DoubleArray(corners.size)
    for (i in corners.indices step 2) {
        val point = transform.mapPoint(corners[i], corners[i + 1])
        out[i] = point.x
        out[i + 1] = point.y
    }
    return out
}

/** The number of units that one unit covers after this transform, whatever its direction. */
internal fun Affine2D.averageScale(): Double = sqrt(abs(a * d - b * c))

private fun shapeShare(shape: EffectClip.Shaped): Double = when (shape) {
    is EffectClip.Wipe -> shape.revealFraction.toDouble().clampShare()
    is EffectClip.Iris -> shape.radiusFraction.toDouble().clampShare().let { if (shape.keepInside) it else 1.0 - it }
    is EffectClip.Mask -> shape.fraction.toDouble().clampShare().let { if (shape.keepInside) it else 1.0 - it }
}

/** The part of a line of [length] from [start] that is between [low] and [high]. A line longer than that can fill it. */
private fun axisOverlap(start: Double, length: Double, low: Double, high: Double): Double {
    val end = start + length
    // A straight line has no height, but it still shows.
    if (length < 1.0) return if (end >= low && start <= high) 1.0 else 0.0
    return ((min(end, high) - max(start, low)) / min(length, high - low)).clampShare()
}

/** Keeps a value that is not a number, so the audit can report it. */
private fun Double.clampShare(): Double = if (isNaN()) this else coerceIn(0.0, 1.0)

private val CORNER_X = doubleArrayOf(0.0, 1.0, 1.0, 0.0)
private val CORNER_Y = doubleArrayOf(0.0, 0.0, 1.0, 1.0)
