package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A connector ends on a line whose frame has no height or no width, also outside Studio. */
class ConnectorToFlatElementTest {

    /** A red connector from the right of a box, at (60, 120), to the left of a line in [frame]. */
    private fun harness(frame: FrameSpec, builds: List<Build> = emptyList()): DocumentStageHarness {
        val slide = SlideSpec(
            id = "s",
            background = Fill.Solid("#000000"),
            beats = listOf(BeatSpec(), BeatSpec()),
            nodes = listOf(
                NodeSpec(
                    id = "box",
                    frame = FrameSpec(20.0, 100.0, 40.0, 40.0),
                    shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#0000FF")),
                ),
                NodeSpec(
                    id = "line",
                    frame = frame,
                    shape = ShapePayload(geometry = ShapeGeometry.Line, stroke = StrokeSpec(color = "#00FF00", width = 4.0)),
                    builds = builds,
                ),
                NodeSpec(
                    id = "link",
                    connector = ConnectorPayload(
                        from = "box",
                        to = "line",
                        fromAnchor = "right",
                        toAnchor = "left",
                        style = "line",
                        stroke = StrokeSpec(color = "#FF0000", width = 6.0),
                    ),
                ),
            ),
        )
        return DocumentStageHarness(DeckDocument(id = "flat", stage = compactStage(400, 240), slides = listOf(slide)))
    }

    /** The middle of the connector at [x], or `null` when it does not draw there. */
    private fun RenderedFrame.connectorAt(x: Int): Double? =
        (0 until height).filter { y -> pixelRgba(x, y).let { it[0] > 200 && it[1] < 60 && it[2] < 60 } }.takeIf { it.isNotEmpty() }?.average()

    private fun assertConnectorAt(expected: Double, frame: RenderedFrame, message: String) {
        val y = assertNotNull(frame.connectorAt(130), "the connector draws $message")
        assertTrue(abs(y - expected) <= 3.0, "the connector is at $y and not at $expected $message")
    }

    @Test
    fun `a connector ends on a line without a height or a width`() {
        val frames = mapOf(
            "to a line without a height" to FrameSpec(200.0, 120.0, 160.0, 0.0),
            "to a line without a width" to FrameSpec(200.0, 40.0, 0.0, 160.0),
        )
        for ((message, frame) in frames) {
            harness(frame).use { h -> assertConnectorAt(119.5, h.settle(6), message) }
        }
    }

    @Test
    fun `a connector follows a line that loses its height`() {
        val flatten = Build.Change(
            beat = 1,
            durationMs = 1000,
            curve = Curve.Linear,
            set = buildJsonObject { put("frame", buildJsonObject { put("h", 0.0) }) },
        )
        harness(FrameSpec(200.0, 120.0, 160.0, 100.0), listOf(flatten)).use { h ->
            h.settle(6)
            val from = h.valueStateIndex(0, 0)
            // The left side of the line goes from (200, 170) to (200, 120). The connector is drawn halfway to it.
            assertConnectorAt(144.5, h.seekSegment(from, 0f), "before the change")
            assertConnectorAt(132.0, h.seekSegment(from, 0.5f), "halfway")
            assertConnectorAt(119.5, h.seekSegment(from, 1f), "on the last frame")
            assertConnectorAt(119.5, h.jumpAndSettle(Storyboard.Index(0, 1)), "after the change")
            assertConnectorAt(132.0, h.seekSegment(from, 0.5f), "on the way back")
        }
    }
}
