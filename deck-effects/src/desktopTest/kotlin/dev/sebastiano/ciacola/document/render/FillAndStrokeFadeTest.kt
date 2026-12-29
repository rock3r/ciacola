package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.GradientType
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A fill or a stroke blends along a Magic Move or a Change animation, also when only one end has it. */
class FillAndStrokeFadeTest {

    private val red = Fill.Solid("#FF0000")
    private val border = StrokeSpec(color = "#FF0000", width = 20.0)
    private val times = listOf(0.1f, 0.4f, 0.6f, 0.9f)

    private fun gradient(color: String) = Fill.Gradient(GradientSpec(stops = listOf(GradientStop(0.0, color), GradientStop(1.0, color))))

    private fun node(shape: ShapePayload? = null, stack: ContainerPayload? = null, text: TextPayload? = null, code: CodePayload? = null) =
        NodeSpec(id = "box", frame = FrameSpec(100.0, 60.0, 200.0, 120.0), shape = shape, stack = stack, text = text, code = code)

    private fun shape(fill: Fill? = null, stroke: StrokeSpec? = null) =
        node(shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = fill, stroke = stroke))

    private fun stack(surface: SurfaceSpec?) = node(stack = ContainerPayload(children = emptyList(), surface = surface))

    private fun text(surface: SurfaceSpec?) = node(text = TextPayload(value = RichTextValue.Plain("a"), size = 40.0, surface = surface))

    /** Checks the colour of the pixel at ([x], [y]) along a Magic Move [from] one node [to] the other. */
    private fun assertMoves(label: String, from: NodeSpec, to: NodeSpec, x: Int = 200, y: Int = 120, expected: (Float) -> Color) {
        val doc = DeckDocument(
            id = "fade-move",
            stage = compactStage(400, 240),
            slides = listOf(
                SlideSpec(
                    id = "a",
                    background = Fill.Solid("#000000"),
                    transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear),
                    nodes = listOf(from),
                ),
                SlideSpec(id = "b", background = Fill.Solid("#000000"), nodes = listOf(to)),
            ),
        )
        DocumentStageHarness(doc).use { h ->
            for (t in times) assertColor(expected(t), h.seekSegment(h.crossFromStateIndex(0), t).pixelColor(x, y), "$label at $t")
        }
    }

    private fun changeDoc(node: NodeSpec, set: JsonObject) = DeckDocument(
        id = "fade-change",
        stage = compactStage(400, 240),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(node.copy(builds = listOf(Build.Change(beat = 1, durationMs = 1000, curve = Curve.Linear, set = set)))),
            ),
        ),
    )

    private fun assertColor(expected: Color, actual: Color, label: String) {
        val (r, g, b) = listOf(expected.red, expected.green, expected.blue).map { (it * 255f).roundToInt() }
        assertColorNear(actual, r, g, b, tolerance = 6, label = label)
    }

    /** Red at [share] opacity over the black slide. */
    private fun redAt(share: Float) = Color(red = share, green = 0f, blue = 0f)

    @Test
    fun `a fill that only one slide has fades along a magic move`() {
        assertMoves("shape in", shape(), shape(fill = red)) { redAt(it) }
        assertMoves("shape out", shape(fill = red), shape()) { redAt(1f - it) }
        assertMoves("gradient in", shape(), shape(fill = gradient("#FF0000"))) { redAt(it) }
        assertMoves("group in", stack(null), stack(SurfaceSpec(fill = red))) { redAt(it) }
        assertMoves("group out", stack(SurfaceSpec(fill = red)), stack(null)) { redAt(1f - it) }
        assertMoves("text in", text(null), text(SurfaceSpec(fill = red)), x = 290, y = 66) { redAt(it) }
    }

    @Test
    fun `a border that only one slide has fades along a magic move`() {
        assertMoves("shape in", shape(), shape(stroke = border), x = 105) { redAt(it) }
        assertMoves("shape out", shape(stroke = border), shape(), x = 105) { redAt(1f - it) }
        assertMoves("group in", stack(null), stack(SurfaceSpec(stroke = border)), x = 105) { redAt(it) }
    }

    @Test
    fun `a solid colour and a gradient blend along a magic move`() {
        assertMoves("to a gradient", shape(fill = red), shape(fill = gradient("#0000FF"))) { lerp(Color.Red, Color.Blue, it) }
        assertMoves("to a solid", shape(fill = gradient("#FF0000")), shape(fill = Fill.Solid("#0000FF"))) { lerp(Color.Red, Color.Blue, it) }
        assertMoves("two gradients", shape(fill = gradient("#FF0000")), shape(fill = gradient("#0000FF"))) { lerp(Color.Red, Color.Blue, it) }
    }

    @Test
    fun `two gradients that draw the same shape blend however their fields are written`() {
        fun gradient(color: String, type: GradientType, angle: Double? = null, center: Vec2? = null) =
            shape(Fill.Gradient(GradientSpec(type, angle, center, stops = listOf(GradientStop(0.0, color), GradientStop(1.0, color)))))
        assertMoves(
            "linear, with and without the default angle",
            gradient("#FF0000", GradientType.Linear),
            gradient("#0000FF", GradientType.Linear, angle = 180.0),
        ) { lerp(Color.Red, Color.Blue, it) }
        assertMoves(
            "radial, with an angle and a centre that change nothing",
            gradient("#FF0000", GradientType.Radial, angle = 45.0),
            gradient("#0000FF", GradientType.Radial, center = Vec2(0.5, 0.5)),
        ) { lerp(Color.Red, Color.Blue, it) }
    }

    @Test
    fun `a fill that a change removes fades out`() {
        val doc = changeDoc(shape(fill = red), buildJsonObject { putJsonObject("shape") { put("fill", JsonNull) } })
        DocumentStageHarness(doc).use { h ->
            for (t in times) assertColor(redAt(1f - t), h.seekSegment(h.valueStateIndex(0, 0), t).pixelColor(200, 120), "removed at $t")
        }
    }

    @Test
    fun `code keeps its default card until the change gives it another`() {
        val doc = changeDoc(
            node(code = CodePayload(value = "val a = 1")),
            buildJsonObject { putJsonObject("code") { putJsonObject("surface") { put("fill", "#FF0000") } } },
        )
        DocumentStageHarness(doc).use { h ->
            val from = h.valueStateIndex(0, 0)
            val card = h.seekSegment(from, 0f).pixelColor(280, 160)
            assertTrue(card != Color.Black, "the default card is not the colour of the slide")
            assertColor(card, h.seekSegment(from, 0.4f).pixelColor(280, 160), "before the switch")
            assertColor(Color.Red, h.seekSegment(from, 0.9f).pixelColor(280, 160), "after the switch")
        }
    }
}
