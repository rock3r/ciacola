package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** Values that a change or a Magic Move blends, where only one side sets them or the two ends differ widely. */
class BlendedValuesTest {

    private val black = Fill.Solid("#000000")

    private fun box(id: String, frame: FrameSpec, cornerRadius: Double? = null) = NodeSpec(
        id = id,
        frame = frame,
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF"), cornerRadius = cornerRadius),
    )

    private fun NodeSpec.changingTo(json: String) =
        copy(builds = listOf(Build.Change(beat = 1, set = Json.parseToJsonElement(json).jsonObject, durationMs = 1000, curve = Curve.Linear)))

    /** The frame at [fraction] of the change from the first step to the second. */
    private fun changeAt(fraction: Float, vararg nodes: NodeSpec): RenderedFrame {
        val slide = SlideSpec(id = "a", background = black, beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())
        return DocumentStageHarness(DeckDocument(id = "change", stage = compactStage(1000, 400), slides = listOf(slide))).use { h ->
            h.settle(6)
            h.seekSegment(h.valueStateIndex(0, 0), fraction)
        }
    }

    /** The frame at [fraction] of a Magic Move from [from] to [to]. */
    private fun moveAt(fraction: Float, from: List<NodeSpec>, to: List<NodeSpec>): RenderedFrame {
        val transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear)
        val slides = listOf(
            SlideSpec(id = "a", background = black, transition = transition, nodes = from),
            SlideSpec(id = "b", background = black, nodes = to),
        )
        return DocumentStageHarness(DeckDocument(id = "move", stage = compactStage(1000, 400), slides = slides)).use { h ->
            h.settle(6)
            h.seekSegment(h.crossFromStateIndex(0), fraction)
        }
    }

    private fun RenderedFrame.isWhite(x: Int, y: Int) = pixelRgba(x, y)[0] > 200

    /** The black pixels between the two boxes along a line of [length] pixels. */
    private fun spaceBetweenBoxes(length: Int, isWhite: (Int) -> Boolean): Int {
        val white = (0 until length).filter(isWhite)
        assertTrue(white.isNotEmpty(), "the boxes draw")
        return (white.first()..white.last()).count { !isWhite(it) }
    }

    private fun boxes(gap: Double?) =
        ContainerPayload(gap = gap, children = listOf("p", "q").map { box(it, FrameSpec(w = 50.0, h = 50.0)) })

    private val area = FrameSpec(100.0, 50.0, 600.0, 300.0)

    private fun assertSpace(expected: Int, actual: Int, what: String) =
        assertTrue(actual in expected - 3..expected + 3, "$what: expected about $expected px between the boxes but was $actual")

    @Test
    fun `a gap that only one step sets opens and closes with the change`() {
        val opening = changeAt(0.25f, NodeSpec(id = "r", frame = area, row = boxes(null)).changingTo("""{"row":{"gap":80}}"""))
        assertSpace(20, spaceBetweenBoxes(1000) { opening.isWhite(it, 75) }, "opening row")
        val closing = changeAt(0.75f, NodeSpec(id = "r", frame = area, row = boxes(80.0)).changingTo("""{"row":{"gap":null}}"""))
        assertSpace(20, spaceBetweenBoxes(1000) { closing.isWhite(it, 75) }, "closing row")
        val column = changeAt(0.25f, NodeSpec(id = "c", frame = area, column = boxes(null)).changingTo("""{"column":{"gap":80}}"""))
        assertSpace(20, spaceBetweenBoxes(400) { column.isWhite(125, it) }, "opening column")
    }

    @Test
    fun `a gap that a change clears stays closed while the step goes on`() {
        // The gap closes in 1000 ms, and another element fades for 2000 ms in the same step.
        val slower = box("slower", FrameSpec(800.0, 300.0, 50.0, 50.0))
            .copy(builds = listOf(Build.Change(beat = 1, set = Json.parseToJsonElement("""{"opacity":0.5}""").jsonObject, durationMs = 2000, curve = Curve.Linear)))
        val row = changeAt(0.75f, NodeSpec(id = "r", frame = area, row = boxes(80.0)).changingTo("""{"row":{"gap":null}}"""), slower)
        assertSpace(0, spaceBetweenBoxes(700) { row.isWhite(it, 75) }, "closed row")
        val column = changeAt(0.75f, NodeSpec(id = "c", frame = area, column = boxes(80.0)).changingTo("""{"column":{"gap":null}}"""), slower)
        assertSpace(0, spaceBetweenBoxes(400) { column.isWhite(125, it) }, "closed column")
    }

    /** A bar that turns around its left end, at (500, 200): it points right at 0 degrees and left at 180. */
    private fun bar(rotation: Double) =
        box("bar", FrameSpec(500.0, 190.0, 200.0, 20.0)).copy(rotation = rotation, origin = Vec2(0.0, 0.5))

    private fun group(child: NodeSpec) =
        NodeSpec(id = "g", frame = FrameSpec(0.0, 0.0, 1000.0, 400.0), stack = ContainerPayload(children = listOf(child)))

    @Test
    fun `a child of a matched container turns the short way`() {
        for ((from, to) in listOf(350.0 to 10.0, 10.0 to 350.0)) {
            val mid = moveAt(0.5f, listOf(group(bar(from))), listOf(group(bar(to))))
            assertTrue(mid.isWhite(650, 200), "from $from to $to the bar points right halfway")
            assertTrue(!mid.isWhite(350, 200), "from $from to $to the bar does not point left halfway")
        }
    }

    @Test
    fun `a change still turns a whole circle`() {
        val mid = changeAt(0.5f, bar(0.0).changingTo("""{"rotation":360}"""))
        assertTrue(mid.isWhite(350, 200), "the bar points left halfway")
    }

    private val text = NodeSpec(
        id = "t",
        frame = FrameSpec(100.0, 150.0, 800.0, 100.0),
        text = TextPayload(RichTextValue.Plain("Draw attention here"), size = 40.0),
    )

    private fun mark(style: String, opacity: Double? = null, thickness: Double? = null) = NodeSpec(
        id = "m",
        mark = MarkPayload(
            anchor = "t", start = 5, end = 14, style = style, color = "#FF0000", opacity = opacity,
            shape = MarkStyles.SHAPE_RECT, thickness = thickness,
        ),
    )

    /** The strongest pure red of the frame: the ink of the mark where no letter is. */
    private fun RenderedFrame.ink(): Int =
        (0 until height).maxOf { y -> (0 until width).maxOf { x -> pixelRgba(x, y).let { if (it[1] < 5 && it[2] < 5) it[0] else 0 } } }

    /** How many rows of pixels the ink of the mark covers. */
    private fun RenderedFrame.inkHeight(): Int =
        (0 until height).count { y -> (0 until width).any { x -> pixelRgba(x, y).let { it[0] > 150 && it[1] < 5 && it[2] < 5 } } }

    @Test
    fun `the opacity of a mark blends`() {
        // Without its own opacity, a highlighter draws at 40%.
        val from = mark(MarkStyles.HIGHLIGHTER)
        val moved = moveAt(0.1f, listOf(from, text), listOf(mark(MarkStyles.HIGHLIGHTER, opacity = 1.0), text)).ink()
        assertTrue(moved in 100..135, "early in a Magic Move the ink is at about 46% (red $moved)")
        val changed = changeAt(0.25f, from.changingTo("""{"mark":{"opacity":1.0}}"""), text).ink()
        assertTrue(changed in 122..158, "a quarter into a change the ink is at about 55% (red $changed)")
    }

    @Test
    fun `the thickness of an underline blends`() {
        fun underline(thickness: Double) = mark(MarkStyles.UNDERLINE, thickness = thickness)
        fun at(fraction: Float) = moveAt(fraction, listOf(underline(0.05), text), listOf(underline(0.8), text)).inkHeight()
        val early = at(0.1f)
        val late = at(0.9f)
        assertTrue(early * 3 < late, "the line grows during a Magic Move ($early rows, then $late)")
    }

    @Test
    fun `a pill loses its round ends evenly`() {
        val pill = box("s", FrameSpec(100.0, 100.0, 200.0, 80.0), cornerRadius = 999.0)
        // Halfway the radius is 20, so a point 8 px from both edges is inside. In the pill it is outside.
        assertTrue(!changeAt(0f, pill.changingTo("""{"shape":{"cornerRadius":0}}""")).isWhite(108, 108), "a pill at first")
        assertTrue(changeAt(0.5f, pill.changingTo("""{"shape":{"cornerRadius":0}}""")).isWhite(108, 108), "half as round halfway")
    }

    @Test
    fun `a pill that changes its proportions stays a pill`() {
        // A radius of 40 is exactly half of the short side, so it draws the same pill as 999.
        for ((from, to) in listOf(999.0 to 900.0, 40.0 to 999.0, 999.0 to 40.0, 40.0 to 40.0)) {
            val pill = box("s", FrameSpec(100.0, 100.0, 200.0, 80.0), cornerRadius = from)
            val mid = changeAt(0.5f, pill.changingTo("""{"frame":{"w":80,"h":200},"shape":{"cornerRadius":$to}}"""))
            assertTrue(!mid.isWhite(114, 114) && mid.isWhite(170, 170), "a circle halfway, at 140 by 140 ($from to $to)")
        }
    }
}
