package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An orthogonal line between the same side of two elements goes around them, not through them. */
class ConnectorSameSideTest {

    private val black = Fill.Solid("#000000")
    private val registry = StageInspectionRegistry()
    private val a = Rect(100f, 100f, 180f, 160f)
    private val b = Rect(300f, 140f, 380f, 200f)

    private fun box(id: String, area: Rect) = NodeSpec(
        id = id,
        frame = FrameSpec(area.left.toDouble(), area.top.toDouble(), area.width.toDouble(), area.height.toDouble()),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = black),
    )

    private fun link(from: String, to: String, fromSide: String, toSide: String, builds: List<Build> = emptyList(), style: String = "orthogonal") = NodeSpec(
        id = "link",
        connector = ConnectorPayload(
            from = from,
            to = to,
            fromAnchor = fromSide,
            toAnchor = toSide,
            style = style,
            stroke = StrokeSpec(color = "#FFFFFF", width = 4.0),
        ),
        builds = builds,
    )

    private fun harness(vararg nodes: NodeSpec, beats: Int = 1) = DocumentStageHarness(
        DeckDocument(
            id = "same-side",
            stage = compactStage(480, 320),
            slides = listOf(SlideSpec(id = "s", background = black, beats = List(beats) { BeatSpec() }, nodes = nodes.toList())),
        ),
        inspectionRegistry = registry,
    )

    private fun lineTouches(area: Rect): Boolean = checkNotNull(registry.drawnLineOf("link")) { "the line is not drawn" }.touches(area)

    @Test
    fun `the line is outside both elements`() {
        // Between the elements, but past both of them on the side of the line.
        val outside = mapOf(
            "top" to Rect(238f, 40f, 242f, 96f),
            "bottom" to Rect(238f, 204f, 242f, 260f),
            "left" to Rect(40f, 148f, 96f, 152f),
            "right" to Rect(384f, 134f, 440f, 138f),
        )
        for ((side, area) in outside) {
            harness(box("a", a), box("b", b), link("a", "b", side, side)).use { h ->
                h.settle(6)
                // The stroke is 4 wide and its ends are on the edges.
                assertEquals(listOf(false, false), listOf(a, b).map { lineTouches(it.deflate(5f)) }, "through the elements, $side")
                assertTrue(lineTouches(area), "past the elements, $side")
            }
        }
    }

    @Test
    fun `the arrowhead points at the element from outside`() {
        harness(box("a", a), box("b", b), link("b", "a", "top", "top")).use { h ->
            h.settle(6)
            // The tip is on the top edge of `a`, at (140, 100). A head pointing down is above it.
            assertEquals(listOf(true, false), listOf(85f, 115f).map { y -> lineTouches(Rect(Offset(135f, y), radius = 1f)) })
        }
    }

    @Test
    fun `Line Draw follows the line around the elements`() {
        val draw = Build.Enter(beat = 1, effect = "lineDraw", durationMs = 1000, curve = Curve.Linear)
        harness(box("a", a), box("b", b), link("a", "b", "top", "top", listOf(draw)), beats = 2).use { h ->
            h.settle(6)
            h.seekSegment(h.valueStateIndex(0, 0), 0.5f)
            assertTrue(lineTouches(Rect(178f, 40f, 182f, 96f)), "the first half is drawn above the elements")
            assertEquals(false, lineTouches(Rect(330f, 100f, 350f, 138f)), "the last part is not drawn yet")
        }
    }

    @Test
    fun `a group that is half transparent does not cut the line above it`() {
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(100.0, 100.0, 280.0, 100.0),
            opacity = 0.5,
            stack = ContainerPayload(
                children = listOf(
                    box("a", Rect(0f, 0f, 80f, 60f)),
                    box("b", Rect(200f, 0f, 280f, 60f)),
                    link("a", "b", "top", "top"),
                ),
            ),
        )
        harness(group).use { h ->
            val frame = h.settle(6)
            assertTrue((40..94).any { y -> frame.pixelColor(240, y).red > 0.3f }, "no line above the group")
        }
    }

    @Test
    fun `a group that is half transparent does not cut the curve above it`() {
        for (side in listOf("top", "bottom")) {
            // The highest or lowest row of the curve, halfway between its ends.
            fun edge(opacity: Double): Int {
                val group = NodeSpec(
                    id = "group",
                    frame = FrameSpec(100.0, 110.0, 280.0, 60.0),
                    opacity = opacity,
                    stack = ContainerPayload(
                        children = listOf(
                            box("a", Rect(0f, 0f, 80f, 60f)),
                            box("b", Rect(200f, 0f, 280f, 60f)),
                            link("a", "b", side, side, style = "curvedArrow"),
                        ),
                    ),
                )
                return harness(group).use { h ->
                    val frame = h.settle(6)
                    val rows = (0 until 320).filter { y -> frame.pixelColor(240, y).red > 0.2f }
                    assertTrue(rows.isNotEmpty(), "no curve at the $side with opacity $opacity")
                    if (side == "top") rows.first() else rows.last()
                }
            }
            val solid = edge(1.0)
            assertTrue(if (side == "top") solid < 80 else solid > 200, "the curve goes far outside the group, was $solid")
            assertEquals(solid.toDouble(), edge(0.5).toDouble(), 2.0, "the edge of the curve at the $side")
        }
    }

    @Test
    fun `sides that face each other still bend halfway`() {
        harness(box("a", a), box("b", b), link("a", "b", "right", "left")).use { h ->
            h.settle(6)
            assertTrue(lineTouches(Rect(238f, 145f, 242f, 155f)))
        }
    }

    @Test
    fun `sides that face away from each other still bend halfway`() {
        harness(box("a", a), box("b", b), link("a", "b", "left", "right")).use { h ->
            h.settle(6)
            assertTrue(lineTouches(Rect(238f, 145f, 242f, 155f)))
        }
    }
}
