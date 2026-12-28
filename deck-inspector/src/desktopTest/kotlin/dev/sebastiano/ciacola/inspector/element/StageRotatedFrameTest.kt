package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.Affine2D
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeDrawTransform
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import java.awt.Cursor
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The turned selection frame, as in Keynote: a turned node's outline and handles follow the node,
 * and a handle drag resizes it along its own axes with the opposite handle held in place.
 */
class StageRotatedFrameTest {

    private val layout = Rect(400f, 200f, 800f, 400f)

    private fun node(rotation: Double, scale: ScaleValue? = null) = NodeSpec(
        id = "box",
        frame = FrameSpec(x = 400.0, y = 200.0, w = 400.0, h = 200.0),
        rotation = rotation,
        scale = scale,
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    /** The turned frame [n] draws at when it is laid out at [r], through the renderer's own transform. */
    private fun forwardOf(n: NodeSpec): (Rect) -> StageQuad? = { r -> turnedStageQuadOf(NodeDrawTransform.matrix(n, r), r.width, r.height) }

    /** [p] turned [degrees] clockwise (y down) about [pivot]. */
    private fun turn(p: Offset, pivot: Offset, degrees: Double): Offset {
        val a = Math.toRadians(degrees)
        val v = p - pivot
        return pivot + Offset((v.x * cos(a) - v.y * sin(a)).toFloat(), (v.x * sin(a) + v.y * cos(a)).toFloat())
    }

    private fun assertNear(expected: Offset, actual: Offset, message: String, tolerance: Float = 0.01f) {
        assertTrue((expected - actual).getDistance() <= tolerance, "$message: expected $expected, got $actual")
    }

    /** The stage point of the normalised local position ([nx], [ny]) of [frame] turned [degrees] about its centre. */
    private fun pointOf(frame: FrameSpec, degrees: Double, nx: Double, ny: Double): Offset {
        val x = frame.x!!
        val y = frame.y!!
        val w = frame.w!!
        val h = frame.h ?: 200.0
        val center = Offset((x + w / 2).toFloat(), (y + h / 2).toFloat())
        return turn(Offset((x + w * nx).toFloat(), (y + h * ny).toFloat()), center, degrees)
    }

    @Test
    fun `a level, scaled or flipped box keeps the axis aligned frame`() {
        assertNull(turnedStageQuadOf(Affine2D.Identity, 400f, 200f))
        assertNull(turnedStageQuadOf(Affine2D.scale(2.0, 0.5), 400f, 200f))
        assertNull(turnedStageQuadOf(Affine2D.scale(-1.0, 1.0), 400f, 200f), "a mirror alone is no turn")
        assertNotNull(turnedStageQuadOf(Affine2D.rotationDegrees(30.0), 400f, 200f))
        assertNotNull(turnedStageQuadOf(Affine2D.rotationDegrees(180.0), 400f, 200f), "a half turn still turns the handles")
        // A turned child of a non-uniformly scaled parent is sheared: no rectangle to draw.
        assertNull(turnedStageQuadOf(Affine2D.scale(2.0, 1.0) * Affine2D.rotationDegrees(30.0), 400f, 200f))
    }

    @Test
    fun `the turned frame is the node's box turned about its centre`() {
        val quad = assertNotNull(forwardOf(node(30.0))(layout))
        val center = Offset(600f, 300f)
        assertNear(center, quad.center, "centre")
        assertNear(Offset(476.79f, 113.40f), quad.corners[0], "top-left corner", tolerance = 0.02f)
        assertNear(turn(Offset(800f, 200f), center, 30.0), quad.corners[1], "top-right corner")
        assertNear(turn(Offset(800f, 400f), center, 30.0), quad.corners[2], "bottom-right corner")
        assertNear(turn(Offset(400f, 400f), center, 30.0), quad.corners[3], "bottom-left corner")
        assertEquals(30.0, quad.angleDegrees, 1e-4)
        assertEquals(400f, quad.width, 0.01f)
        assertEquals(200f, quad.height, 0.01f)
    }

    @Test
    fun `the turned frame takes the pointer inside it, not in the corners of its bounds`() {
        val quad = assertNotNull(forwardOf(node(30.0))(layout))
        assertTrue(quad.contains(Offset(600f, 300f)), "the centre")
        val bounds = quad.bounds
        val corner = Offset(bounds.left + 5f, bounds.top + 5f)
        assertTrue(bounds.contains(corner), "the point is inside the axis-aligned bounds")
        assertFalse(quad.contains(corner), "but outside the turned frame")
        // Just outside the top edge, along the node's own y axis.
        val outside = quad.pointAt(0.5f, 0f) - quad.axisY * 5f
        assertFalse(quad.contains(outside))
        assertTrue(quad.contains(outside, marginStage = 8f), "within the slack")
    }

    @Test
    fun `handles sit on the turned corners and edges, pushed out along the node's axes`() {
        val quad = assertNotNull(forwardOf(node(30.0))(layout))
        val push = 4f + 8f / 2f
        val ne = stageHandleCenter(StageResizeHandle.NE, quad, outsetPx = 4f, handlePx = 8f)
        assertNear(quad.corners[1] + quad.axisX * push - quad.axisY * push, ne, "NE")
        val s = stageHandleCenter(StageResizeHandle.S, quad, outsetPx = 4f, handlePx = 8f)
        assertNear(quad.pointAt(0.5f, 1f) + quad.axisY * push, s, "S")
        // A level frame places them as the axis-aligned code does.
        val level = StageQuad(Offset(400f, 200f), Offset(400f, 0f), Offset(0f, 200f))
        for (handle in StageResizeHandle.entries) {
            assertNear(stageHandleCenter(handle, layout, 4f, 8f), stageHandleCenter(handle, level, 4f, 8f), handle.name)
        }
    }

    @Test
    fun `a turned handle shows the resize arrow for the way it drags`() {
        val level = StageQuad(Offset.Zero, Offset(400f, 0f), Offset(0f, 200f))
        for (handle in StageResizeHandle.entries) {
            assertEquals(handle.awtCursor, resizeCursorFor(stageHandleDirection(handle, level)), handle.name)
        }
        val quarter = assertNotNull(forwardOf(node(90.0))(layout))
        assertEquals(Cursor.S_RESIZE_CURSOR, resizeCursorFor(stageHandleDirection(StageResizeHandle.E, quarter)), "E points down at 90°")
        assertEquals(Cursor.SW_RESIZE_CURSOR, resizeCursorFor(stageHandleDirection(StageResizeHandle.SE, quarter)))
        val eighth = assertNotNull(forwardOf(node(45.0))(layout))
        assertEquals(Cursor.SE_RESIZE_CURSOR, resizeCursorFor(stageHandleDirection(StageResizeHandle.E, eighth)))
    }

    @Test
    fun `resizing a turned node from a corner keeps the opposite corner fixed`() {
        val n = node(30.0)
        val start = FrameSpec(x = 400.0, y = 200.0, w = 400.0, h = 200.0)
        // 60 along the node's x axis and 40 along its y axis, on screen.
        val delta = turn(Offset(60f, 40f), Offset.Zero, 30.0)
        val next = assertNotNull(computeTurnedResizedFrame(StageResizeHandle.SE, layout, forwardOf(n), delta))
        assertEquals(460.0, next.w!!, 0.01)
        assertEquals(240.0, next.h!!, 0.01)
        assertNear(pointOf(start, 30.0, 0.0, 0.0), pointOf(next, 30.0, 0.0, 0.0), "the NW corner stays", tolerance = 0.05f)
        assertNear(pointOf(start, 30.0, 1.0, 1.0) + delta, pointOf(next, 30.0, 1.0, 1.0), "the SE corner follows the pointer", tolerance = 0.05f)

        // The same from the NW corner keeps SE.
        val back = turn(Offset(-30f, -20f), Offset.Zero, 30.0)
        val nw = assertNotNull(computeTurnedResizedFrame(StageResizeHandle.NW, layout, forwardOf(n), back))
        assertEquals(430.0, nw.w!!, 0.01)
        assertEquals(220.0, nw.h!!, 0.01)
        assertNear(pointOf(start, 30.0, 1.0, 1.0), pointOf(nw, 30.0, 1.0, 1.0), "the SE corner stays", tolerance = 0.05f)
    }

    @Test
    fun `a turned side handle changes only its own axis and keeps the opposite side`() {
        val n = node(30.0)
        val start = FrameSpec(x = 400.0, y = 200.0, w = 400.0, h = 200.0)
        // 50 along the node's x axis, plus 70 across it that the E handle ignores.
        val delta = turn(Offset(50f, 70f), Offset.Zero, 30.0)
        val next = assertNotNull(computeTurnedResizedFrame(StageResizeHandle.E, layout, forwardOf(n), delta))
        assertEquals(450.0, next.w!!, 0.01)
        assertEquals(200.0, next.h!!, 0.01)
        assertNear(pointOf(start, 30.0, 0.0, 0.5), pointOf(next, 30.0, 0.0, 0.5), "the W edge stays", tolerance = 0.05f)
    }

    @Test
    fun `a turned text box that wraps keeps its fixed edge and its top edge`() {
        val n = node(30.0)
        val start = FrameSpec(x = 400.0, y = 200.0, w = 400.0, h = 200.0)
        // Narrower than 400 the text takes one more line; wider than 450 it takes one less.
        val heightAt = { width: Double -> if (width < 400.0) 260.0 else if (width > 450.0) 140.0 else 200.0 }
        // The change along the node's x axis, and the corner on the fixed edge.
        for ((handle, dx, fixed) in listOf(
            Triple(StageResizeHandle.E, -50f, 0.0),
            Triple(StageResizeHandle.W, 50f, 1.0),
            Triple(StageResizeHandle.E, 100f, 0.0),
            Triple(StageResizeHandle.W, -100f, 1.0),
        )) {
            val what = "${handle.name} by $dx"
            val next = assertNotNull(
                computeTurnedResizedFrame(
                    handle,
                    layout,
                    forwardOf(n),
                    deltaStage = turn(Offset(dx, 0f), Offset.Zero, 30.0),
                    heightForWidth = heightAt,
                    widthOnly = true,
                ),
            )
            val width = if (dx * (if (handle == StageResizeHandle.E) 1 else -1) < 0) 350.0 else 500.0
            assertEquals(width, next.w!!, 0.01, what)
            assertNull(next.h, "$what: a text box stores no height")
            val drawn = next.copy(h = heightAt(width))
            assertNear(pointOf(start, 30.0, fixed, 0.0), pointOf(drawn, 30.0, fixed, 0.0), "$what: the fixed top corner stays", tolerance = 0.05f)
            // 100 units down the fixed edge, which is where the opposite handle was.
            val along = pointOf(drawn, 30.0, fixed, 100.0 / drawn.h!!)
            assertNear(pointOf(start, 30.0, fixed, 0.5), along, "$what: the fixed edge stays on its line", tolerance = 0.05f)
        }
    }

    @Test
    fun `option resizes a turned node about its centre`() {
        val n = node(30.0)
        val delta = turn(Offset(20f, 10f), Offset.Zero, 30.0)
        val next = assertNotNull(computeTurnedResizedFrame(StageResizeHandle.SE, layout, forwardOf(n), delta, symmetric = true))
        assertEquals(440.0, next.w!!, 0.01)
        assertEquals(220.0, next.h!!, 0.01)
        assertNear(Offset(600f, 300f), pointOf(next, 30.0, 0.5, 0.5), "the centre stays", tolerance = 0.05f)
    }

    @Test
    fun `a turned resize stops at the minimum size with the opposite corner still fixed`() {
        val n = node(-60.0)
        val start = FrameSpec(x = 400.0, y = 200.0, w = 400.0, h = 200.0)
        val delta = turn(Offset(-1000f, -1000f), Offset.Zero, -60.0)
        val next = assertNotNull(computeTurnedResizedFrame(StageResizeHandle.SE, layout, forwardOf(n), delta))
        assertEquals(24.0, next.w!!, 0.01)
        assertEquals(24.0, next.h!!, 0.01)
        assertNear(pointOf(start, -60.0, 0.0, 0.0), pointOf(next, -60.0, 0.0, 0.0), "the NW corner stays", tolerance = 0.05f)
    }

    @Test
    fun `a turned and scaled node resizes by the pointer delta divided by its scale`() {
        val n = node(30.0, scale = ScaleValue.Uniform(2.0))
        val start = assertNotNull(forwardOf(n)(layout))
        // 80 on screen along the node's x axis is 40 of its own units.
        val delta = turn(Offset(80f, 0f), Offset.Zero, 30.0)
        val next = assertNotNull(computeTurnedResizedFrame(StageResizeHandle.E, layout, forwardOf(n), delta))
        assertEquals(440.0, next.w!!, 0.01)
        val after = assertNotNull(forwardOf(n)(Rect(next.x!!.toFloat(), next.y!!.toFloat(), (next.x!! + next.w!!).toFloat(), (next.y!! + next.h!!).toFloat())))
        assertNear(start.pointAt(0f, 0.5f), after.pointAt(0f, 0.5f), "the drawn W edge stays", tolerance = 0.05f)
    }

    @Test
    fun `a turned line without a height follows the pointer across it at the scale of its y axis`() =
        assertFollowsAcross(Rect(400f, 300f, 800f, 300f), across = Offset(0f, 60f), width = 400.0, height = 60.0)

    @Test
    fun `a turned line without a width follows the pointer across it at the scale of its x axis`() =
        assertFollowsAcross(Rect(600f, 100f, 600f, 500f), across = Offset(60f, 0f), width = 30.0, height = 400.0)

    /** Drags the corners of [line], drawn at twice its width and at its own height, by [across] on screen. */
    private fun assertFollowsAcross(line: Rect, across: Offset, width: Double, height: Double) {
        val forward = forwardOf(node(30.0, scale = ScaleValue.NonUniform(2.0, 1.0)))
        for ((handle, fixed) in listOf(StageResizeHandle.SE to 0f, StageResizeHandle.NW to 1f)) {
            val what = handle.name
            val delta = turn(if (handle == StageResizeHandle.SE) across else across * -1f, Offset.Zero, 30.0)
            val next = assertNotNull(computeTurnedResizedFrame(handle, line, forward, delta), what)
            assertEquals(width, next.w!!, 0.01, what)
            assertEquals(height, next.h!!, 0.01, what)
            val box = Rect(Offset(next.x!!.toFloat(), next.y!!.toFloat()), Size(next.w!!.toFloat(), next.h!!.toFloat()))
            val start = assertNotNull(forward(line))
            val after = assertNotNull(forward(box))
            assertNear(start.pointAt(fixed, fixed), after.pointAt(fixed, fixed), "$what: the opposite corner stays", tolerance = 0.05f)
            assertNear(start.pointAt(1f - fixed, 1f - fixed) + delta, after.pointAt(1f - fixed, 1f - fixed), "$what: this corner follows", tolerance = 0.05f)
        }
    }

    @Test
    fun `the angle tooltip sits beside the pointer and flips at the stage edges`() {
        val size = Size(40f, 20f)
        val stage = Size(1000f, 600f)
        assertEquals(Offset(516f, 316f), computePointerTooltipPlacement(Offset(500f, 300f), size, stage, gapPx = 16f))
        assertEquals(Offset(944f - 40f, 316f), computePointerTooltipPlacement(Offset(960f, 300f), size, stage, gapPx = 16f), "flips left")
        assertEquals(Offset(516f, 590f - 16f - 20f), computePointerTooltipPlacement(Offset(500f, 590f), size, stage, gapPx = 16f), "flips up")
    }

    @Test
    fun `the rotate cursor is drawn crisp at 1x and 2x`() {
        for (size in listOf(24, 48)) {
            val image = StageRotateCursor.drawImage(size)
            assertEquals(size, image.width)
            assertEquals(0, image.getRGB(0, 0) ushr 24, "the corner is clear")
            // The arc's top crosses the middle column a third of the way down.
            val opaqueBlack = (0 until size).count { y ->
                val argb = image.getRGB(size / 2, y)
                (argb ushr 24) > 200 && (argb and 0xFFFFFF) < 0x404040
            }
            assertTrue(opaqueBlack >= 1, "the black arrow crosses the middle at ${size}px")
        }
    }
}
