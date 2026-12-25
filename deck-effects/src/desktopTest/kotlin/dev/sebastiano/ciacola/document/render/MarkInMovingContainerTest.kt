package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/** A mark stays on a text that a Magic Move carries inside a container, on a frame at rest too. */
class MarkInMovingContainerTest {

    private fun group(x: Double) = NodeSpec(
        id = "g",
        frame = FrameSpec(0.0, 0.0, 1000.0, 500.0),
        stack = ContainerPayload(
            children = listOf(
                NodeSpec(
                    id = "t",
                    frame = FrameSpec(x, 200.0, 250.0, 100.0),
                    text = TextPayload(RichTextValue.Plain("Move"), size = 60.0, color = "#FFFFFF"),
                ),
            ),
        ),
    )

    private val mark = NodeSpec(
        id = "m",
        mark = MarkPayload(anchor = "t", start = 0, end = 4, color = "#FF0000", opacity = 1.0, shape = MarkStyles.SHAPE_RECT),
    )

    /** The text moves 600 units to the right. The mark is on the slides that [marked] names. */
    private fun deck(marked: String) = DeckDocument(
        id = "mark-in-container",
        stage = compactStage(1000, 500),
        slides = listOf("a" to 50.0, "b" to 650.0).map { (id, x) ->
            SlideSpec(
                id = id,
                background = Fill.Solid("#000000"),
                nodes = listOfNotNull(mark.takeIf { id in marked }, group(x)),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear),
            )
        },
    )

    /** The first and the last column with the mark's ink [fraction] of the way, or `null` without ink. */
    private fun inkAt(marked: String, fraction: Float): IntRange? = DocumentStageHarness(deck(marked)).use { h ->
        h.settle(4)
        val frame = h.seekSegment(h.crossFromStateIndex(0), fraction)
        val columns = (0 until frame.width).filter { x -> (150 until 350).any { y -> frame.pixelRgba(x, y).let { it[0] > 40 && it[1] < 40 } } }
        if (columns.isEmpty()) null else columns.first()..columns.last()
    }

    private fun assertFollows(marked: String, from: Float, to: Float) {
        val start = checkNotNull(inkAt(marked, from)) { "no ink at $from" }
        val ink = inkAt(marked, to)
        val moved = (600 * (to - from)).toInt()
        val expected = start.first + moved..start.last + moved
        assertTrue(ink != null && abs(ink.first - expected.first) <= 4 && abs(ink.last - expected.last) <= 4, "the mark is at $ink, expected $expected")
    }

    @Test
    fun `a mark that fades out stays on its text`() = assertFollows(marked = "a", from = 0f, to = 0.3f)

    @Test
    fun `a mark that travels with its text stays on it`() = assertFollows(marked = "ab", from = 0f, to = 0.3f)
}
