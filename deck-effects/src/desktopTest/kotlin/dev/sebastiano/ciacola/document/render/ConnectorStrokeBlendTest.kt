package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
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
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The line of a connector blends its colour and its width, like the stroke of a shape. */
class ConnectorStrokeBlendTest {

    private val black = Fill.Solid("#000000")
    private val times = listOf(0.1f, 0.4f, 0.6f, 0.9f)

    /** The two boxes are as black as the slide, so the frame shows only the line between them, along y = 120. */
    private fun box(id: String, x: Double, match: String? = null) = NodeSpec(
        id = id,
        match = match,
        frame = FrameSpec(x, 90.0, 40.0, 60.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = black),
    )

    private fun link(from: String, to: String, stroke: StrokeSpec?) =
        NodeSpec(id = "link", connector = ConnectorPayload(from = from, to = to, stroke = stroke))

    private fun changeDoc(stroke: StrokeSpec?, color: String, width: Double): DeckDocument {
        val set = buildJsonObject {
            putJsonObject("connector") {
                putJsonObject("stroke") {
                    put("color", color)
                    put("width", width)
                }
            }
        }
        val line = link("a", "b", stroke).copy(builds = listOf(Build.Change(beat = 1, durationMs = 1000, curve = Curve.Linear, set = set)))
        return DeckDocument(
            id = "connector-change",
            stage = compactStage(400, 240),
            slides = listOf(
                SlideSpec(
                    id = "s",
                    background = black,
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(box("a", 20.0), box("b", 340.0), line),
                ),
            ),
        )
    }

    /** A Magic Move between two slides with one group that holds the boxes and the line. */
    private fun moveDoc(from: List<NodeSpec>, to: List<NodeSpec>): DeckDocument {
        fun slide(id: String, palette: String, children: List<NodeSpec>) = SlideSpec(
            id = id,
            palette = palette,
            background = black,
            transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear),
            nodes = listOf(NodeSpec(id = "group", frame = FrameSpec(0.0, 0.0, 400.0, 240.0), stack = ContainerPayload(children = children))),
        )
        return DeckDocument(
            id = "connector-move",
            stage = compactStage(400, 240),
            palettes = mapOf("red" to SlidePaletteSpec(accent = "#FF0000"), "blue" to SlidePaletteSpec(accent = "#0000FF")),
            slides = listOf(slide("one", "red", from), slide("two", "blue", to)),
        )
    }

    private fun RenderedFrame.lineColor(): Color = pixelColor(150, 120)

    private fun RenderedFrame.lineWidth(): Int = (0 until height).count { y -> pixelColor(150, y).let { it.red + it.green + it.blue } > 0.5f }

    private fun assertColor(expected: Color, actual: Color, label: String) {
        val (r, g, b) = listOf(expected.red, expected.green, expected.blue).map { (it * 255f).roundToInt() }
        assertColorNear(actual, r, g, b, tolerance = 6, label = label)
    }

    @Test
    fun `a change blends the colour and the width of the line`() {
        DocumentStageHarness(changeDoc(StrokeSpec("#FF0000", 4.0), color = "#0000FF", width = 24.0)).use { h ->
            for (t in times) {
                val frame = h.seekSegment(h.valueStateIndex(0, 0), t)
                assertColor(lerp(Color.Red, Color.Blue, t), frame.lineColor(), "colour at $t")
                val width = 4f + 20f * t
                assertTrue(abs(frame.lineWidth() - width) <= 2f, "width at $t: expected about $width, was ${frame.lineWidth()}")
            }
        }
    }

    @Test
    fun `a line without a stroke blends from the default one`() {
        DocumentStageHarness(changeDoc(stroke = null, color = "#FFFFFF", width = 24.0)).use { h ->
            val from = h.valueStateIndex(0, 0)
            val accent = h.seekSegment(from, 0f).lineColor()
            for (t in times) {
                val frame = h.seekSegment(from, t)
                assertColor(lerp(accent, Color.White, t), frame.lineColor(), "colour at $t")
                val width = 4f + 20f * t
                assertTrue(abs(frame.lineWidth() - width) <= 2f, "width at $t: expected about $width, was ${frame.lineWidth()}")
            }
        }
    }

    @Test
    fun `the default line in a group blends from the old palette to the new one`() {
        for (stroke in listOf(null, StrokeSpec("accent", 4.0))) {
            val nodes = listOf(box("a", 20.0), box("b", 340.0), link("a", "b", stroke))
            DocumentStageHarness(moveDoc(nodes, nodes)).use { h ->
                for (t in listOf(0.01f, 0.4f, 0.6f, 0.99f)) {
                    assertColor(lerp(Color.Red, Color.Blue, t), h.seekSegment(h.crossFromStateIndex(0), t).lineColor(), "$stroke at $t")
                }
            }
        }
    }

    @Test
    fun `a line that blends stays on boxes that have other ids on the new slide`() {
        val from = listOf(box("a", 20.0, match = "left"), box("b", 340.0, match = "right"), link("a", "b", StrokeSpec("#FF0000", 4.0)))
        val to = listOf(box("c", 20.0, match = "left"), box("d", 340.0, match = "right"), link("c", "d", StrokeSpec("#0000FF", 4.0)))
        DocumentStageHarness(moveDoc(from, to)).use { h ->
            for (t in times) {
                assertColor(lerp(Color.Red, Color.Blue, t), h.seekSegment(h.crossFromStateIndex(0), t).lineColor(), "at $t")
            }
        }
    }
}
