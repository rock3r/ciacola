package dev.sebastiano.ciacola.document.render

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Where a sample of the motion audit is: at rest before the motion, in it, or at rest after it. */
internal enum class SamplePlace { Before, During, After }

/** One look at an element. [onGrid] is true for the samples that are one frame apart. */
internal class PoseSample(
    val timeMs: Float,
    val pose: MotionPose,
    val place: SamplePlace,
    val onGrid: Boolean = false,
)

/** One element in one segment, as [checkSeries] reads it. */
internal class PoseSeries(
    val samples: List<PoseSample>,
    val segmentMs: Float,
    /**
     * False when the samples have only the ends of the segment, for an element that nothing moves in it. Then
     * only the two seams are compared.
     */
    val isSampledThroughout: Boolean,
    /** False when the audit cannot see what shows, for example a text that comes in letter by letter. */
    val measuresVisibility: Boolean,
    /** Times when a cut is meant. */
    val cuts: List<ClosedFloatingPointRange<Float>>,
    /** Times when an emphasis plays, which may shake the element on purpose. */
    val shakes: List<ClosedFloatingPointRange<Float>>,
    /** The pose at any time in the segment. */
    val poseAt: (Float) -> MotionPose,
)

/** One fault in a [PoseSeries]. */
internal class SeriesFault(val kind: MotionFaultKind, val place: MotionFaultPlace, val timeMs: Float, val size: Double)

/**
 * Finds the faults of one element in one segment.
 *
 * A jump is a true break in the motion, not only a fast frame. Between two frames that differ a lot, the
 * check halves the time again and again. A fast but smooth motion gets small in a small enough time, and a
 * break stays as large as it was. The break counts when it is also larger than what the element does in one
 * frame close to it, because the eye does not see a small break in a fast motion.
 */
internal fun checkSeries(series: PoseSeries): List<SeriesFault> {
    val samples = series.samples
    samples.firstOrNull { !it.pose.isUsable }?.let {
        return listOf(SeriesFault(MotionFaultKind.NotANumber, placeAt(series, it.timeMs), it.timeMs, 0.0))
    }
    val steps = ArrayList<StepBetween>(samples.size)
    for (i in 1 until samples.size) {
        val a = samples[i - 1]
        val b = samples[i]
        if (!series.isSampledThroughout && a.place == SamplePlace.During && b.place == SamplePlace.During) continue
        steps += stepBetween(series, a, b)
    }
    val faults = ArrayList<SeriesFault>()
    var lastFaulty = -1
    for ((index, step) in steps.withIndex()) {
        val found = step.broken ?: continue
        if (series.cuts.any { found.timeMs in it }) continue
        // An element that leaves its place just before the end of a build and is back at the end has one fault.
        if (step.isShort && lastFaulty == index - 1 && lastFaulty >= 0) continue
        var usualMove = step.smoothMove
        var usualFade = step.smoothFade
        for (near in framesAround(steps, index)) {
            usualMove = max(usualMove, near.smoothMove)
            usualFade = max(usualFade, near.smoothFade)
        }
        val known = faults.size
        val place = when {
            step.from.place == SamplePlace.Before -> MotionFaultPlace.FirstFrame
            step.to.place == SamplePlace.After -> MotionFaultPlace.LastFrame
            else -> placeAt(series, found.timeMs)
        }
        val change = found.change
        if (change.move >= MIN_JUMP_PX && change.move > usualMove * SUDDEN_FACTOR) {
            faults += SeriesFault(MotionFaultKind.Jump, place, found.timeMs, change.move)
        } else if (abs(change.fade) >= MIN_POP && abs(change.fade) > usualFade * SUDDEN_FACTOR) {
            val kind = if (change.fade > 0) MotionFaultKind.PopIn else MotionFaultKind.PopOut
            faults += SeriesFault(kind, place, found.timeMs, abs(change.fade))
        }
        if (faults.size > known) lastFaulty = index
    }
    if (series.isSampledThroughout) findDoubleReversal(series, faults)?.let { faults += it }
    return faults
}

/** The steps close to the one at [index], on both sides. Short ones do not count, because they are not a frame. */
private fun framesAround(steps: List<StepBetween>, index: Int): List<StepBetween> {
    val before = (index - 1 downTo 0).asSequence().map { steps[it] }.filterNot { it.isShort }.take(NEIGHBOUR_FRAMES)
    val after = (index + 1..steps.lastIndex).asSequence().map { steps[it] }.filterNot { it.isShort }.take(NEIGHBOUR_FRAMES)
    return (before + after).toList()
}

private fun placeAt(series: PoseSeries, timeMs: Float): MotionFaultPlace = when {
    timeMs <= EDGE_MS -> MotionFaultPlace.FirstFrame
    timeMs >= series.segmentMs - EDGE_MS -> MotionFaultPlace.LastFrame
    else -> MotionFaultPlace.During
}

/** What changes from one pose to the next: [move] in stage pixels, [fade] as a share of the whole, up or down. */
private class PoseChange(val move: Double, val fade: Double) {
    /** 1 or more when one of the two is large enough to report. */
    val weight: Double get() = max(move / MIN_JUMP_PX, abs(fade) / MIN_POP)

    companion object {
        val None = PoseChange(0.0, 0.0)
    }
}

/** A break in the motion, and the first time after it. */
private class Break(val change: PoseChange, val timeMs: Float)

/** Two samples next to each other. The smooth parts are what is left without the break, for one frame of time. */
private class StepBetween(
    val from: PoseSample,
    val to: PoseSample,
    val broken: Break?,
    val smoothMove: Double,
    val smoothFade: Double,
) {
    /**
     * True for the step from just before the end of a build to its end. It is far shorter than a frame, so a
     * tiny move in it would look very fast.
     */
    val isShort: Boolean get() = from.place == to.place && to.timeMs - from.timeMs < EDGE_MS
}

private fun stepBetween(series: PoseSeries, a: PoseSample, b: PoseSample): StepBetween {
    val whole = changeBetween(series, a.pose, b.pose)
    val isSeam = a.place != b.place
    val broken = when {
        whole.weight < 1.0 -> null
        isSeam -> Break(whole, b.timeMs)
        else -> findBreak(series, a.timeMs, a.pose, b.timeMs, b.pose, whole)
    }
    if (isSeam || b.timeMs - a.timeMs < EDGE_MS) return StepBetween(a, b, broken, 0.0, 0.0)
    val perFrame = AUDIT_FRAME_MS / (b.timeMs - a.timeMs)
    return StepBetween(
        from = a,
        to = b,
        broken = broken,
        smoothMove = (whole.move - (broken?.change?.move ?: 0.0)).coerceAtLeast(0.0) * perFrame,
        smoothFade = (abs(whole.fade) - abs(broken?.change?.fade ?: 0.0)).coerceAtLeast(0.0) * perFrame,
    )
}

/** The largest break between two times, or `null` when the motion between them is smooth. */
private fun findBreak(series: PoseSeries, aMs: Float, a: MotionPose, bMs: Float, b: MotionPose, whole: PoseChange): Break? {
    if (whole.weight < 1.0) return null
    if (bMs - aMs <= BREAK_MS) return Break(whole, bMs)
    val midMs = aMs + (bMs - aMs) / 2f
    // Late in a very long step, two Float times next to each other are further apart than BREAK_MS.
    if (midMs <= aMs || midMs >= bMs) return Break(whole, bMs)
    val mid = series.poseAt(midMs)
    val first = findBreak(series, aMs, a, midMs, mid, changeBetween(series, a, mid))
    val second = findBreak(series, midMs, mid, bMs, b, changeBetween(series, mid, b))
    if (first == null) return second
    if (second == null) return first
    return if (first.change.weight >= second.change.weight) first else second
}

private fun changeBetween(series: PoseSeries, a: MotionPose, b: MotionPose): PoseChange {
    if (!a.isUsable || !b.isUsable) return PoseChange.None
    // Nobody sees an element move while it is hidden.
    val move = if (min(a.visibility, b.visibility) < SEEN) 0.0 else a.distanceTo(b)
    val fade = if (series.measuresVisibility) b.visibility - a.visibility else 0.0
    return PoseChange(move, fade)
}

/**
 * The first place where a corner turns back twice in three frames: forward, back and forward again. No
 * motion that eases does this. An emphasis may do it on purpose, so its time does not count.
 */
private fun findDoubleReversal(series: PoseSeries, known: List<SeriesFault>): SeriesFault? {
    val frames = series.samples.filter { it.onGrid }
    for (i in 3 until frames.size) {
        val window = frames.subList(i - 3, i + 1)
        val times = window.first().timeMs..window.last().timeMs
        if (window.any { it.pose.visibility < SEEN }) continue
        if ((series.shakes + series.cuts).any { it.start <= times.endInclusive && it.endInclusive >= times.start }) continue
        if (known.any { it.timeMs in times }) continue
        val scale = window.maxOf { it.pose.stageScale }
        for (corner in 0 until window[0].pose.corners.size step 2) {
            val x = DoubleArray(3) { (window[it + 1].pose.corners[corner] - window[it].pose.corners[corner]) * scale }
            val y = DoubleArray(3) { (window[it + 1].pose.corners[corner + 1] - window[it].pose.corners[corner + 1]) * scale }
            val lengths = DoubleArray(3) { hypot(x[it], y[it]) }
            if (lengths.any { it < MIN_REVERSAL_PX }) continue
            val turnsBack = (1..2).all { (x[it - 1] * x[it] + y[it - 1] * y[it]) / (lengths[it - 1] * lengths[it]) < REVERSAL_COS }
            if (turnsBack) {
                return SeriesFault(MotionFaultKind.DoubleReversal, MotionFaultPlace.During, window[1].timeMs, lengths.max())
            }
        }
    }
    return null
}

/** One frame at 60 frames a second. */
internal const val AUDIT_FRAME_MS: Float = 1000f / 60f

/** The smallest jump to report, in stage pixels. Springs and rounded paths may end up to 2 pixels off. */
private const val MIN_JUMP_PX = 3.0

/** The smallest change of visibility to report. */
private const val MIN_POP = 0.15

/** Below this, an element is too faint for its place to matter. */
private const val SEEN = 0.1

/** How many frames on each side say how fast the element moves. */
private const val NEIGHBOUR_FRAMES = 4

/** A break has to be this much larger than one frame of the motion around it. */
private const val SUDDEN_FACTOR = 1.5

/** The time in which a smooth motion is small: 3 pixels in it are 1,600 pixels in one frame. */
internal const val BREAK_MS = 1f / 32f

/** A fault this close to the start or the end of a segment is on its first or last frame. */
private const val EDGE_MS = 1f

/** The smallest step that counts as a move for a double reversal. */
private const val MIN_REVERSAL_PX = 2.0

/** Two steps go in opposite directions when the cosine of their angle is below this. */
private const val REVERSAL_COS = -0.5
