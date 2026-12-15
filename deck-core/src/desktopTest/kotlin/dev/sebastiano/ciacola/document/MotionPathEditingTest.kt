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
        assertEquals("M 0 0 C 50 -100 350 100 400 0", joined.toSvg())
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
        assertEquals(0.5, near.t, 0.02)
        assertEquals(3.0, near.distance, 0.1)
    }
}
