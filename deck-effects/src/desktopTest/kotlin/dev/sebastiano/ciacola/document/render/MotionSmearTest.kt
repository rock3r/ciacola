package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckClock
import dev.sebastiano.ciacola.document.DocSegment
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.effects.v2.LayerState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** How long a live motion blur is, from the places of an element just before, at and just after a moment. */
class MotionSmearTest {

    /** The corners of a 100 x 40 box at ([x], [y]) that is turned by [deg] and scaled by [scale] around its centre. */
    private fun box(x: Double, y: Double = 0.0, deg: Double = 0.0, scale: Double = 1.0): DoubleArray {
        val (c, s) = cos(deg * PI / 180) to sin(deg * PI / 180)
        return listOf(-50.0 to -20.0, 50.0 to -20.0, 50.0 to 20.0, -50.0 to 20.0).flatMap { (dx, dy) ->
            listOf(x + (dx * c - dy * s) * scale, y + (dx * s + dy * c) * scale)
        }.toDoubleArray()
    }

    private fun length(smear: MotionSmear) = hypot(smear.dx, smear.dy)

    @Test
    fun `a steady move is blurred over the whole way`() {
        val smear = assertNotNull(MotionSmear.of(box(0.0, 0.0), box(6.0, 8.0), box(12.0, 16.0)))
        assertEquals(12f, smear.dx, 0.001f)
        assertEquals(16f, smear.dy, 0.001f)
    }

    @Test
    fun `a turned box is blurred the way it goes, not the way it points`() {
        val smear = assertNotNull(MotionSmear.of(box(0.0, deg = 30.0), box(5.0, deg = 30.0), box(10.0, deg = 30.0)))
        assertEquals(10f, smear.dx, 0.001f)
        assertEquals(0f, smear.dy, 0.001f)
    }

    @Test
    fun `turning and growing on the spot have no blur`() {
        assertNull(MotionSmear.of(box(0.0, deg = 0.0), box(0.0, deg = 20.0), box(0.0, deg = 40.0)))
        assertNull(MotionSmear.of(box(0.0, scale = 1.0), box(0.0, scale = 1.5), box(0.0, scale = 2.0)))
    }

    @Test
    fun `a jump, the start and the end of a move, and a turn back have no blur`() {
        assertNull(MotionSmear.of(box(0.0), box(0.0), box(500.0)), "a jump comes")
        assertNull(MotionSmear.of(box(0.0), box(500.0), box(500.0)), "a jump just came")
        assertNull(MotionSmear.of(box(0.0), box(10.0), box(0.0)), "it turns back")
        assertNull(MotionSmear.of(box(0.0), box(Double.NaN), box(10.0)), "a number that is not usable")
    }

    @Test
    fun `the blur grows from nothing and has a longest length`() {
        assertNull(MotionSmear.of(box(0.0), box(0.5), box(1.0)))
        fun lengthFor(way: Double) = length(assertNotNull(MotionSmear.of(box(0.0), box(way / 2), box(way)), "$way"))
        assertTrue(lengthFor(1.05) < 0.05f, "it starts with almost nothing")
        assertEquals(3f, lengthFor(3.0), 0.001f)
        var last = 0f
        for (step in 11..40) {
            val now = lengthFor(step / 10.0)
            assertTrue(now > last && now - last < 0.4f, "no jump at $step: $last then $now")
            last = now
        }
        assertEquals(MotionSmear.MAX_LENGTH, lengthFor(500.0), 0.001f)
    }

    @Test
    fun `a slide that turns has no blur and one that moves keeps its edges`() {
        val size = Size(400f, 240f)
        fun at(x: Float) = LayerState(translationX = x)
        val smear = assertNotNull(slideSmear(at(-100f), at(-110f), at(-120f), size))
        assertEquals(-20f, smear.dx, 0.001f)
        assertEquals(-110f, assertNotNull(smear.slide).left, 0.001f)
        assertEquals(290f, assertNotNull(smear.slide).right, 0.001f)
        assertNull(slideSmear(at(-100f), at(-110f).copy(rotationY = 10f), at(-120f), size))
    }

    @Test
    fun `a moment near another one stays in its segment`() {
        val clock = DeckClock(DocSegment.Beat("s0", 0), t = 5f, effMs = 100f)
        assertEquals(0f, clock.near(-8f).t)
        assertEquals(13f, clock.near(8f).t)
        assertEquals(100f, clock.copy(t = 95f).near(8f).t)
        val rest = DeckClock(DocSegment.Rest("s0", 0), 0f, 0f)
        assertEquals(rest, rest.near(8f))
    }

    // ── What is inside the frame ────────────────────────────────────────────────────────────────

    private fun shape(x: Double, w: Double) =
        NodeSpec(id = "c", frame = FrameSpec(x, 0.0, w, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private fun stack(child: NodeSpec) =
        NodeSpec(id = "g", frame = FrameSpec(0.0, 0.0, 100.0, 40.0), stack = ContainerPayload(children = listOf(child)))

    @Test
    fun `a container knows whether a child can stick out of it`() {
        assertTrue(staysInFrame(shape(0.0, 100.0)))
        assertTrue(staysInFrame(stack(shape(10.0, 90.0))))
        assertFalse(staysInFrame(stack(shape(10.0, 100.0))))
        assertFalse(staysInFrame(stack(shape(-1.0, 50.0))))
        assertFalse(staysInFrame(stack(shape(10.0, 50.0).copy(rotation = 45.0))))
    }
}
