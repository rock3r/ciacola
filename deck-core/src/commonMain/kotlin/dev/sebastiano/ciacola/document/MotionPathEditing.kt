package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.document.MotionPath.Point
import dev.sebastiano.ciacola.document.MotionPath.Segment
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Pure editing operations on a [MotionPath], for Studio's path handles on the stage. See
 * `docs/MOTION-PATH-EDITING.md` for the behaviour each one follows.
 *
 * Points are addressed by their handle index ([MotionPath.handles]). The start of the path is the
 * node itself and is never edited here. Arcs stay read-only apart from their end point. Every
 * operation returns `null` when it does not apply, so a caller can leave the document untouched.
 *
 * During a drag, pass the path as it was when the gesture began, on every event, never the path the
 * previous event wrote. The Shift direction, the smooth mirror and the controls an anchor carries
 * then come from the path the author grabbed, and the result depends only on where the pointer is.
 */
object MotionPathEditing {

    /** Where a handle index sits: the segment and the point inside it (`0` is the first control). */
    data class Location(val segmentIndex: Int, val local: Int)

    /** The point on a segment nearest to a probe, with its distance (in path units). */
    data class Nearest(val segmentIndex: Int, val t: Double, val point: Point, val distance: Double)

    /** Two directions count as one line when they differ from a straight angle by at most this. */
    private const val SMOOTH_TOLERANCE_DEG = 2.0

    private const val NEAREST_SAMPLES = 64

    /** A corner's estimated split fraction stays in this range, so its join never stretches a control wildly. */
    private const val MIN_SPLIT_FRACTION = 0.1

    /** A smooth point's split fraction may stretch an outer control this many times more than the chord share does. */
    private const val MAX_EXTRA_STRETCH = 3.0

    /** Below this, a recovered split fraction is degenerate (a control sits on its anchor). */
    private const val SPLIT_FRACTION_EPSILON = 1e-9

    fun locate(path: MotionPath, handleIndex: Int): Location? {
        var base = 0
        for ((si, seg) in path.segments.withIndex()) {
            val count = MotionPath.pointCount(seg)
            if (handleIndex in base until base + count) return Location(si, handleIndex - base)
            base += count
        }
        return null
    }

    /** The handle index of the anchor that ends segment [segmentIndex]. */
    fun anchorIndexOf(path: MotionPath, segmentIndex: Int): Int =
        path.segments.take(segmentIndex + 1).sumOf { MotionPath.pointCount(it) } - 1

    /** The start point of segment [segmentIndex]: the end of the one before, or the origin. */
    fun startOf(path: MotionPath, segmentIndex: Int): Point =
        if (segmentIndex <= 0) Point(0.0, 0.0) else path.segments[segmentIndex - 1].end

    /**
     * Moves the anchor at [handleIndex] to [to]. Its own controls (the incoming segment's second
     * control and the outgoing segment's first control) move with it, so the curve keeps its shape
     * around the point, as in Keynote and PowerPoint. A quadratic control is shared by two anchors
     * and stays put.
     */
    fun moveAnchor(path: MotionPath, handleIndex: Int, to: Point): MotionPath? {
        val loc = locate(path, handleIndex) ?: return null
        val seg = path.segments[loc.segmentIndex]
        if (loc.local != MotionPath.pointCount(seg) - 1 || isOrigin(loc, seg)) return null
        val d = to - seg.end
        val out = path.segments.toMutableList()
        out[loc.segmentIndex] = when (seg) {
            is Segment.Move -> seg.copy(end = to)
            is Segment.Line -> seg.copy(end = to)
            is Segment.Arc -> seg.copy(end = to)
            is Segment.Quad -> seg.copy(end = to)
            is Segment.Cubic -> seg.copy(c2 = seg.c2 + d, end = to)
        }
        val next = out.getOrNull(loc.segmentIndex + 1)
        if (next is Segment.Cubic) out[loc.segmentIndex + 1] = next.copy(c1 = next.c1 + d)
        return MotionPath.of(out)
    }

    /**
     * Moves the curve control at [handleIndex] to [to]. When the anchor it belongs to is smooth,
     * the control on the other side of that anchor turns to stay on one line with it and keeps its
     * own length. With [keepOnTangent] (Shift), the control slides only along its current
     * direction from its anchor.
     *
     * A cubic control belongs to one anchor: `c1` to the segment's start, `c2` to its end. A
     * quadratic control is shared by both ends of its segment. Shift keeps it on its direction
     * from the segment's start, and each smooth end turns its other control. Only the controls
     * next to the dragged one change; nothing further along the path moves.
     */
    fun moveControl(path: MotionPath, handleIndex: Int, to: Point, keepOnTangent: Boolean = false): MotionPath? {
        val loc = locate(path, handleIndex) ?: return null
        val i = loc.segmentIndex
        val seg = path.segments[i]
        val start = startOf(path, i)
        val out = path.segments.toMutableList()
        when (seg) {
            is Segment.Quad -> {
                if (loc.local != 0) return null
                val target = if (keepOnTangent) projectOnRay(start, seg.c, to) else to
                out[i] = seg.copy(c = target)
                mirrorAcross(path, out, anchor = start, moved = seg.c, target = target, oppositeSegment = i - 1, oppositeIsIn = true)
                mirrorAcross(path, out, anchor = seg.end, moved = seg.c, target = target, oppositeSegment = i + 1, oppositeIsIn = false)
            }
            is Segment.Cubic -> {
                if (loc.local > 1) return null
                val atStart = loc.local == 0
                val anchor = if (atStart) start else seg.end
                val current = if (atStart) seg.c1 else seg.c2
                val target = if (keepOnTangent) projectOnRay(anchor, current, to) else to
                out[i] = if (atStart) seg.copy(c1 = target) else seg.copy(c2 = target)
                mirrorAcross(
                    path, out, anchor = anchor, moved = current, target = target,
                    oppositeSegment = if (atStart) i - 1 else i + 1, oppositeIsIn = atStart,
                )
            }
            else -> return null
        }
        return MotionPath.of(out)
    }

    /**
     * When [anchor] was smooth between [moved] and the control of [oppositeSegment] on its other
     * side, turns that control to point away from [target], keeping its length. [oppositeIsIn]
     * says whether that control is the opposite segment's incoming control (it ends at [anchor]).
     */
    private fun mirrorAcross(
        path: MotionPath,
        out: MutableList<Segment>,
        anchor: Point,
        moved: Point,
        target: Point,
        oppositeSegment: Int,
        oppositeIsIn: Boolean,
    ) {
        val opp = path.segments.getOrNull(oppositeSegment) ?: return
        val oppPoint = (if (oppositeIsIn) inControl(opp) else outControl(opp)) ?: return
        if (!isSmoothAt(anchor, moved, oppPoint)) return
        val dir = (anchor - target).normalized() ?: return
        val mirrored = anchor + dir * (oppPoint - anchor).length()
        out[oppositeSegment] = withControl(out[oppositeSegment], mirrored, incoming = oppositeIsIn)
    }

    /**
     * Whether the anchor at [handleIndex] is smooth: it has a curve control on both sides (cubic or
     * quadratic), and the two lie on one line through it. Anything else is a corner.
     */
    fun isSmooth(path: MotionPath, handleIndex: Int): Boolean {
        val (incoming, outgoing) = interiorAnchorSegments(path, handleIndex) ?: return false
        val a = inControl(path.segments[incoming]) ?: return false
        val b = outControl(path.segments[outgoing]) ?: return false
        return isSmoothAt(path.segments[incoming].end, a, b)
    }

    /** Whether the anchor at [handleIndex] has a segment on both sides that smooth or corner can change. */
    fun canChangePointType(path: MotionPath, handleIndex: Int): Boolean = interiorAnchorSegments(path, handleIndex) != null

    /**
     * Makes the anchor at [handleIndex] smooth: both controls lie on the line through the anchor
     * parallel to its neighbours, a third of the way to each. Straight and quadratic segments
     * next to it become cubics, so the path still passes through the same anchors.
     */
    fun makeSmooth(path: MotionPath, handleIndex: Int): MotionPath? {
        val (incoming, outgoing) = interiorAnchorSegments(path, handleIndex) ?: return null
        val out = path.segments.toMutableList()
        val prev = startOf(path, incoming)
        val anchor = path.segments[incoming].end
        val next = path.segments[outgoing].end
        val dir = (next - prev).normalized() ?: (next - anchor).normalized() ?: return null
        val inSeg = asCubic(prev, out[incoming]) ?: return null
        val outSeg = asCubic(anchor, out[outgoing]) ?: return null
        out[incoming] = inSeg.copy(c2 = anchor - dir * ((anchor - prev).length() / 3.0))
        out[outgoing] = outSeg.copy(c1 = anchor + dir * ((next - anchor).length() / 3.0))
        return MotionPath.of(out)
    }

    /**
     * Makes the anchor at [handleIndex] a corner: its two controls go back onto the anchor, so the
     * path turns there at once. Each control can then be pulled out on its own.
     */
    fun makeCorner(path: MotionPath, handleIndex: Int): MotionPath? {
        val (incoming, outgoing) = interiorAnchorSegments(path, handleIndex) ?: return null
        val out = path.segments.toMutableList()
        val anchor = path.segments[incoming].end
        val prev = startOf(path, incoming)
        val inSeg = asCubic(prev, out[incoming]) ?: return null
        val outSeg = asCubic(anchor, out[outgoing]) ?: return null
        out[incoming] = inSeg.copy(c2 = anchor)
        out[outgoing] = outSeg.copy(c1 = anchor)
        return MotionPath.of(out)
    }

    /**
     * Splits segment [segmentIndex] at [t] (`0..1`) and puts a new anchor there. The path keeps its
     * shape exactly (de Casteljau). Arcs cannot be split.
     */
    fun insertPoint(path: MotionPath, segmentIndex: Int, t: Double): MotionPath? {
        val seg = path.segments.getOrNull(segmentIndex) ?: return null
        val u = t.coerceIn(0.0, 1.0)
        if (u <= 1e-6 || u >= 1 - 1e-6) return null
        val p0 = startOf(path, segmentIndex)
        val pieces: List<Segment> = when (seg) {
            is Segment.Line -> listOf(Segment.Line(lerp(p0, seg.end, u)), seg)
            is Segment.Quad -> {
                val a = lerp(p0, seg.c, u)
                val b = lerp(seg.c, seg.end, u)
                val m = lerp(a, b, u)
                listOf(Segment.Quad(a, m), Segment.Quad(b, seg.end))
            }
            is Segment.Cubic -> {
                val a = lerp(p0, seg.c1, u)
                val b = lerp(seg.c1, seg.c2, u)
                val c = lerp(seg.c2, seg.end, u)
                val d = lerp(a, b, u)
                val e = lerp(b, c, u)
                val m = lerp(d, e, u)
                listOf(Segment.Cubic(a, d, m), Segment.Cubic(e, c, seg.end))
            }
            is Segment.Move, is Segment.Arc -> return null
        }
        val out = path.segments.toMutableList()
        out.removeAt(segmentIndex)
        out.addAll(segmentIndex, pieces)
        return MotionPath.of(out)
    }

    /**
     * Removes the interior anchor at [handleIndex] and joins its two segments into one. The last
     * anchor (where the move ends) and anchors next to an arc cannot be removed.
     *
     * The join undoes a split: it finds where along the joined curve the point sat (from the line
     * through its two controls) and stretches the outer controls by that much. So removing a point
     * that [insertPoint] added gives back the original segment exactly, and any other smooth point
     * joins into a close curve. Two straight segments join into one straight segment, and a joined
     * curve that is really a quadratic stays one.
     */
    fun removePoint(path: MotionPath, handleIndex: Int): MotionPath? {
        val (incoming, outgoing) = interiorAnchorSegments(path, handleIndex) ?: return null
        val a = path.segments[incoming]
        val b = path.segments[outgoing]
        val p0 = startOf(path, incoming)
        val joined: Segment = if (a is Segment.Line && b is Segment.Line) {
            Segment.Line(b.end)
        } else {
            val inCubic = asCubic(p0, a) ?: return null
            val outCubic = asCubic(a.end, b) ?: return null
            val u = splitFraction(p0, inCubic, outCubic)
            val c1 = p0 + (inCubic.c1 - p0) * (1.0 / u)
            val c2 = b.end + (outCubic.c2 - b.end) * (1.0 / (1.0 - u))
            // Two quadratic halves join into the quadratic they came from; a cubic stays a cubic.
            if (a is Segment.Quad && b is Segment.Quad) asQuadOrCubic(p0, c1, c2, b.end) else Segment.Cubic(c1, c2, b.end)
        }
        val out = path.segments.toMutableList()
        out[incoming] = joined
        out.removeAt(outgoing)
        return MotionPath.of(out)
    }

    /**
     * Where along a joined curve the anchor between [incoming] and [outgoing] sat, as a de Casteljau
     * split fraction. A split point lies on the line between its two controls, at the split fraction
     * of the way. For a corner, the share of the chord length before the point stands in. It also does
     * for a smooth point whose controls were pulled so far that their fraction says nothing about
     * where the point sits: the join would stretch an outer control many times over.
     */
    private fun splitFraction(p0: Point, incoming: Segment.Cubic, outgoing: Segment.Cubic): Double {
        val d = incoming.c2
        val m = incoming.end
        val e = outgoing.c1
        val before = (m - p0).length()
        val total = before + (outgoing.end - m).length()
        val estimate = (if (total > 1e-9) before / total else 0.5).coerceIn(MIN_SPLIT_FRACTION, 1.0 - MIN_SPLIT_FRACTION)
        val span = (e - d).length()
        if (span > 1e-9 && isSmoothAt(m, d, e)) {
            // The exact fraction of a split: kept as it is, so a join undoes any split, however
            // close to an end. Only a degenerate value (a control on its anchor) is refused.
            val exact = (m - d).length() / span
            val usable = exact > SPLIT_FRACTION_EPSILON && exact < 1.0 - SPLIT_FRACTION_EPSILON
            val nearPoint = exact * MAX_EXTRA_STRETCH >= estimate && (1.0 - exact) * MAX_EXTRA_STRETCH >= 1.0 - estimate
            if (usable && (nearPoint || isSplitAt(exact, p0, incoming, outgoing))) return exact
        }
        // A corner has no split to undo: the chord share is an estimate, so it stays in a safe range.
        return estimate
    }

    /**
     * Whether [incoming] and [outgoing] are the two halves of one cubic split at [u]. Both halves
     * then give the same middle control line. The tolerance covers the two decimals of a stored path.
     */
    private fun isSplitAt(u: Double, p0: Point, incoming: Segment.Cubic, outgoing: Segment.Cubic): Boolean {
        val fromIncoming = incoming.c2 - incoming.c1 * (1.0 - u)
        val fromOutgoing = outgoing.c1 - outgoing.c2 * u
        val gap = (fromIncoming * (1.0 - u) - fromOutgoing * u).length()
        val span = (outgoing.c1 - incoming.c2).length()
        val outline = (incoming.c1 - p0).length() + (incoming.c2 - incoming.c1).length() + span +
            (outgoing.c2 - outgoing.c1).length() + (outgoing.end - outgoing.c2).length()
        return gap <= 0.05 + 0.02 * outline / span
    }

    /** The cubic from [p0], or the quadratic it is exactly when its controls come from one. */
    private fun asQuadOrCubic(p0: Point, c1: Point, c2: Point, end: Point): Segment {
        val q1 = p0 + (c1 - p0) * 1.5
        val q2 = end + (c2 - end) * 1.5
        return if ((q1 - q2).length() <= 1e-6) Segment.Quad(q1, end) else Segment.Cubic(c1, c2, end)
    }

    /**
     * Moves the point at [handleIndex] by [delta], as the arrow keys do: an anchor carries its own
     * controls ([moveAnchor]), and a control keeps a smooth point smooth ([moveControl]).
     */
    fun nudge(path: MotionPath, handleIndex: Int, delta: Point): MotionPath? {
        val handle = path.handles().firstOrNull { it.index == handleIndex } ?: return null
        val to = handle.point + delta
        return if (handle.isAnchor) moveAnchor(path, handleIndex, to) else moveControl(path, handleIndex, to)
    }

    /**
     * Whether "Corner Point" would change the anchor at [handleIndex]: it can change type and at
     * least one of its controls is pulled out of it. A point with straight sides is a corner already.
     */
    fun canMakeCorner(path: MotionPath, handleIndex: Int): Boolean {
        val (incoming, outgoing) = interiorAnchorSegments(path, handleIndex) ?: return false
        val anchor = path.segments[incoming].end
        val a = inControl(path.segments[incoming])
        val b = outControl(path.segments[outgoing])
        return (a != null && a != anchor) || (b != null && b != anchor)
    }

    /** Whether the interior anchor at [handleIndex] can be removed ([removePoint]). */
    fun canRemovePoint(path: MotionPath, handleIndex: Int): Boolean = interiorAnchorSegments(path, handleIndex) != null

    /**
     * The point on the path nearest to [probe]: sampled, then refined on the best sample's
     * neighbourhood, so a split lands under the pointer.
     */
    fun nearest(path: MotionPath, probe: Point): Nearest? {
        var best: Nearest? = null
        for ((si, seg) in path.segments.withIndex()) {
            if (seg is Segment.Move) continue
            val p0 = startOf(path, si)
            for (k in 0..NEAREST_SAMPLES) {
                val t = k.toDouble() / NEAREST_SAMPLES
                val p = pointAt(p0, seg, t)
                val d = (p - probe).length()
                if (best == null || d < best.distance) best = Nearest(si, t, p, d)
            }
        }
        val coarse = best ?: return null
        val seg = path.segments[coarse.segmentIndex]
        val p0 = startOf(path, coarse.segmentIndex)
        fun dist(t: Double) = (pointAt(p0, seg, t) - probe).length()
        var lo = (coarse.t - 1.0 / NEAREST_SAMPLES).coerceAtLeast(0.0)
        var hi = (coarse.t + 1.0 / NEAREST_SAMPLES).coerceAtMost(1.0)
        repeat(40) {
            val m1 = lo + (hi - lo) / 3.0
            val m2 = hi - (hi - lo) / 3.0
            if (dist(m1) <= dist(m2)) hi = m2 else lo = m1
        }
        val t = (lo + hi) / 2.0
        val refined = Nearest(coarse.segmentIndex, t, pointAt(p0, seg, t), dist(t))
        return if (refined.distance <= coarse.distance) refined else coarse
    }

    /** The point at [t] on [seg], which starts at [p0]. Arcs count as straight lines here. */
    fun pointAt(p0: Point, seg: Segment, t: Double): Point = when (seg) {
        is Segment.Move -> seg.end
        is Segment.Line, is Segment.Arc -> lerp(p0, seg.end, t)
        is Segment.Quad -> lerp(lerp(p0, seg.c, t), lerp(seg.c, seg.end, t), t)
        is Segment.Cubic -> {
            val a = lerp(p0, seg.c1, t)
            val b = lerp(seg.c1, seg.c2, t)
            val c = lerp(seg.c2, seg.end, t)
            lerp(lerp(a, b, t), lerp(b, c, t), t)
        }
    }

    /**
     * A curve that bends a straight move from the start to [end] so that it passes through
     * [through] halfway along. Its two controls sit a third and two thirds of the way along the
     * straight line, both pushed by the same amount, so the bend stays symmetric.
     */
    fun bendStraight(end: Point, through: Point): MotionPath {
        val mid = end * 0.5
        // A cubic with controls at 1/3 and 2/3 plus d passes through mid + 0.75 d at t = 0.5.
        val d = (through - mid) * (1.0 / 0.75)
        return MotionPath.of(
            listOf(
                Segment.Move(Point(0.0, 0.0)),
                Segment.Cubic(end * (1.0 / 3.0) + d, end * (2.0 / 3.0) + d, end),
            ),
        )
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────────────────

    /** The segments before and after the interior anchor at [handleIndex], or `null`. */
    private fun interiorAnchorSegments(path: MotionPath, handleIndex: Int): Pair<Int, Int>? {
        val loc = locate(path, handleIndex) ?: return null
        val seg = path.segments[loc.segmentIndex]
        if (loc.local != MotionPath.pointCount(seg) - 1) return null
        if (seg is Segment.Move || seg is Segment.Arc) return null
        val next = path.segments.getOrNull(loc.segmentIndex + 1) ?: return null
        if (next is Segment.Move || next is Segment.Arc) return null
        return loc.segmentIndex to loc.segmentIndex + 1
    }

    private fun isOrigin(loc: Location, seg: Segment): Boolean = loc.segmentIndex == 0 && seg is Segment.Move

    /** The control a segment arrives at its end with: a cubic's `c2` or a quadratic's `c`. */
    private fun inControl(seg: Segment): Point? = when (seg) {
        is Segment.Cubic -> seg.c2
        is Segment.Quad -> seg.c
        else -> null
    }

    /** The control a segment leaves its start with: a cubic's `c1` or a quadratic's `c`. */
    private fun outControl(seg: Segment): Point? = when (seg) {
        is Segment.Cubic -> seg.c1
        is Segment.Quad -> seg.c
        else -> null
    }

    private fun withControl(seg: Segment, p: Point, incoming: Boolean): Segment = when (seg) {
        is Segment.Cubic -> if (incoming) seg.copy(c2 = p) else seg.copy(c1 = p)
        is Segment.Quad -> seg.copy(c = p)
        else -> seg
    }

    private fun isSmoothAt(anchor: Point, a: Point, b: Point): Boolean {
        val da = a - anchor
        val db = b - anchor
        if (da.length() < 1e-6 || db.length() < 1e-6) return false
        val angle = abs(normalizeDeg(atan2(da.y, da.x) - atan2(db.y, db.x)) * 180.0 / PI)
        return abs(angle - 180.0) <= SMOOTH_TOLERANCE_DEG
    }

    private fun normalizeDeg(rad: Double): Double {
        var r = rad
        while (r > PI) r -= 2 * PI
        while (r < -PI) r += 2 * PI
        return r
    }

    /** [seg] (starting at [p0]) as an equivalent cubic, or `null` for arcs and moves. */
    private fun asCubic(p0: Point, seg: Segment): Segment.Cubic? = when (seg) {
        is Segment.Cubic -> seg
        is Segment.Line -> Segment.Cubic(lerp(p0, seg.end, 1.0 / 3.0), lerp(p0, seg.end, 2.0 / 3.0), seg.end)
        is Segment.Quad -> Segment.Cubic(lerp(p0, seg.c, 2.0 / 3.0), lerp(seg.end, seg.c, 2.0 / 3.0), seg.end)
        is Segment.Move, is Segment.Arc -> null
    }

    private fun projectOnRay(anchor: Point, through: Point, probe: Point): Point {
        val dir = (through - anchor).normalized() ?: return probe
        val along = (probe - anchor).dot(dir).coerceAtLeast(0.0)
        return anchor + dir * along
    }

    private fun lerp(a: Point, b: Point, t: Double) = Point(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)

    private operator fun Point.plus(o: Point) = Point(x + o.x, y + o.y)

    private operator fun Point.minus(o: Point) = Point(x - o.x, y - o.y)

    private operator fun Point.times(k: Double) = Point(x * k, y * k)

    private fun Point.length() = hypot(x, y)

    private fun Point.dot(o: Point) = x * o.x + y * o.y

    private fun Point.normalized(): Point? = length().takeIf { it > 1e-9 }?.let { Point(x / it, y / it) }
}
