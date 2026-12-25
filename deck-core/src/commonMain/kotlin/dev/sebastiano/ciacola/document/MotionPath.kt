package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.sim.SvgPathTokens
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToLong

/**
 * A motion path (`change` build `path`) parsed into absolute segments, with arc-length tangents
 * for "align to path" and editable points for the Studio path handles.
 *
 * Paths are SVG path data in stage units, relative to the node's position when the build starts
 * (so they normally begin at `M 0 0`). `H`/`V` become lines, `S`/`T` get explicit control points,
 * and arcs (`A`) keep their parameters but are treated as straight lines for tangents.
 */
class MotionPath private constructor(val segments: List<Segment>) {

    sealed interface Segment {
        val end: Point

        data class Move(override val end: Point) : Segment
        data class Line(override val end: Point) : Segment
        data class Quad(val c: Point, override val end: Point) : Segment
        data class Cubic(val c1: Point, val c2: Point, override val end: Point) : Segment

        /** An elliptical arc, kept verbatim; only its end point is editable. */
        data class Arc(val rx: Double, val ry: Double, val rotation: Double, val largeArc: Boolean, val sweep: Boolean, override val end: Point) : Segment
    }

    data class Point(val x: Double, val y: Double)

    /** One draggable point: an anchor (segment end) or a curve control point. */
    data class Handle(val index: Int, val point: Point, val isAnchor: Boolean)

    private val polyline: Polyline by lazy { flatten() }

    /** Path length in stage units (curves flattened). */
    val length: Double get() = polyline.total

    /**
     * Direction of travel in degrees (clockwise from +x, y down) at [fraction] (`0..1`) of the
     * path's length, unwrapped so it turns continuously: a path that loops all the way round ends
     * at ±360. Curves use their exact tangent; a corner between segments turns at once.
     */
    fun headingDeg(fraction: Float): Double {
        val p = polyline
        if (p.startHeadings.isEmpty()) return 0.0
        val s = fraction.toDouble().coerceIn(0.0, 1.0) * p.total
        val i = p.cumulative.binarySearch(s).let { if (it >= 0) it else -it - 2 }.coerceIn(0, p.startHeadings.lastIndex)
        val local = if (p.lengths[i] > 0.0) ((s - p.cumulative[i]) / p.lengths[i]).coerceIn(0.0, 1.0) else 0.0
        return p.startHeadings[i] + (p.endHeadings[i] - p.startHeadings[i]) * local
    }

    /** All draggable points except the start (the node itself), in path order. */
    fun handles(): List<Handle> {
        val out = ArrayList<Handle>()
        var index = 0
        for ((si, seg) in segments.withIndex()) {
            when (seg) {
                is Segment.Move -> if (si > 0) out += Handle(index, seg.end, isAnchor = true)
                is Segment.Line, is Segment.Arc -> out += Handle(index, seg.end, isAnchor = true)
                is Segment.Quad -> {
                    out += Handle(index, seg.c, isAnchor = false)
                    out += Handle(index + 1, seg.end, isAnchor = true)
                }
                is Segment.Cubic -> {
                    out += Handle(index, seg.c1, isAnchor = false)
                    out += Handle(index + 1, seg.c2, isAnchor = false)
                    out += Handle(index + 2, seg.end, isAnchor = true)
                }
            }
            index += pointCount(seg)
        }
        return out
    }

    /** The path with the point at handle [index] (see [handles]) moved to [to]. */
    fun withPoint(index: Int, to: Point): MotionPath {
        var base = 0
        val out = segments.map { seg ->
            val local = index - base
            base += pointCount(seg)
            if (local !in 0 until pointCount(seg)) {
                seg
            } else {
                when (seg) {
                    is Segment.Move -> seg.copy(end = to)
                    is Segment.Line -> seg.copy(end = to)
                    is Segment.Arc -> seg.copy(end = to)
                    is Segment.Quad -> if (local == 0) seg.copy(c = to) else seg.copy(end = to)
                    is Segment.Cubic -> when (local) {
                        0 -> seg.copy(c1 = to)
                        1 -> seg.copy(c2 = to)
                        else -> seg.copy(end = to)
                    }
                }
            }
        }
        return MotionPath(out)
    }

    val end: Point get() = segments.lastOrNull()?.end ?: Point(0.0, 0.0)

    /** Absolute SVG path data (`M`, `L`, `Q`, `C`, `A`), numbers rounded to 0.01. */
    fun toSvg(): String = segments.joinToString(" ") { seg ->
        when (seg) {
            is Segment.Move -> "M ${fmt(seg.end)}"
            is Segment.Line -> "L ${fmt(seg.end)}"
            is Segment.Quad -> "Q ${fmt(seg.c)} ${fmt(seg.end)}"
            is Segment.Cubic -> "C ${fmt(seg.c1)} ${fmt(seg.c2)} ${fmt(seg.end)}"
            is Segment.Arc -> "A ${num(seg.rx)} ${num(seg.ry)} ${num(seg.rotation)} ${if (seg.largeArc) 1 else 0} ${if (seg.sweep) 1 else 0} ${fmt(seg.end)}"
        }
    }

    private class Polyline(
        val startHeadings: DoubleArray,
        val endHeadings: DoubleArray,
        val lengths: DoubleArray,
        val cumulative: DoubleArray,
        val total: Double,
    )

    private fun flatten(): Polyline {
        val starts = ArrayList<Double>()
        val ends = ArrayList<Double>()
        val lengths = ArrayList<Double>()
        var cur = Point(0.0, 0.0)
        var previous: Double? = null
        // Unwraps [deg] against the previous heading so it never jumps by a full turn.
        fun unwrap(deg: Double): Double {
            var h = deg
            previous?.let { prev ->
                while (h - prev > 180.0) h -= 360.0
                while (h - prev < -180.0) h += 360.0
            }
            previous = h
            return h
        }
        fun edge(to: Point, startDir: Point?, endDir: Point?) {
            val dx = to.x - cur.x
            val dy = to.y - cur.y
            val len = hypot(dx, dy)
            if (len < 1e-9) return
            val chord = Point(dx, dy)
            starts += unwrap(angle(startDir ?: chord, chord))
            ends += unwrap(angle(endDir ?: chord, chord))
            lengths += len
            cur = to
        }
        for (seg in segments) {
            when (seg) {
                is Segment.Move -> cur = seg.end
                is Segment.Line, is Segment.Arc -> edge(seg.end, null, null)
                is Segment.Quad -> {
                    val p0 = cur
                    for (k in 1..CURVE_STEPS) {
                        val t0 = (k - 1).toDouble() / CURVE_STEPS
                        val t1 = k.toDouble() / CURVE_STEPS
                        edge(quad(p0, seg.c, seg.end, t1), quadDir(p0, seg.c, seg.end, t0), quadDir(p0, seg.c, seg.end, t1))
                    }
                }
                is Segment.Cubic -> {
                    val p0 = cur
                    for (k in 1..CURVE_STEPS) {
                        val t0 = (k - 1).toDouble() / CURVE_STEPS
                        val t1 = k.toDouble() / CURVE_STEPS
                        edge(cubic(p0, seg.c1, seg.c2, seg.end, t1), cubicDir(p0, seg.c1, seg.c2, seg.end, t0), cubicDir(p0, seg.c1, seg.c2, seg.end, t1))
                    }
                }
            }
        }
        val cumulative = DoubleArray(lengths.size)
        var total = 0.0
        for (i in lengths.indices) {
            cumulative[i] = total
            total += lengths[i]
        }
        return Polyline(starts.toDoubleArray(), ends.toDoubleArray(), lengths.toDoubleArray(), cumulative, total)
    }

    companion object {
        private const val CURVE_STEPS = 48

        /** A path made of [segments], as Studio's path editing builds them (see [MotionPathEditing]). */
        fun of(segments: List<Segment>): MotionPath = MotionPath(segments)

        internal fun pointCount(seg: Segment): Int = when (seg) {
            is Segment.Quad -> 2
            is Segment.Cubic -> 3
            else -> 1
        }

        private fun quad(p0: Point, c: Point, p1: Point, t: Double): Point {
            val u = 1 - t
            return Point(u * u * p0.x + 2 * u * t * c.x + t * t * p1.x, u * u * p0.y + 2 * u * t * c.y + t * t * p1.y)
        }

        private fun cubic(p0: Point, c1: Point, c2: Point, p1: Point, t: Double): Point {
            val u = 1 - t
            val a = u * u * u
            val b = 3 * u * u * t
            val c = 3 * u * t * t
            val d = t * t * t
            return Point(a * p0.x + b * c1.x + c * c2.x + d * p1.x, a * p0.y + b * c1.y + c * c2.y + d * p1.y)
        }

        /** Heading of [dir] in degrees, or of [fallback] where the tangent vanishes (a control point on its anchor). */
        private fun angle(dir: Point, fallback: Point): Double {
            val d = if (hypot(dir.x, dir.y) < 1e-9) fallback else dir
            return atan2(d.y, d.x) * 180.0 / PI
        }

        private fun quadDir(p0: Point, c: Point, p1: Point, t: Double): Point =
            Point(2 * (1 - t) * (c.x - p0.x) + 2 * t * (p1.x - c.x), 2 * (1 - t) * (c.y - p0.y) + 2 * t * (p1.y - c.y))

        private fun cubicDir(p0: Point, c1: Point, c2: Point, p1: Point, t: Double): Point {
            val u = 1 - t
            return Point(
                3 * u * u * (c1.x - p0.x) + 6 * u * t * (c2.x - c1.x) + 3 * t * t * (p1.x - c2.x),
                3 * u * u * (c1.y - p0.y) + 6 * u * t * (c2.y - c1.y) + 3 * t * t * (p1.y - c2.y),
            )
        }

        private fun num(v: Double): String {
            val r = (v * 100.0).roundToLong() / 100.0
            return if (r == r.toLong().toDouble()) r.toLong().toString() else r.toString()
        }

        private fun fmt(p: Point): String = "${num(p.x)} ${num(p.y)}"

        /** Parses SVG path data, or returns `null` when it is malformed or empty. */
        fun parse(data: String): MotionPath? {
            val tokens = SvgPathTokens.split(data)
            if (tokens.isEmpty()) return null
            val out = ArrayList<Segment>()
            var i = 0
            var cmd = ' '
            var cur = Point(0.0, 0.0)
            var start = cur
            var lastControl: Point? = null
            var lastQuad: Point? = null
            fun isCommand(t: String) = t.length == 1 && t[0].isLetter()
            // A number too large for a Double (such as 1e400) parses as infinity: malformed here.
            fun num(): Double = tokens.getOrNull(i++)?.takeUnless(::isCommand)?.toDoubleOrNull()?.takeIf { it.isFinite() }
                ?: throw IllegalArgumentException()
            fun pt(rel: Boolean): Point {
                val x = num()
                val y = num()
                return if (rel) Point(cur.x + x, cur.y + y) else Point(x, y)
            }
            return try {
                while (i < tokens.size) {
                    if (isCommand(tokens[i])) {
                        cmd = tokens[i++][0]
                    } else if (cmd == ' ') {
                        return null
                    }
                    val rel = cmd.isLowerCase()
                    var control: Point? = null
                    var quadControl: Point? = null
                    when (cmd.uppercaseChar()) {
                        'M' -> {
                            cur = pt(rel)
                            start = cur
                            out += Segment.Move(cur)
                            cmd = if (rel) 'l' else 'L'
                        }
                        'L' -> {
                            cur = pt(rel)
                            out += Segment.Line(cur)
                        }
                        'H' -> {
                            val x = num()
                            cur = Point(if (rel) cur.x + x else x, cur.y)
                            out += Segment.Line(cur)
                        }
                        'V' -> {
                            val y = num()
                            cur = Point(cur.x, if (rel) cur.y + y else y)
                            out += Segment.Line(cur)
                        }
                        'C' -> {
                            val c1 = pt(rel)
                            val c2 = pt(rel)
                            cur = pt(rel)
                            out += Segment.Cubic(c1, c2, cur)
                            control = c2
                        }
                        'S' -> {
                            val c1 = lastControl?.let { Point(2 * cur.x - it.x, 2 * cur.y - it.y) } ?: cur
                            val c2 = pt(rel)
                            cur = pt(rel)
                            out += Segment.Cubic(c1, c2, cur)
                            control = c2
                        }
                        'Q' -> {
                            val c = pt(rel)
                            cur = pt(rel)
                            out += Segment.Quad(c, cur)
                            quadControl = c
                        }
                        'T' -> {
                            val c = lastQuad?.let { Point(2 * cur.x - it.x, 2 * cur.y - it.y) } ?: cur
                            cur = pt(rel)
                            out += Segment.Quad(c, cur)
                            quadControl = c
                        }
                        'A' -> {
                            val rx = num()
                            val ry = num()
                            val rot = num()
                            val large = num() != 0.0
                            val sweep = num() != 0.0
                            cur = pt(rel)
                            out += Segment.Arc(rx, ry, rot, large, sweep, cur)
                        }
                        'Z' -> {
                            cur = start
                            out += Segment.Line(cur)
                            // Z takes no arguments: a number after it without a new command is
                            // malformed (and would otherwise repeat the close forever).
                            cmd = ' '
                        }
                        else -> return null
                    }
                    lastControl = control
                    lastQuad = quadControl
                }
                if (out.isEmpty()) null else MotionPath(out)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}

/**
 * "Align to path" for a `change` build with a motion path: the node pivots to follow the
 * direction of travel.
 *
 * - Without [offsetDeg] the node keeps its starting pose and turns as the path turns
 *   (`from + heading(t) - heading(0)`).
 * - With [offsetDeg] the node faces along the path: its x axis sits [offsetDeg] clockwise from the
 *   direction of travel (`heading(t) + offset`), e.g. `90` for artwork drawn facing up.
 * - A path with no length has no direction of travel, so the node keeps its starting pose.
 *
 * Any difference between that target and the build's start or end rotation eases out across the
 * build, so nothing pops at either end. [alignedEndDeg] is the end rotation that holds the aligned
 * pose after the build (Studio and the importer set it).
 */
object PathAlignment {
    fun rotationDeg(path: MotionPath, t: Float, fromDeg: Double, toDeg: Double, offsetDeg: Double?): Double {
        val u = t.coerceIn(0f, 1f)
        val start = target(path, 0f, fromDeg, offsetDeg)
        val end = target(path, 1f, fromDeg, offsetDeg)
        return target(path, u, fromDeg, offsetDeg) + (1 - u) * (fromDeg - start) + u * (toDeg - end)
    }

    fun alignedEndDeg(path: MotionPath, fromDeg: Double, offsetDeg: Double?): Double = target(path, 1f, fromDeg, offsetDeg)

    private fun target(path: MotionPath, t: Float, fromDeg: Double, offsetDeg: Double?): Double =
        if (offsetDeg == null || path.length == 0.0) fromDeg + path.headingDeg(t) - path.headingDeg(0f) else path.headingDeg(t) + offsetDeg
}
