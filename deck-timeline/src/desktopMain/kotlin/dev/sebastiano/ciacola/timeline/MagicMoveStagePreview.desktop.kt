package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.vector.PathParser
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.MatchedPair
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.sim.SvgPathTokens
import kotlin.math.abs

/**
 * Where one travelling element starts and ends on the stage, in stage units, and its own path.
 *
 * [start] and [end] are the element's centres as the renderer lays them out: they come from the
 * matched pair's document transforms, so nested containers and flow layout are included. A raw
 * `frame` would place a nested or flowed element in the wrong spot. A side that no slide sets, such
 * as the height of a text box, comes from the size the stage measured, as in the path editor.
 *
 * There is no preview when only layout knows where the element starts or ends ([MatchedPair.hasKnownPlaces]).
 */
internal data class MagicMoveStagePreview(val start: Offset, val end: Offset, val pathData: String?)

internal fun magicMoveStagePreview(
    doc: DeckDocument,
    themeName: String?,
    ref: DocumentTimelineTrackRef.TransitionTrackBar,
    stageSize: (MatchedPair) -> Size? = { null },
): MagicMoveStagePreview? {
    val pair = MagicMovePathPresets.pair(doc, ref.fromSlideId, ref.toSlideId, ref.nodeId)?.takeIf { it.hasKnownPlaces } ?: return null
    val fromFrame = pair.fromNode.frame
    val toFrame = pair.toNode.frame
    val s = pair.fromAffine.mapPoint((fromFrame?.w ?: 0.0) / 2, (fromFrame?.h ?: 0.0) / 2)
    val e = pair.toAffine.mapPoint((toFrame?.w ?: 0.0) / 2, (toFrame?.h ?: 0.0) / 2)
    val open = pair.openSides(stageSize)
    val dx = open.width?.let { (it - (fromFrame?.w ?: 0.0)) / 2 } ?: 0.0
    val dy = open.height?.let { (it - (fromFrame?.h ?: 0.0)) / 2 } ?: 0.0
    val path = MagicMoveElementEdits.effectiveTransition(doc, themeName, ref.fromSlideId)
        ?.elements?.get(ref.nodeId)?.path?.takeIf { it.isNotBlank() }
    return MagicMoveStagePreview(Offset((s.x + dx).toFloat(), (s.y + dy).toFloat()), Offset((e.x + dx).toFloat(), (e.y + dy).toFloat()), path)
}

/**
 * How the renderer bends a straight Magic Move onto its own path: at progress `p` (a fraction of
 * the path's arc length) the element sits at `start + (end - start)·p + path(p) - pathEnd·p`. So
 * it always starts and lands where the slides place it, even when the path's end no longer reaches
 * the destination. The preview line and the stage editor both use this, so neither drifts from
 * playback. Returns `null` when the path cannot be parsed or has no length: the element moves
 * straight then.
 */
internal class MagicMoveTrajectory private constructor(
    private val measure: PathMeasure,
    private val length: Float,
    private val origin: Offset,
    /** The path's own end, relative to its start. */
    val pathEnd: Offset,
) {
    /** Where the element sits at progress [p], relative to its start, for a move by [chord]. */
    fun at(p: Float, chord: Offset): Offset {
        val along = measure.getPosition(length * p) - origin
        return chord * p + along - pathEnd * p
    }

    /** The arc-length fraction (`0..1`) of the path at which [prefix] (the path up to a point) ends. */
    fun fractionOf(prefix: String): Float {
        val part = parse(prefix) ?: return 0f
        return (part.length / length).coerceIn(0f, 1f)
    }

    companion object {
        private class Measured(val measure: PathMeasure, val length: Float)

        private fun parse(pathData: String): Measured? {
            val source = runCatching { PathParser().parsePathString(SvgPathTokens.spaced(pathData)).toPath() }.getOrNull() ?: return null
            val measure = PathMeasure().apply { setPath(source, false) }
            return Measured(measure, measure.length)
        }

        fun of(pathData: String): MagicMoveTrajectory? {
            val m = parse(pathData) ?: return null
            if (!m.length.isFinite() || m.length <= 0f) return null
            val origin = m.measure.getPosition(0f)
            return MagicMoveTrajectory(m.measure, m.length, origin, m.measure.getPosition(m.length) - origin)
        }
    }
}

/**
 * The trajectory the renderer plays for [pathData], in canvas pixels, sampled by arc length (see
 * [MagicMoveTrajectory]). Returns `null` when the path cannot be parsed, so the caller draws a
 * straight line, as the runtime moves straight.
 */
internal fun stagePathFrom(
    pathData: String,
    start: Offset,
    end: Offset,
    scaleX: Float,
    scaleY: Float,
    samples: Int = 64,
): Path? {
    val trajectory = MagicMoveTrajectory.of(pathData) ?: return null
    val chord = end - start
    return Path().apply {
        for (i in 0..samples) {
            val p = i.toFloat() / samples
            val at = start + trajectory.at(p, chord)
            if (i == 0) moveTo(at.x * scaleX, at.y * scaleY) else lineTo(at.x * scaleX, at.y * scaleY)
        }
    }
}

/**
 * [path] as the renderer plays it for a move by [chord]: every point is moved by the same
 * correction playback applies at its arc-length fraction ([MagicMoveTrajectory]). Anchors then sit
 * exactly where the element passes, straight segments stay exact, and the end lands on [chord]. A
 * path whose end already reaches [chord] needs no correction and comes back unchanged.
 *
 * The stage editor edits this version, and each edit writes it back, so after the first edit the
 * stored path and playback agree exactly.
 */
internal fun normalizeMagicMovePath(path: MotionPath, chord: MotionPath.Point): MotionPath {
    val end = path.end
    if (abs(end.x - chord.x) < 1e-6 && abs(end.y - chord.y) < 1e-6) return path
    val trajectory = MagicMoveTrajectory.of(path.toSvg()) ?: return path
    // The correction at fraction s is (chord - pathEnd)·s, as in MagicMoveTrajectory.at.
    val dx = chord.x - trajectory.pathEnd.x
    val dy = chord.y - trajectory.pathEnd.y
    fun shift(p: MotionPath.Point, s: Double) = MotionPath.Point(p.x + dx * s, p.y + dy * s)
    val fractions = path.segments.indices.map { i ->
        if (i == path.segments.lastIndex) 1.0 else trajectory.fractionOf(MotionPath.of(path.segments.take(i + 1)).toSvg()).toDouble()
    }
    val out = path.segments.mapIndexed { i, seg ->
        val s0 = if (i == 0) 0.0 else fractions[i - 1]
        val s1 = fractions[i]
        when (seg) {
            is MotionPath.Segment.Move -> MotionPath.Segment.Move(shift(seg.end, s1))
            is MotionPath.Segment.Line -> MotionPath.Segment.Line(shift(seg.end, s1))
            is MotionPath.Segment.Arc -> seg.copy(end = shift(seg.end, s1))
            // A control moves with the anchor it belongs to; a quadratic one, with both halfway.
            is MotionPath.Segment.Quad -> MotionPath.Segment.Quad(shift(seg.c, (s0 + s1) / 2), shift(seg.end, s1))
            is MotionPath.Segment.Cubic -> MotionPath.Segment.Cubic(shift(seg.c1, s0), shift(seg.c2, s1), shift(seg.end, s1))
        }
    }
    // The end lands on the destination exactly, without float drift from the measure.
    val last = out.last()
    val fixed = when (last) {
        is MotionPath.Segment.Move -> last.copy(end = chord)
        is MotionPath.Segment.Line -> last.copy(end = chord)
        is MotionPath.Segment.Arc -> last.copy(end = chord)
        is MotionPath.Segment.Quad -> last.copy(end = chord)
        is MotionPath.Segment.Cubic -> last.copy(end = chord)
    }
    return MotionPath.of(out.dropLast(1) + fixed)
}
