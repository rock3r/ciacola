package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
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
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** A line that changes its frame goes from one way to run to the other without a jump. */
class LineFrameChangeTest {

    private val black = Fill.Solid("#000000")

    private fun line(height: Double, width: Double = 20.0) = NodeSpec(
        id = "line",
        frame = FrameSpec(50.0, 80.0, 300.0, height),
        shape = ShapePayload(geometry = ShapeGeometry.Line, stroke = StrokeSpec(color = "#FFFFFF", width = width, cap = "butt")),
    )

    private fun NodeSpec.changingTo(json: String) =
        copy(builds = listOf(Build.Change(beat = 1, set = Json.parseToJsonElement(json).jsonObject, durationMs = 1000, curve = Curve.Linear)))

    private fun changing(node: NodeSpec) = DocumentStageHarness(
        DeckDocument(
            id = "change",
            stage = compactStage(400, 240),
            slides = listOf(SlideSpec(id = "s", background = black, beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))),
        ),
    )

    private fun moving(from: NodeSpec, to: NodeSpec): DocumentStageHarness {
        val transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear)
        val slides = listOf(
            SlideSpec(id = "a", background = black, transition = transition, nodes = listOf(from)),
            SlideSpec(id = "b", background = black, nodes = listOf(to)),
        )
        return DocumentStageHarness(DeckDocument(id = "move", stage = compactStage(400, 240), slides = slides))
    }

    private fun inGroup(node: NodeSpec) =
        NodeSpec(id = "group", frame = FrameSpec(0.0, 0.0, 400.0, 240.0), stack = ContainerPayload(children = listOf(node)))

    /** The middle of the line at [x]. */
    private fun RenderedFrame.lineAt(x: Int, message: String): Double {
        val drawn = (0 until height).filter { pixelRgba(x, it)[0] > 128 }
        assertTrue(drawn.isNotEmpty(), "the line draws at x $x $message")
        return drawn.average()
    }

    /** The line moves 6 px at most from one of the 26 frames to the next. A jump would be about 20 px. */
    private fun assertNoJump(h: DocumentStageHarness, from: Int, message: String) {
        var before: Pair<Double, Double>? = null
        for (i in 0..25) {
            val frame = h.seekSegment(from, i / 25f)
            val now = frame.lineAt(70, message) to frame.lineAt(330, message)
            before?.let {
                val step = maxOf(abs(now.first - it.first), abs(now.second - it.second))
                assertTrue(step <= 8.0, "$message: the line jumps by $step px at ${i / 25f}")
            }
            before = now
        }
    }

    @Test
    fun `a change of the height tilts the line without a jump`() {
        for ((from, to) in listOf(0.0 to 100.0, 100.0 to 0.0)) {
            changing(line(from).changingTo("""{"frame":{"h":$to}}""")).use { h ->
                h.settle(6)
                assertNoJump(h, h.valueStateIndex(0, 0), "$from to $to")
                val last = h.seekSegment(h.valueStateIndex(0, 0), 1f)
                assertFramesEqual(h.jumpAndSettle(Storyboard.Index(0, 1)), last, "the last frame", tolerance = 8, maxDifferingPixels = 8)
            }
        }
    }

    @Test
    fun `a change of the stroke width alone does not make the line jump`() {
        // Twice the stroke is more than the height at the end, so the line lies flat there.
        changing(line(50.0, width = 10.0).changingTo("""{"shape":{"stroke":{"width":30}}}""")).use { h ->
            h.settle(6)
            assertNoJump(h, h.valueStateIndex(0, 0), "a wider stroke")
        }
    }

    @Test
    fun `a Magic Move tilts the line without a jump`() {
        moving(line(0.0), line(100.0)).use { h ->
            h.settle(6)
            assertNoJump(h, h.crossFromStateIndex(0), "on the slide")
        }
        moving(inGroup(line(0.0)), inGroup(line(100.0))).use { h ->
            h.settle(6)
            assertNoJump(h, h.crossFromStateIndex(0), "in a group")
        }
    }

    @Test
    fun `a straight path without a height grows with its frame`() {
        val path = NodeSpec(
            id = "path",
            frame = FrameSpec(50.0, 100.0, 100.0, 0.0),
            shape = ShapePayload(geometry = ShapeGeometry.Path("M 0 0 L 100 0"), stroke = StrokeSpec(color = "#FFFFFF", width = 10.0, cap = "butt")),
        )
        fun RenderedFrame.end(): Int = assertNotNull((0 until width).lastOrNull { pixelRgba(it, 100)[0] > 128 }, "the path draws") + 1
        changing(path.changingTo("""{"frame":{"w":300}}""")).use { h ->
            h.settle(6)
            val from = h.valueStateIndex(0, 0)
            for ((fraction, end) in listOf(0f to 150, 0.5f to 250, 1f to 350)) {
                val drawn = h.seekSegment(from, fraction).end()
                assertTrue(abs(drawn - end) <= 2, "the path ends at $drawn and not at $end at $fraction")
            }
            val rest = h.jumpAndSettle(Storyboard.Index(0, 1)).end()
            assertTrue(abs(rest - 350) <= 2, "the path ends at $rest after the change")
        }
    }
}
