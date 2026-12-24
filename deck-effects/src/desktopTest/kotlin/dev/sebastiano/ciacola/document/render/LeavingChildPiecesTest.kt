package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A chart or table that came in piece by piece, inside a container that a Magic Move matches. It is
 * not on the next slide, so it fades out, with every piece it had on the last build.
 */
class LeavingChildPiecesTest {

    private val frame = FrameSpec(0.0, 0.0, 100.0, 90.0)

    private fun piecewise(by: DeliveryBy) = listOf(Build.Enter(beat = 0, effect = "dissolve", by = by, perBeat = true, durationMs = 300))

    private fun deck(leaving: NodeSpec): DeckDocument {
        val shared = NodeSpec(
            id = "shared",
            frame = FrameSpec(120.0, 0.0, 60.0, 60.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#0000FF")),
        )
        fun box(vararg children: NodeSpec) =
            NodeSpec(id = "box", frame = FrameSpec(20.0, 20.0, 200.0, 100.0), stack = ContainerPayload(children = children.toList()))
        return DeckDocument(
            id = "leaving-pieces",
            stage = compactStage(400, 240),
            slides = listOf(
                SlideSpec(
                    id = "a",
                    background = Fill.Solid("#000000"),
                    beats = List(3) { BeatSpec() },
                    transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear, fadeUnmatched = true),
                    nodes = listOf(box(leaving, shared)),
                ),
                SlideSpec(id = "b", background = Fill.Solid("#000000"), nodes = listOf(box(shared))),
            ),
        )
    }

    @Test
    fun `a table that leaves keeps the rows that came in on later builds`() {
        val table = NodeSpec(
            id = "table",
            frame = frame,
            table = TablePayload(rows = List(3) { listOf("") }, headerRows = 3, headerFill = "#FFFFFF"),
            builds = piecewise(DeliveryBy.Row),
        )
        DocumentStageHarness(deck(table)).use { h ->
            fun rows(frame: RenderedFrame) = listOf(35, 65, 95).map { y -> frame.pixelRgba(70, y)[0] }
            assertTrue(rows(h.jumpAndSettle(Storyboard.Index(0, 2))).all { it > 240 }, "all rows are there on the last build")
            val cross = h.crossFromStateIndex(0)
            val start = rows(h.seekSegment(cross, 0.01f))
            assertTrue(start.all { it > 240 }, "all rows are there when the move starts: $start")
            val middle = rows(h.seekSegment(cross, 0.5f))
            assertTrue(middle.all { it in 100..155 }, "all rows fade together: $middle")
        }
    }

    @Test
    fun `a chart that leaves keeps the series that came in on later builds`() {
        val chart = NodeSpec(
            id = "chart",
            frame = frame,
            chart = ChartPayload(
                type = ChartType.Bar,
                categories = listOf("A"),
                series = List(3) { ChartSeries("S$it", listOf(1.0)) },
                colors = List(3) { "#FF0000" },
            ),
            builds = piecewise(DeliveryBy.Series),
        )
        DocumentStageHarness(deck(chart)).use { h ->
            fun red(frame: RenderedFrame) = (0 until frame.height).sumOf { y ->
                (0 until frame.width).count { x -> frame.pixelRgba(x, y).let { it[0] > 200 && it[1] < 60 && it[2] < 60 } }
            }
            val first = red(h.jumpAndSettle(Storyboard.Index(0, 0)))
            val all = red(h.jumpAndSettle(Storyboard.Index(0, 2)))
            assertTrue(first > 0 && all > 2 * first, "the bars come in one by one: $first, then $all")
            val start = red(h.seekSegment(h.crossFromStateIndex(0), 0.01f))
            assertTrue(start > all * 0.95, "all bars are there when the move starts: $start of $all")
        }
    }
}
