package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/** A text that changes inside a group in a Magic Move swaps its words in the same order as a text outside a group. */
class NestedTextMorphTest {

    private fun text(value: String) = NodeSpec(
        id = "label",
        frame = FrameSpec(20.0, 60.0, 360.0, 120.0),
        text = TextPayload(RichTextValue.Plain(value), size = 60.0, color = "#FFFFFF"),
    )

    private fun group(child: NodeSpec) =
        NodeSpec(id = "group", frame = FrameSpec(0.0, 0.0, 400.0, 240.0), stack = ContainerPayload(children = listOf(child)))

    private fun <R> play(from: NodeSpec, to: NodeSpec, curve: Curve = Curve.Linear, block: (at: (Float) -> RenderedFrame) -> R): R {
        val black = Fill.Solid("#000000")
        val transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = curve)
        val doc = DeckDocument(
            id = "nested-text",
            stage = compactStage(400, 240),
            slides = listOf(
                SlideSpec(id = "a", background = black, transition = transition, nodes = listOf(from)),
                SlideSpec(id = "b", background = black, nodes = listOf(to)),
            ),
        )
        return DocumentStageHarness(doc).use { h -> block { t -> h.seekSegment(h.crossFromStateIndex(0), t) } }
    }

    private fun RenderedFrame.ink(): Float {
        var sum = 0f
        for (y in 0 until height) for (x in 0 until width) sum += pixelColor(x, y).red
        return sum
    }

    @Test
    fun `words swap in the same order inside and outside a group`() {
        val times = listOf(0.1f, 0.3f, 0.5f, 0.7f, 0.9f)
        for ((before, after) in listOf("Old" to "New", "One two" to "One six")) {
            val outside = play(text(before), text(after)) { at -> times.map(at) }
            val inside = play(group(text(before)), group(text(after))) { at -> times.map(at) }
            times.forEachIndexed { i, t ->
                assertFramesEqual(outside[i], inside[i], "$before to $after at $t", tolerance = 6, maxDifferingPixels = 20)
            }
        }
    }

    @Test
    fun `old and new words do not show at the same time`() {
        play(group(text("Old")), group(text("New"))) { at ->
            val start = at(0f).ink()
            val middle = at(0.5f).ink()
            assertTrue(start > 100f, "the text shows at the start ($start)")
            assertTrue(middle < start * 0.02f, "the old word is gone and the new one is not there yet ($middle of $start)")
        }
    }

    @Test
    fun `new words are complete when a spring ends the move`() {
        play(group(text("Old")), group(text("New")), curve = Curve.Spring(0.8, 420.0)) { at ->
            val last = at(0.99f).ink()
            val end = at(1f).ink()
            assertTrue(abs(last - end) < end * 0.03f, "the new word is drawn in full ($last of $end)")
        }
    }
}
