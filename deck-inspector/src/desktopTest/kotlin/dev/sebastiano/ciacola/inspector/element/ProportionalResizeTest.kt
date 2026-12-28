package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeDrawTransform
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skiko.hostOs

/** The maths of a corner drag with Shift held: the frame keeps its proportions. */
class ProportionalResizeTest {

    private val start = FrameSpec(x = 100.0, y = 200.0, w = 400.0, h = 200.0)

    private fun drag(
        handle: StageResizeHandle,
        dx: Double,
        dy: Double,
        from: FrameSpec = start,
        symmetric: Boolean = false,
        textHeight: ((Double) -> Double)? = null,
    ): FrameSpec = computeResizedFrame(
        handle,
        from,
        dx,
        dy,
        minHeightForWidth = textHeight,
        symmetric = symmetric,
        proportions = proportionalSidesOf(from),
    )

    @Test
    fun `each corner grows in proportion with the opposite corner in place`() {
        assertEquals(FrameSpec(100.0, 200.0, 500.0, 250.0), drag(StageResizeHandle.SE, 100.0, 10.0))
        assertEquals(FrameSpec(0.0, 150.0, 500.0, 250.0), drag(StageResizeHandle.NW, -100.0, -10.0))
        assertEquals(FrameSpec(100.0, 150.0, 500.0, 250.0), drag(StageResizeHandle.NE, 100.0, -10.0))
        assertEquals(FrameSpec(0.0, 200.0, 500.0, 250.0), drag(StageResizeHandle.SW, -100.0, 10.0))
    }

    @Test
    fun `each corner shrinks in proportion with the opposite corner in place`() {
        // The width goes to 75 % and the height to 90 %: the larger one decides.
        assertEquals(FrameSpec(100.0, 200.0, 360.0, 180.0), drag(StageResizeHandle.SE, -100.0, -20.0))
        assertEquals(FrameSpec(140.0, 220.0, 360.0, 180.0), drag(StageResizeHandle.NW, 100.0, 20.0))
        assertEquals(FrameSpec(100.0, 220.0, 360.0, 180.0), drag(StageResizeHandle.NE, -100.0, 20.0))
        assertEquals(FrameSpec(140.0, 200.0, 360.0, 180.0), drag(StageResizeHandle.SW, 100.0, -20.0))
    }

    @Test
    fun `the height decides when it is pulled further`() {
        assertEquals(FrameSpec(100.0, 200.0, 500.0, 250.0), drag(StageResizeHandle.SE, 20.0, 50.0))
    }

    @Test
    fun `both sides stop at the least size together`() {
        assertEquals(FrameSpec(100.0, 200.0, 48.0, 24.0), drag(StageResizeHandle.SE, -1000.0, -1000.0))
        assertEquals(FrameSpec(452.0, 376.0, 48.0, 24.0), drag(StageResizeHandle.NW, 1000.0, 1000.0))
    }

    @Test
    fun `a bar thinner than the least size grows in proportion and does not shrink`() {
        val bar = start.copy(w = 300.0, h = 10.0)
        assertEquals(bar.copy(w = 330.0, h = 11.0), drag(StageResizeHandle.SE, 30.0, 0.0, from = bar))
        assertEquals(bar, drag(StageResizeHandle.SE, -100.0, -5.0, from = bar))
    }

    @Test
    fun `with option the centre stays in place`() {
        assertEquals(FrameSpec(50.0, 175.0, 500.0, 250.0), drag(StageResizeHandle.SE, 50.0, 0.0, symmetric = true))
    }

    @Test
    fun `a line keeps its thickness and only gets longer`() {
        val line = start.copy(h = 4.0)
        assertEquals(line.copy(w = 500.0), drag(StageResizeHandle.SE, 100.0, 60.0, from = line))
        val upright = start.copy(w = 4.0)
        assertEquals(upright.copy(h = 260.0), drag(StageResizeHandle.SE, 100.0, 60.0, from = upright))
        assertEquals(ProportionalSides.WidthOnly, proportionalSidesOf(start.copy(h = 0.0)), "a frame without a height")
        assertEquals(ProportionalSides.WidthOnly, proportionalSidesOf(start.copy(h = 16.0), lineThickness = 20.0), "a thick stroke")
    }

    @Test
    fun `a text area stops in proportion where its text still fits`() {
        val heightAt = { width: Double -> 60_000.0 / width }
        val next = drag(StageResizeHandle.SE, -1000.0, -1000.0, textHeight = heightAt)
        val w = assertNotNull(next.w)
        val h = assertNotNull(next.h)
        assertEquals(346.5, w, 1.5)
        assertEquals(w / 2.0, h, 0.5, "the proportions stay")
        assertTrue(h >= heightAt(w), "the text fits")

        // It does not fit at the start either: the frame does not jump to a larger size.
        assertEquals(start, drag(StageResizeHandle.SE, -100.0, -100.0, textHeight = { 300.0 }))
        assertEquals(start.copy(w = 500.0, h = 250.0), drag(StageResizeHandle.SE, 100.0, 0.0, textHeight = { 300.0 }))
    }

    @Test
    fun `edge handles ignore shift`() {
        for (handle in StageResizeHandle.entries.filterNot { it.isCorner }) {
            assertEquals(computeResizedFrame(handle, start, 30.0, 40.0), drag(handle, 30.0, 40.0), handle.name)
        }
    }

    private fun space(target: Rect) = SmartGuideSpace(listOf(target), stageWidth = 1920f, stageHeight = 1080f)

    private fun snapped(target: Rect, from: FrameSpec, dx: Double, mods: PointerKeyboardModifiers): Pair<ResizeSnap, FrameSpec> {
        val snap = snapProportionalDelta(space(target), from.toRect(), StageResizeHandle.SE, dx, 0.0, viewportScale = 1f, mods = mods)
        return snap to drag(StageResizeHandle.SE, dx + snap.x, snap.y, from = from)
    }

    @Test
    fun `a snap sets one side and the other follows`() {
        val target = Rect(600f, 700f, 650f, 800f)
        val (_, next) = snapped(target, start, dx = 97.0, mods = PointerKeyboardModifiers())
        assertEquals(FrameSpec(100.0, 200.0, 500.0, 250.0), next, "the right edge meets the element at 600")

        val primary = PointerKeyboardModifiers(isMetaPressed = hostOs.isMacOS, isCtrlPressed = !hostOs.isMacOS)
        val (off, free) = snapped(target, start, dx = 97.0, mods = primary)
        assertTrue(off.suppressed)
        assertEquals(497.0, free.w, "the primary modifier turns the snap off")
        assertEquals(248.5, free.h)
    }

    @Test
    fun `a snap of the short side that moves the long side too far is left out`() {
        val wide = start.copy(w = 800.0, h = 80.0)
        // The bottom edge is at 288, 3 units from the element. To meet it, the right edge would move by 30.
        val (_, next) = snapped(Rect(1500f, 291f, 1600f, 391f), wide, dx = 80.0, mods = PointerKeyboardModifiers())
        assertEquals(wide.copy(w = 880.0, h = 88.0), next)
    }

    @Test
    fun `a turned element keeps its proportions along its own axes`() {
        val node = NodeSpec(id = "box", frame = start, rotation = 30.0, shape = ShapePayload(geometry = ShapeGeometry.Rect))
        val forward = { r: Rect -> turnedStageQuadOf(NodeDrawTransform.matrix(node, r), r.width, r.height) }
        val a = Math.toRadians(30.0)
        // 100 along its own x axis and 10 along its y axis.
        val delta = Offset((100 * cos(a) - 10 * sin(a)).toFloat(), (100 * sin(a) + 10 * cos(a)).toFloat())
        val next = assertNotNull(
            computeTurnedResizedFrame(StageResizeHandle.SE, start.toRect(), forward, delta, proportions = ProportionalSides.Both),
        )
        assertEquals(500.0, assertNotNull(next.w), 0.01)
        assertEquals(250.0, assertNotNull(next.h), 0.01)
        val fixed = assertNotNull(forward(start.toRect())).pointAt(0f, 0f)
        val after = assertNotNull(forward(next.toRect())).pointAt(0f, 0f)
        assertTrue((fixed - after).getDistance() <= 0.05f, "the opposite corner moved from $fixed to $after")
    }
}
