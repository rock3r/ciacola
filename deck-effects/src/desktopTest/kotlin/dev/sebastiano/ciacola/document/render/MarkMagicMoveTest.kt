package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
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
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A mark on only one side of a Magic Move keeps its text's glyphs while that text travels, so it
 * fades out or in on the text instead of vanishing or drawing in the wrong place.
 */
class MarkMagicMoveTest {

    private fun text(x: Double, id: String = "t", match: String? = null) = NodeSpec(
        id = id,
        match = match,
        frame = FrameSpec(x, 150.0, 800.0, 100.0),
        text = TextPayload(RichTextValue.Plain("Draw attention here")),
    )

    private fun mark(anchor: String = "t") = NodeSpec(
        id = "m",
        mark = MarkPayload(anchor = anchor, start = 5, end = 14, color = "#FF0000", opacity = 1.0, shape = MarkStyles.SHAPE_RECT),
    )

    /** A Magic Move from [nodesA] to [nodesB]. */
    private fun doc(nodesA: List<NodeSpec>, nodesB: List<NodeSpec>) = DeckDocument(
        id = "mark-magic-move",
        stage = compactStage(1200, 400),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                beats = listOf(BeatSpec()),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear),
                nodes = nodesA,
            ),
            SlideSpec(id = "b", background = Fill.Solid("#000000"), beats = listOf(BeatSpec()), nodes = nodesB),
        ),
    )

    private fun redPixels(frame: RenderedFrame, width: Int, height: Int): Int {
        var count = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val p = frame.pixelRgba(x, y)
                if (p[0] > 120 && p[1] < 80 && p[2] < 80) count++
            }
        }
        return count
    }

    /** Checks that the mark draws at rest on slide `a` and still draws a third of the way out. */
    private fun assertOutgoingMarkFollows(d: DeckDocument) {
        DocumentStageHarness(d).use { h ->
            val rest = redPixels(h.jumpAndSettle(Storyboard.Index(0, 0)), h.width, h.height)
            assertTrue(rest > 200, "the mark draws at rest ($rest red pixels)")
            val count = redPixels(h.seekSegment(h.crossFromStateIndex(0), 0.3f), h.width, h.height)
            assertTrue(count > 200, "the outgoing mark still draws a third of the way through the move ($count red pixels)")
        }
    }

    @Test
    fun `an outgoing mark stays on its travelling text while it fades out`() {
        assertOutgoingMarkFollows(doc(listOf(mark(), text(100.0)), listOf(text(300.0))))
    }

    @Test
    fun `an outgoing mark follows a text that a match key pairs with another id`() {
        assertOutgoingMarkFollows(doc(listOf(mark(), text(100.0, match = "k")), listOf(text(300.0, id = "u", match = "k"))))
    }

    @Test
    fun `an outgoing mark follows a text that travels inside a matched stack`() {
        fun stack(x: Double) = NodeSpec(
            id = "s",
            frame = FrameSpec(x, 150.0, 800.0, 100.0),
            stack = ContainerPayload(children = listOf(text(0.0).copy(frame = FrameSpec(0.0, 0.0, 800.0, 100.0)))),
        )
        assertOutgoingMarkFollows(doc(listOf(mark(), stack(100.0)), listOf(stack(300.0))))
    }

    @Test
    fun `an incoming mark draws on its travelling text while it fades in`() {
        DocumentStageHarness(doc(listOf(text(100.0)), listOf(mark(), text(300.0)))).use { h ->
            val count = redPixels(h.seekSegment(h.crossFromStateIndex(0), 0.9f), h.width, h.height)
            assertTrue(count > 200, "the incoming mark draws late in the move ($count red pixels)")
        }
    }
}
