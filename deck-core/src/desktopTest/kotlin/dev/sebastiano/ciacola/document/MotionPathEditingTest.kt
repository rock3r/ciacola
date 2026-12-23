package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.document.MotionPath.Point
import dev.sebastiano.ciacola.document.MotionPath.Segment
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The pure path-editing model behind Studio's motion path handles. */
class MotionPathEditingTest {

    private fun parse(svg: String) = assertNotNull(MotionPath.parse(svg))

    private fun assertNear(expected: Point, actual: Point, eps: Double = 1e-6) {
        assertTrue(hypot(expected.x - actual.x, expected.y - actual.y) <= eps, "expected $expected, got $actual")
    }

    // Two cubics meeting at (200, 0) with a smooth join: controls (150, -50) and (250, 50).
    private val smoothS = "M 0 0 C 50 -100 150 -50 200 0 C 250 50 350 100 400 0"

    @Test
    fun `dragging an anchor carries its own controls along`() {
        val path = parse(smoothS)
        val mid = path.handles().first { it.isAnchor }
        val moved = assertNotNull(MotionPathEditing.moveAnchor(path, mid.index, Point(200.0, 40.0)))
        val a = moved.segments[1] as Segment.Cubic
        val b = moved.segments[2] as Segment.Cubic
        assertEquals(Point(200.0, 40.0), a.end)
        assertEquals(Point(150.0, -10.0), a.c2, "the incoming control moves by the same amount")
        assertEquals(Point(250.0, 90.0), b.c1, "the outgoing control moves by the same amount")
        assertEquals(Point(50.0, -100.0), a.c1, "controls of other anchors stay put")
        assertEquals(Point(350.0, 100.0), b.c2)
    }

    @Test
    fun `the start is the node itself and cannot be dragged`() {
        val path = parse(smoothS)
        assertNull(MotionPathEditing.moveAnchor(path, 0, Point(10.0, 10.0)))
        assertNull(MotionPathEditing.moveAnchor(path, path.handles().first { !it.isAnchor }.index, Point(1.0, 1.0)), "not an anchor")
    }

    @Test
    fun `dragging a control of a smooth point turns the other control with it`() {
        val path = parse(smoothS)
        val mid = path.handles().first { it.isAnchor }
        assertTrue(MotionPathEditing.isSmooth(path, mid.index))
        val c2 = path.handles().first { !it.isAnchor && it.point == Point(150.0, -50.0) }
        val moved = assertNotNull(MotionPathEditing.moveControl(path, c2.index, Point(200.0, -100.0)))
        val b = moved.segments[2] as Segment.Cubic
        // The opposite control keeps its length (about 70.7) and points straight away from the new one.
        assertNear(Point(200.0, 70.710678), b.c1, 1e-4)
        assertTrue(MotionPathEditing.isSmooth(moved, mid.index), "the point stays smooth")
    }

    @Test
    fun `dragging a control of a corner point leaves the other control alone`() {
        val path = parse("M 0 0 C 50 -100 150 -50 200 0 C 300 0 350 100 400 0")
        val mid = path.handles().first { it.isAnchor }
        assertFalse(MotionPathEditing.isSmooth(path, mid.index))
        val c2 = path.handles().first { !it.isAnchor && it.point == Point(150.0, -50.0) }
        val moved = assertNotNull(MotionPathEditing.moveControl(path, c2.index, Point(100.0, 0.0)))
        assertEquals(Point(300.0, 0.0), (moved.segments[2] as Segment.Cubic).c1)
        assertEquals(Point(100.0, 0.0), (moved.segments[1] as Segment.Cubic).c2)
    }

    @Test
    fun `Shift keeps a control on its tangent`() {
        val path = parse("M 0 0 C 100 0 200 100 200 200")
        val c1 = path.handles().first()
        val moved = assertNotNull(MotionPathEditing.moveControl(path, c1.index, Point(150.0, 40.0), keepOnTangent = true))
        assertEquals(Point(150.0, 0.0), (moved.segments[1] as Segment.Cubic).c1)
    }

    @Test
    fun `adding a point splits a segment without changing its shape`() {
        val path = parse("M 0 0 C 100 0 200 100 200 200")
        val split = assertNotNull(MotionPathEditing.insertPoint(path, 1, 0.5))
        assertEquals(3, split.segments.size)
        val a = split.segments[1] as Segment.Cubic
        assertNear(MotionPathEditing.pointAt(Point(0.0, 0.0), path.segments[1], 0.5), a.end)
        // Samples on the two halves lie on the original curve.
        for (k in 0..10) {
            val t = k / 10.0
            assertNear(MotionPathEditing.pointAt(Point(0.0, 0.0), path.segments[1], t * 0.5), MotionPathEditing.pointAt(Point(0.0, 0.0), a, t), 1e-6)
        }
        assertTrue(MotionPathEditing.isSmooth(split, MotionPathEditing.anchorIndexOf(split, 1)), "a split point is smooth")
        val line = assertNotNull(MotionPathEditing.insertPoint(parse("M 0 0 L 100 0"), 1, 0.25))
        assertEquals("M 0 0 L 25 0 L 100 0", line.toSvg())
        assertNull(MotionPathEditing.insertPoint(parse("M 0 0 A 50 50 0 0 1 100 0"), 1, 0.5), "arcs stay read-only")
    }

    @Test
    fun `removing a point joins its two segments`() {
        val lines = parse("M 0 0 L 100 0 L 100 100")
        val anchor = lines.handles().first().index
        assertEquals("M 0 0 L 100 100", assertNotNull(MotionPathEditing.removePoint(lines, anchor)).toSvg())
        val curves = parse(smoothS)
        val joined = assertNotNull(MotionPathEditing.removePoint(curves, curves.handles().first { it.isAnchor }.index))
        // The join undoes the split that would have made this point, so the outer controls stretch.
        assertEquals("M 0 0 C 100 -200 300 200 400 0", joined.toSvg())
        assertNull(MotionPathEditing.removePoint(curves, curves.handles().last().index), "the end of the move stays")
    }

    @Test
    fun `add then remove returns the original straight path`() {
        val path = parse("M 0 0 L 300 0")
        val added = assertNotNull(MotionPathEditing.insertPoint(path, 1, 0.5))
        val removed = assertNotNull(MotionPathEditing.removePoint(added, added.handles().first().index))
        assertEquals(path.toSvg(), removed.toSvg())
    }

    @Test
    fun `smooth and corner toggle a point`() {
        val path = parse("M 0 0 L 100 0 L 200 100")
        val anchor = path.handles().first().index
        assertTrue(MotionPathEditing.canChangePointType(path, anchor))
        assertFalse(MotionPathEditing.isSmooth(path, anchor))
        val smooth = assertNotNull(MotionPathEditing.makeSmooth(path, anchor))
        assertIs<Segment.Cubic>(smooth.segments[1])
        assertIs<Segment.Cubic>(smooth.segments[2])
        val smoothAnchor = MotionPathEditing.anchorIndexOf(smooth, 1)
        assertTrue(MotionPathEditing.isSmooth(smooth, smoothAnchor))
        assertEquals(Point(100.0, 0.0), smooth.segments[1].end, "the anchor stays put")
        val corner = assertNotNull(MotionPathEditing.makeCorner(smooth, smoothAnchor))
        assertFalse(MotionPathEditing.isSmooth(corner, smoothAnchor))
        assertEquals(Point(100.0, 0.0), (corner.segments[1] as Segment.Cubic).c2, "controls go back onto the anchor")
        assertEquals(Point(100.0, 0.0), (corner.segments[2] as Segment.Cubic).c1)
        assertFalse(MotionPathEditing.canChangePointType(path, path.handles().last().index), "the end has one side only")
    }

    @Test
    fun `bending a straight move passes through the drag point and keeps both ends`() {
        val end = Point(400.0, 0.0)
        val bent = MotionPathEditing.bendStraight(end, Point(200.0, -120.0))
        assertEquals(end, bent.end)
        assertNear(Point(200.0, -120.0), MotionPathEditing.pointAt(Point(0.0, 0.0), bent.segments[1], 0.5))
        assertEquals("M 0 0 C 133.33 -160 266.67 -160 400 0", bent.toSvg())
    }

    @Test
    fun `nearest finds the closest point on the path`() {
        val near = assertNotNull(MotionPathEditing.nearest(parse("M 0 0 L 100 0 L 100 100"), Point(103.0, 52.0)))
        assertEquals(2, near.segmentIndex)
        // Refined past the coarse samples: the foot of the perpendicular, at y = 52.
        assertEquals(0.52, near.t, 1e-6)
        assertEquals(3.0, near.distance, 1e-6)
    }

    // ── Every parsed command against every gesture ──────────────────────────────────────────────

    // Every SVG command the parser reads (Z closes back to the start), absolute and relative.
    private val everyCommandAbsolute =
        "M 0 0 L 100 0 H 200 V 100 C 250 100 300 150 300 200 S 350 300 400 300 Q 450 300 450 350 T 500 400 A 30 30 0 0 1 560 400 Z"
    private val everyCommandRelative =
        "m 0 0 l 100 0 h 100 v 100 c 50 0 100 50 100 100 s 50 100 100 100 q 50 0 50 50 t 50 50 a 30 30 0 0 1 60 0 z"
    private val subpaths = "M 0 0 L 100 0 M 200 0 C 250 -50 300 -50 350 0"
    private val matrix = listOf(everyCommandAbsolute, everyCommandRelative, subpaths, "L 50 50 Q 100 0 150 50")

    /** The anchor (or anchors, for a quadratic) a control belongs to. */
    private fun anchorsOf(path: MotionPath, controlIndex: Int): List<Point> {
        val loc = MotionPathEditing.locate(path, controlIndex)!!
        val start = MotionPathEditing.startOf(path, loc.segmentIndex)
        val end = path.segments[loc.segmentIndex].end
        return when (path.segments[loc.segmentIndex]) {
            is Segment.Quad -> listOf(start, end)
            else -> listOf(if (loc.local == 0) start else end)
        }
    }

    private fun anchorIndexAt(path: MotionPath, p: Point): Int? = path.handles().firstOrNull { it.isAnchor && it.point == p }?.index

    private fun MotionPath.kinds() = segments.map { it::class }

    private fun roundTrips(path: MotionPath) {
        val again = assertNotNull(MotionPath.parse(path.toSvg()), "re-parses: ${path.toSvg()}")
        assertEquals(path.kinds(), again.kinds())
        assertEquals(path.toSvg(), again.toSvg())
    }

    @Test
    fun `relative and absolute commands parse to the same path`() {
        assertEquals(parse(everyCommandAbsolute).toSvg(), parse(everyCommandRelative).toSvg())
        val kinds = parse(everyCommandAbsolute).kinds().map { it.simpleName }
        assertEquals(listOf("Move", "Line", "Line", "Line", "Cubic", "Cubic", "Quad", "Quad", "Arc", "Line"), kinds)
    }

    @Test
    fun `every anchor of every command drags to the pointer and keeps the path valid`() {
        for (svg in matrix) {
            val path = parse(svg)
            for (h in path.handles().filter { it.isAnchor }) {
                val to = Point(h.point.x + 7.0, h.point.y - 11.0)
                val moved = assertNotNull(MotionPathEditing.moveAnchor(path, h.index, to), "$svg anchor ${h.index}")
                assertEquals(to, moved.handles().first { it.index == h.index }.point, "$svg anchor ${h.index}")
                assertEquals(path.kinds(), moved.kinds())
                // Other anchors stay where they are.
                for (o in path.handles().filter { it.isAnchor && it.index != h.index }) {
                    assertEquals(o.point, moved.handles().first { it.index == o.index }.point, "$svg anchor ${o.index} after ${h.index}")
                }
                roundTrips(moved)
            }
        }
    }

    @Test
    fun `every control of every command drags freely, with Shift on its tangent, and keeps smooth points smooth`() {
        for (svg in matrix) {
            val path = parse(svg)
            for (h in path.handles().filter { !it.isAnchor }) {
                val smoothBefore = anchorsOf(path, h.index).associateWith { a ->
                    anchorIndexAt(path, a)?.let { MotionPathEditing.isSmooth(path, it) } ?: false
                }
                val probe = Point(h.point.x + 23.0, h.point.y + 41.0)

                val free = assertNotNull(MotionPathEditing.moveControl(path, h.index, probe), "$svg control ${h.index}")
                assertEquals(probe, free.handles().first { it.index == h.index }.point, "$svg control ${h.index}")
                assertEquals(path.kinds(), free.kinds())
                for ((anchor, wasSmooth) in smoothBefore) {
                    val ai = anchorIndexAt(free, anchor) ?: continue
                    if (wasSmooth) assertTrue(MotionPathEditing.isSmooth(free, ai), "$svg: dragging ${h.index} keeps $anchor smooth")
                }
                roundTrips(free)

                val shifted = assertNotNull(MotionPathEditing.moveControl(path, h.index, probe, keepOnTangent = true), "$svg Shift ${h.index}")
                val got = shifted.handles().first { it.index == h.index }.point
                val anchor = anchorsOf(path, h.index).first()
                val dx = h.point.x - anchor.x
                val dy = h.point.y - anchor.y
                if (hypot(dx, dy) > 1e-9) {
                    val cross = dx * (got.y - anchor.y) - dy * (got.x - anchor.x)
                    assertEquals(0.0, cross / hypot(dx, dy), 1e-6, "$svg Shift ${h.index}: $got stays on the line from $anchor through ${h.point}")
                    assertTrue(dx * (got.x - anchor.x) + dy * (got.y - anchor.y) >= -1e-9, "$svg Shift ${h.index}: same side of $anchor")
                }
            }
        }
    }

    @Test
    fun `Shift keeps a quadratic control on its tangent`() {
        val path = parse("M 0 0 Q 100 0 200 200")
        val moved = assertNotNull(MotionPathEditing.moveControl(path, path.handles().first().index, Point(150.0, 40.0), keepOnTangent = true))
        assertEquals(Point(150.0, 0.0), (moved.segments[1] as Segment.Quad).c)
    }

    @Test
    fun `a T join is smooth, and dragging the Q control turns the T control with it`() {
        val path = parse("M 0 0 Q 50 -50 100 0 T 200 0")
        val join = path.handles().first { it.isAnchor }.index
        assertTrue(MotionPathEditing.isSmooth(path, join))
        val moved = assertNotNull(MotionPathEditing.moveControl(path, path.handles().first().index, Point(50.0, -100.0)))
        assertTrue(MotionPathEditing.isSmooth(moved, join))
        assertNear(Point(100.0 + 50.0 / hypot(50.0, 100.0) * hypot(50.0, 50.0), 100.0 / hypot(50.0, 100.0) * hypot(50.0, 50.0)), (moved.segments[2] as Segment.Quad).c, 1e-6)
    }

    @Test
    fun `adding a point works on lines and curves of every command, and never on arcs or moves`() {
        for (svg in matrix) {
            val path = parse(svg)
            for ((si, seg) in path.segments.withIndex()) {
                val split = MotionPathEditing.insertPoint(path, si, 0.3)
                if (seg is Segment.Move || seg is Segment.Arc) {
                    assertNull(split, "$svg segment $si")
                    continue
                }
                assertNotNull(split, "$svg segment $si")
                assertEquals(path.segments.size + 1, split.segments.size)
                val p0 = MotionPathEditing.startOf(path, si)
                for (k in 0..10) {
                    val t = k / 10.0
                    assertNear(MotionPathEditing.pointAt(p0, seg, 0.3 * t), MotionPathEditing.pointAt(p0, split.segments[si], t), 1e-6)
                    assertNear(MotionPathEditing.pointAt(p0, seg, 0.3 + 0.7 * t), MotionPathEditing.pointAt(split.segments[si].end, split.segments[si + 1], t), 1e-6)
                }
                roundTrips(split)
            }
        }
    }

    @Test
    fun `removing, smoothing and cornering work on every interior point except next to arcs and moves`() {
        for (svg in matrix) {
            val path = parse(svg)
            for (h in path.handles().filter { it.isAnchor }) {
                val loc = MotionPathEditing.locate(path, h.index)!!
                val here = path.segments[loc.segmentIndex]
                val next = path.segments.getOrNull(loc.segmentIndex + 1)
                val editable = next != null && here !is Segment.Move && here !is Segment.Arc && next !is Segment.Move && next !is Segment.Arc
                assertEquals(editable, MotionPathEditing.canChangePointType(path, h.index), "$svg anchor ${h.index}")
                val removed = MotionPathEditing.removePoint(path, h.index)
                val smooth = MotionPathEditing.makeSmooth(path, h.index)
                val corner = MotionPathEditing.makeCorner(path, h.index)
                if (!editable) {
                    assertNull(removed, "$svg remove ${h.index}")
                    assertNull(smooth, "$svg smooth ${h.index}")
                    assertNull(corner, "$svg corner ${h.index}")
                    continue
                }
                assertNotNull(removed, "$svg remove ${h.index}")
                assertEquals(path.handles().count { it.isAnchor } - 1, removed.handles().count { it.isAnchor })
                assertEquals(path.end, removed.end)
                roundTrips(removed)
                assertNotNull(smooth, "$svg smooth ${h.index}")
                val si = MotionPathEditing.anchorIndexOf(smooth, loc.segmentIndex)
                assertTrue(MotionPathEditing.isSmooth(smooth, si), "$svg smooth ${h.index}")
                assertEquals(h.point, smooth.segments[loc.segmentIndex].end)
                roundTrips(smooth)
                assertNotNull(corner, "$svg corner ${h.index}")
                assertFalse(MotionPathEditing.isSmooth(corner, MotionPathEditing.anchorIndexOf(corner, loc.segmentIndex)), "$svg corner ${h.index}")
                assertEquals(h.point, corner.segments[loc.segmentIndex].end)
                roundTrips(corner)
            }
        }
    }

    @Test
    fun `removing a point that was added gives back the original segment, for every command`() {
        for (svg in matrix) {
            val path = parse(svg)
            for ((si, seg) in path.segments.withIndex()) {
                if (seg is Segment.Move || seg is Segment.Arc) continue
                for (t in listOf(0.01, 0.05, 0.3, 0.5, 0.8, 0.95, 0.99)) {
                    val split = assertNotNull(MotionPathEditing.insertPoint(path, si, t), "$svg segment $si")
                    val anchor = MotionPathEditing.anchorIndexOf(split, si)
                    assertTrue(MotionPathEditing.canRemovePoint(split, anchor), "$svg segment $si")
                    val joined = assertNotNull(MotionPathEditing.removePoint(split, anchor), "$svg segment $si at $t")
                    assertEquals(path.segments.size, joined.segments.size)
                    val p0 = MotionPathEditing.startOf(path, si)
                    for (k in 0..20) {
                        val u = k / 20.0
                        assertNear(MotionPathEditing.pointAt(p0, seg, u), MotionPathEditing.pointAt(p0, joined.segments[si], u), 1e-6)
                    }
                    assertEquals(path.toSvg(), joined.toSvg(), "$svg segment $si at $t")
                    roundTrips(joined)
                }
            }
        }
    }

    @Test
    fun `a split right next to an end still joins back exactly`() {
        val path = parse("M 0 0 C 100 0 300 100 400 0")
        for (t in listOf(0.01, 0.05, 0.95, 0.99)) {
            val split = assertNotNull(MotionPathEditing.insertPoint(path, 1, t))
            val joined = assertNotNull(MotionPathEditing.removePoint(split, MotionPathEditing.anchorIndexOf(split, 1)))
            val c = joined.segments[1] as Segment.Cubic
            assertNear(Point(100.0, 0.0), c.c1)
            assertNear(Point(300.0, 100.0), c.c2)
        }
    }

    @Test
    fun `removing a point whose control was dragged close to it keeps the path near the author's curve`() {
        val original = parse("M 0 0 C 100 -100 300 -100 400 0")
        val split = assertNotNull(MotionPathEditing.insertPoint(original, 1, 0.5))
        val incoming = split.handles().first { !it.isAnchor && it.point == Point(125.0, -75.0) }
        // Along the tangent, almost onto the point at (200, -75). The other control keeps its length.
        val dragged = assertNotNull(MotionPathEditing.moveControl(split, incoming.index, Point(195.0, -75.0)))
        val anchor = MotionPathEditing.anchorIndexOf(dragged, 1)
        assertTrue(MotionPathEditing.isSmooth(dragged, anchor))

        val joined = assertNotNull(MotionPathEditing.removePoint(dragged, anchor))

        val c = assertIs<Segment.Cubic>(joined.segments[1])
        assertNear(Point(100.0, -100.0), c.c1)
        assertNear(Point(300.0, -100.0), c.c2)
    }

    @Test
    fun `a point that was added and then moved still joins back into the original segment`() {
        val original = parse("M 0 0 C 100 -100 300 -100 400 0")
        for (t in listOf(0.3, 0.5, 0.7)) {
            val split = assertNotNull(MotionPathEditing.insertPoint(original, 1, t))
            val anchor = MotionPathEditing.anchorIndexOf(split, 1)
            val moved = assertNotNull(MotionPathEditing.nudge(split, anchor, Point(30.0, -60.0)))
            val c = assertIs<Segment.Cubic>(assertNotNull(MotionPathEditing.removePoint(moved, anchor)).segments[1])
            assertNear(Point(100.0, -100.0), c.c1)
            assertNear(Point(300.0, -100.0), c.c2)
        }
    }

    @Test
    fun `a split stored with two decimals and close to an end still joins back near the original`() {
        val original = parse("M 0 0 C 300 -900 100 900 400 0")
        for (t in listOf(0.05, 0.95)) {
            val stored = parse(assertNotNull(MotionPathEditing.insertPoint(original, 1, t)).toSvg())
            val joined = assertNotNull(MotionPathEditing.removePoint(stored, MotionPathEditing.anchorIndexOf(stored, 1)))
            val c = assertIs<Segment.Cubic>(joined.segments[1])
            assertNear(Point(300.0, -900.0), c.c1, 2.0)
            assertNear(Point(100.0, 900.0), c.c2, 2.0)
        }
    }

    @Test
    fun `a split keeps the shape within a millionth at every sample`() {
        val path = parse("M 0 0 C 500 0 620 -400 1120 -400")
        for (t in listOf(0.1, 0.25, 0.5, 0.75, 0.9)) {
            val split = assertNotNull(MotionPathEditing.insertPoint(path, 1, t))
            val p0 = Point(0.0, 0.0)
            for (k in 0..100) {
                val u = k / 100.0
                val expected = MotionPathEditing.pointAt(p0, path.segments[1], u)
                val actual = if (u <= t) {
                    MotionPathEditing.pointAt(p0, split.segments[1], u / t)
                } else {
                    MotionPathEditing.pointAt(split.segments[1].end, split.segments[2], (u - t) / (1 - t))
                }
                assertNear(expected, actual, 1e-6)
            }
        }
    }

    @Test
    fun `the end of the move can never be removed`() {
        for (svg in matrix) {
            val path = parse(svg)
            val last = path.handles().last { it.isAnchor }.index
            assertFalse(MotionPathEditing.canRemovePoint(path, last), svg)
            assertNull(MotionPathEditing.removePoint(path, last), svg)
        }
        val single = parse("M 0 0 C 100 0 200 100 200 200")
        assertTrue(single.handles().none { it.isAnchor && MotionPathEditing.canRemovePoint(single, it.index) })
    }

    @Test
    fun `nudging moves every point of every command by exactly the step`() {
        val step = Point(1.0, -10.0)
        for (svg in matrix) {
            val path = parse(svg)
            for (h in path.handles()) {
                val moved = assertNotNull(MotionPathEditing.nudge(path, h.index, step), "$svg handle ${h.index}")
                val after = moved.handles().first { it.index == h.index }
                assertNear(Point(h.point.x + step.x, h.point.y + step.y), after.point)
                roundTrips(moved)
            }
        }
        assertNull(MotionPathEditing.nudge(parse(smoothS), 99, step))
    }

    @Test
    fun `nudging a control of a smooth point keeps it smooth`() {
        val path = parse(smoothS)
        val c = path.handles().first { !it.isAnchor && it.index == 2 }
        val moved = assertNotNull(MotionPathEditing.nudge(path, c.index, Point(0.0, 10.0)))
        assertTrue(MotionPathEditing.isSmooth(moved, MotionPathEditing.anchorIndexOf(moved, 1)))
    }

    @Test
    fun `Corner Point is offered only when a control is pulled out`() {
        val lines = parse("M 0 0 L 100 0 L 200 100")
        val anchor = lines.handles().first().index
        assertFalse(MotionPathEditing.canMakeCorner(lines, anchor), "straight sides are a corner already")
        val smooth = assertNotNull(MotionPathEditing.makeSmooth(lines, anchor))
        val smoothAnchor = MotionPathEditing.anchorIndexOf(smooth, 1)
        assertTrue(MotionPathEditing.canMakeCorner(smooth, smoothAnchor))
        val corner = assertNotNull(MotionPathEditing.makeCorner(smooth, smoothAnchor))
        assertFalse(MotionPathEditing.canMakeCorner(corner, MotionPathEditing.anchorIndexOf(corner, 1)))
    }

    @Test
    fun `Shift from the start path keeps the tangent after the control reaches its anchor`() {
        val start = parse("M 0 0 C 100 0 200 100 200 200")
        val c1 = start.handles().first().index
        for (probe in listOf(Point(-10.0, 20.0), Point(-20.0, 30.0))) {
            val moved = assertNotNull(MotionPathEditing.moveControl(start, c1, probe, keepOnTangent = true))
            assertEquals(Point(0.0, 0.0), (moved.segments[1] as Segment.Cubic).c1, "clamped on the anchor for $probe")
        }
    }
}
