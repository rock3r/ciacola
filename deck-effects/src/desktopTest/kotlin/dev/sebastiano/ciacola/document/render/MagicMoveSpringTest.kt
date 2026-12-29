package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A Magic Move on a loose spring goes past its end and comes back, as a `change` build does. */
class MagicMoveSpringTest {

    private fun box(x: Double, w: Double = 100.0) = NodeSpec(
        id = "box",
        frame = FrameSpec(x = x, y = 70.0, w = w, h = 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FF0000")),
    )

    private fun group(child: NodeSpec) = NodeSpec(
        id = "group",
        frame = FrameSpec(0.0, 0.0, 600.0, 240.0),
        stack = ContainerPayload(children = listOf(child)),
    )

    /** The red columns in the middle row when the spring is furthest past its end, and when the move ends. */
    private fun redAtPeakAndEnd(from: NodeSpec, to: NodeSpec): Pair<List<Int>, List<Int>> {
        val black = Fill.Solid("#000000")
        val spring = Curve.Spring(damping = 0.3, stiffness = 200.0)
        val doc = DeckDocument(
            id = "spring",
            stage = compactStage(600, 240),
            slides = listOf(
                SlideSpec(id = "a", background = black, transition = TransitionSpec(type = TransitionType.MagicMove, curve = spring), nodes = listOf(from)),
                SlideSpec(id = "b", background = black, nodes = listOf(to)),
            ),
        )
        val peak = PEAK_MS / SegmentPlanner.planTransition(doc, "a", "b").segmentMs
        fun RenderedFrame.red(): List<Int> = (0 until width).filter { x -> pixelRgba(x, 120).let { it[0] > 128 && it[1] < 64 } }
        return DocumentStageHarness(doc).use { h ->
            h.settle(4)
            val cross = h.crossFromStateIndex(0)
            h.seekSegment(cross, peak).red() to h.seekSegment(cross, 1f).red()
        }
    }

    @Test
    fun `an element goes past its new place and comes back`() {
        val (peak, end) = redAtPeakAndEnd(box(x = 100.0), box(x = 300.0))
        assertEquals(374.0, peak.first().toDouble(), 3.0, "furthest left edge")
        assertEquals(300, end.first(), "left edge at the end")
    }

    @Test
    fun `an element grows past its new width and comes back`() {
        val (peak, end) = redAtPeakAndEnd(box(x = 100.0), box(x = 100.0, w = 300.0))
        assertEquals(374.0, peak.size.toDouble(), 3.0, "greatest width")
        assertEquals(300, end.size, "width at the end")
    }

    @Test
    fun `a child of a container goes past its new place and comes back`() {
        val (peak, end) = redAtPeakAndEnd(group(box(x = 100.0)), group(box(x = 300.0)))
        assertEquals(374.0, peak.first().toDouble(), 3.0, "furthest left edge")
        assertEquals(300, end.first(), "left edge at the end")
    }

    @Test
    fun `an element that shrinks does not turn over`() {
        val (peak, end) = redAtPeakAndEnd(box(x = 100.0), box(x = 100.0).copy(scale = ScaleValue.Uniform(0.1)))
        assertTrue(peak.isEmpty(), "nothing is left of it past the end: $peak")
        assertEquals(10.0, end.size.toDouble(), 2.0, "width at the end")
    }

    private companion object {
        /** When this spring is furthest past its end: by 37% of the way. */
        const val PEAK_MS = 233f
    }
}
