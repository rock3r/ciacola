package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * What a Magic Move draws for the children of a container: their repeat copies, their strokes, and
 * the children that travel out of the container by a `match` key.
 */
class NestedMagicMoveTest {

    /** A white square at x..x+100, y 200..300. */
    private fun square(id: String, x: Double = 100.0, match: String? = null, copies: Int = 0, opacity: Double = 1.0) = NodeSpec(
        id = id,
        match = match,
        frame = FrameSpec(x, 200.0, 100.0, 100.0),
        opacity = opacity,
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
        repeat = if (copies > 0) RepeatSpec(count = copies, step = Vec2(200.0, 0.0)) else null,
    )

    private fun group(id: String, vararg children: NodeSpec, opacity: Double = 1.0) = NodeSpec(
        id = id,
        opacity = opacity,
        frame = FrameSpec(0.0, 0.0, 1000.0, 500.0),
        stack = ContainerPayload(children = children.toList()),
    )

    private fun frameAt(fraction: Float, from: List<NodeSpec>, to: List<NodeSpec>): RenderedFrame {
        val doc = DeckDocument(
            id = "nested-magic-move",
            stage = compactStage(1000, 500),
            slides = listOf(
                SlideSpec(
                    id = "a",
                    background = Fill.Solid("#000000"),
                    nodes = from,
                    transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear),
                ),
                SlideSpec(id = "b", background = Fill.Solid("#000000"), nodes = to),
            ),
        )
        return DocumentStageHarness(doc).use { h ->
            h.settle(4)
            h.seekSegment(h.crossFromStateIndex(0), fraction)
        }
    }

    /** Red channel at the centre of the square that starts at [x]. */
    private fun RenderedFrame.redAt(x: Int): Int = pixelRgba(x + 50, 250)[0]

    @Test
    fun `copies of a child that both slides have stay drawn`() {
        val nodes = listOf(group("g", square("s", copies = 2)))
        val mid = frameAt(0.5f, nodes, nodes)
        for (x in listOf(100, 300, 500)) assertTrue(mid.redAt(x) > 200, "the square at $x draws (red ${mid.redAt(x)})")
    }

    @Test
    fun `copies of a translucent child are not cut to its frame`() {
        val nodes = listOf(group("g", square("s", copies = 2, opacity = 0.6)))
        val mid = frameAt(0.5f, nodes, nodes)
        for (x in listOf(100, 300, 500)) assertTrue(mid.redAt(x) in 100..200, "the square at $x draws at 60% (red ${mid.redAt(x)})")
    }

    @Test
    fun `copies of a child that only the old slide has fade with it`() {
        val mid = frameAt(0.5f, listOf(group("g", square("s", copies = 2))), listOf(group("g")))
        for (x in listOf(300, 500)) assertTrue(mid.redAt(x) in 40..220, "the copy at $x fades (red ${mid.redAt(x)})")
    }

    @Test
    fun `copies inside a container that leaves fade with it`() {
        val mid = frameAt(0.5f, listOf(group("g", square("s", copies = 2))), listOf(square("other", x = 850.0)))
        for (x in listOf(300, 500)) assertTrue(mid.redAt(x) in 40..220, "the copy at $x fades (red ${mid.redAt(x)})")
    }

    @Test
    fun `a translucent child keeps the wide stroke it had on the old slide`() {
        fun outline(width: Double) = NodeSpec(
            id = "o",
            frame = FrameSpec(200.0, 100.0, 600.0, 300.0),
            opacity = 0.6,
            shape = ShapePayload(geometry = ShapeGeometry.Rect, stroke = StrokeSpec(color = "#FFFFFF", width = width)),
        )
        // Near the start the stroke is still about 38 px wide, so it reaches 19 px past the frame.
        val early = frameAt(0.05f, listOf(group("g", outline(40.0))), listOf(group("g", outline(2.0))))
        val red = early.pixelRgba(500, 100 - 12)[0]
        assertTrue(red > 100, "the outer part of the stroke draws (red $red)")
    }

    @Test
    fun `a child that travels out of its container under another id draws once`() {
        val mid = frameAt(
            0.5f,
            listOf(group("g", square("hero-a", match = "hero"))),
            listOf(group("g"), square("hero-b", x = 700.0, match = "hero")),
        )
        assertTrue(mid.redAt(400) > 200, "the square is halfway (red ${mid.redAt(400)})")
        assertTrue(mid.redAt(100) < 20, "no second square stays at the start (red ${mid.redAt(100)})")
    }

    @Test
    fun `a child that travels out of a translucent container starts at the opacity it had there`() {
        val from = listOf(group("g", square("hero-a", match = "hero"), opacity = 0.4))
        val to = listOf(square("hero-b", x = 700.0, match = "hero"))
        assertNear(107, frameAt(0.02f, from, to).redAt(112), "just after the start")
        assertNear(178, frameAt(0.5f, from, to).redAt(400), "halfway")
        assertNear(251, frameAt(0.98f, from, to).redAt(688), "just before the end")
    }

    @Test
    fun `a child that travels into translucent containers ends at the opacity it has there`() {
        val from = listOf(square("hero-a", match = "hero"))
        val to = listOf(group("outer", group("inner", square("hero-b", x = 700.0, match = "hero"), opacity = 0.5), opacity = 0.8))
        assertNear(251, frameAt(0.02f, from, to).redAt(112), "just after the start")
        assertNear(107, frameAt(0.98f, from, to).redAt(688), "just before the end")
    }

    @Test
    fun `a child of a translucent container that travels too keeps its opacity`() {
        val nodes = listOf(group("g", square("s"), opacity = 0.4))
        assertNear(102, frameAt(0.5f, nodes, nodes).redAt(100), "halfway")
    }

    private fun assertNear(expected: Int, actual: Int, moment: String) =
        assertTrue(actual in expected - 6..expected + 6, "$moment the square should have red $expected, not $actual")

    @Test
    fun `a leaving child fades even when a travelling node of the new slide has its id`() {
        val mid = frameAt(
            0.5f,
            listOf(group("g", square("x")), square("hero-a", x = 500.0, match = "hero")),
            listOf(group("g"), square("x", x = 700.0, match = "hero")),
        )
        assertTrue(mid.redAt(100) in 40..220, "the leaving square is fading (red ${mid.redAt(100)})")
        assertTrue(mid.redAt(600) > 200, "the keyed square is halfway (red ${mid.redAt(600)})")
    }

    /** A code card at x 100..400, y 100..300, on a surface of [color]. */
    private fun codeCard(value: String, color: String) = NodeSpec(
        id = "code",
        frame = FrameSpec(100.0, 100.0, 300.0, 200.0),
        code = CodePayload(value = value, language = "kotlin", fit = "fillWidth", surface = SurfaceSpec(fill = Fill.Solid(color))),
    )

    @Test
    fun `code that changes inside a container fades from the old code to the new one`() {
        val from = listOf(group("g", codeCard("a", "#FF0000")))
        val to = listOf(group("g", codeCard("b", "#0000FF")))
        // The lower right of the card, away from its one short line.
        val early = frameAt(0.02f, from, to).pixelRgba(385, 285)
        assertTrue(early[0] > 180 && early[2] < 60, "the old card still draws at the start (${early.toList()})")
        val late = frameAt(0.98f, from, to).pixelRgba(385, 285)
        assertTrue(late[2] > 180 && late[0] < 60, "the new card draws at the end (${late.toList()})")
    }

    @Test
    fun `code that stays the same inside a container does not fade`() {
        val nodes = listOf(group("g", codeCard("a", "#FF0000")))
        val mid = frameAt(0.5f, nodes, nodes).pixelRgba(385, 285)
        assertTrue(mid[0] > 240, "the card draws in full (${mid.toList()})")
    }
}
