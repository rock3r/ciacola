package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.FrameSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** `⌥` resizes around the frame's centre, and a text box resizes only its width. */
class SymmetricAndTextBoxResizeTest {

    private val start = FrameSpec(x = 100.0, y = 200.0, w = 400.0, h = 100.0)

    @Test
    fun `a symmetric side drag moves both sides of its axis`() {
        val east = computeResizedFrame(StageResizeHandle.E, start, 50.0, 30.0, symmetric = true)
        assertEquals(FrameSpec(x = 50.0, y = 200.0, w = 500.0, h = 100.0), east, "both sides grow by 50, the height stays")

        val west = computeResizedFrame(StageResizeHandle.W, start, 50.0, 0.0, symmetric = true)
        assertEquals(FrameSpec(x = 150.0, y = 200.0, w = 300.0, h = 100.0), west, "dragging the left side in narrows both sides")
    }

    @Test
    fun `a symmetric corner drag moves all four sides`() {
        val next = computeResizedFrame(StageResizeHandle.SE, start, 20.0, 10.0, symmetric = true)
        assertEquals(FrameSpec(x = 80.0, y = 190.0, w = 440.0, h = 120.0), next)
        val centreX = next.x!! + next.w!! / 2.0
        val centreY = next.y!! + next.h!! / 2.0
        assertEquals(300.0, centreX)
        assertEquals(250.0, centreY)
    }

    @Test
    fun `a symmetric drag keeps the centre at the minimum size`() {
        val next = computeResizedFrame(StageResizeHandle.E, start, -500.0, 0.0, symmetric = true)
        assertEquals(24.0, next.w)
        assertEquals(288.0, next.x, "the 24-unit frame stays centred on 300")
    }

    @Test
    fun `releasing the option key mid drag goes back to the one-sided resize`() {
        // The gesture recomputes from its start frame on every event, so toggling ⌥ only changes the math.
        val withOption = computeResizedFrame(StageResizeHandle.E, start, 50.0, 0.0, symmetric = true)
        val without = computeResizedFrame(StageResizeHandle.E, start, 50.0, 0.0, symmetric = false)
        assertEquals(50.0, withOption.x)
        assertEquals(FrameSpec(x = 100.0, y = 200.0, w = 450.0, h = 100.0), without, "the left side is back where it started")
    }

    @Test
    fun `a text box resizes only its width and never stores a height`() {
        val box = FrameSpec(x = 100.0, y = 200.0, w = 400.0, h = 64.0)
        val east = computeResizedFrame(StageResizeHandle.E, box, -120.0, 40.0, widthOnly = true)
        assertEquals(280.0, east.w)
        assertEquals(100.0, east.x)
        assertEquals(200.0, east.y)
        assertNull(east.h)

        val westSymmetric = computeResizedFrame(StageResizeHandle.W, box, -30.0, 0.0, symmetric = true, widthOnly = true)
        assertEquals(460.0, westSymmetric.w)
        assertEquals(70.0, westSymmetric.x)
        assertNull(westSymmetric.h)
    }

    @Test
    fun `symmetric edges cover both sides of the dragged axis`() {
        val edges = resizeEdgesFor(StageResizeHandle.E, symmetric = true)
        assertEquals(true, edges.left)
        assertEquals(true, edges.right)
        assertEquals(false, edges.top)
        assertEquals(false, edges.bottom)
    }
}
