package dev.sebastiano.ciacola.document.render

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
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * An outgoing connector keeps its endpoint when the node it points at is paired by a `match` key
 * under a different id: that node travels as the destination id while its source is suppressed.
 */
class MagicMoveKeyedConnectorTest {

    private fun box(id: String, x: Double, y: Double, match: String? = null) = NodeSpec(
        id = id,
        match = match,
        frame = FrameSpec(x, y, 80.0, 60.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#3B82F6")),
    )

    private fun deck(sourceId: String) = DeckDocument(
        id = "keyed-connector",
        stage = compactStage(640, 320),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#0B1020"),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 200, curve = Curve.Linear),
                nodes = listOf(
                    box(sourceId, 40.0, 40.0, match = "hero"),
                    box("hub", 480.0, 200.0),
                    // Only on the outgoing slide, so it fades out across the move.
                    NodeSpec(
                        id = "link",
                        connector = ConnectorPayload(from = sourceId, to = "hub", stroke = StrokeSpec(color = "#FACC15", width = 6.0)),
                    ),
                ),
            ),
            SlideSpec(
                id = "b",
                background = Fill.Solid("#0B1020"),
                nodes = listOf(box("hero-b", 120.0, 60.0, match = "hero"), box("hub", 480.0, 200.0)),
            ),
        ),
    )

    private fun yellowPixelsMidMove(doc: DeckDocument): Int = DocumentStageHarness(doc).use { h ->
        val frame = h.seekSegment(h.crossFromStateIndex(0), 0.3f, rebuildScene = true)
        var count = 0
        for (i in 0 until frame.width * frame.height) {
            val r = frame.rgba[i * 4].toInt() and 0xFF
            val g = frame.rgba[i * 4 + 1].toInt() and 0xFF
            val b = frame.rgba[i * 4 + 2].toInt() and 0xFF
            // #FACC15 at 70% over #0B1020 is about (178, 148, 25): yellow, unlike the blue boxes.
            if (r > 120 && g > 100 && b < 80 && abs(r - g) < 60) count++
        }
        count
    }

    @Test
    fun `a connector to a node paired under another id still draws as the move starts`() {
        // Control: the same pairing by key with equal ids already draws the connector.
        val sameId = yellowPixelsMidMove(deck(sourceId = "hero-b"))
        assertTrue(sameId >= 20, "control: connector draws when the ids match (pixels=$sameId)")
        val renamed = yellowPixelsMidMove(deck(sourceId = "hero-a"))
        assertTrue(renamed >= 20, "connector to a key-paired node under another id must draw (pixels=$renamed)")
    }
}
