package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.theme.DeckThemes
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Text that needs more lines than its frame has is drawn past the frame. It must fade with all its lines.
 * Before, a see-through text was cut at its frame, and the other lines came and went at once.
 */
class FadeKeepsLongTextTest {

    /** Four lines of 50 px in a frame that has room for one: y 100..150. */
    private fun longText(opacity: Double = 1.0, height: Double? = 50.0, builds: List<Build> = emptyList(), lineHeight: Double = 50.0) = NodeSpec(
        id = "text",
        frame = FrameSpec(200.0, 100.0, 400.0, height),
        opacity = opacity,
        text = TextPayload(value = RichTextValue.Plain("HHHH\nHHHH\nHHHH\nHHHH"), size = 40.0, lineHeight = lineHeight, color = "#FFFFFF"),
        builds = builds,
    )

    private fun slide(node: NodeSpec, transition: TransitionSpec? = null) =
        SlideSpec(id = "a", background = Fill.Solid("#000000"), beats = List(2) { BeatSpec() }, nodes = listOf(node), transition = transition)

    private fun doc(vararg slides: SlideSpec) = DeckDocument(id = "fade-long-text", stage = compactStage(800, 400), slides = slides.toList())

    /** The brightest pixel of line [index], counted from 0. */
    private fun RenderedFrame.line(index: Int): Int {
        val top = 100 + index * 50
        return (top until top + 50).maxOf { y -> (200 until 360).maxOf { x -> pixelRgba(x, y)[0] } }
    }

    private fun assertLinesFade(frame: RenderedFrame, label: String) {
        val lines = (0..3).map { frame.line(it) }
        assertTrue(lines[0] in 20..235, "$label: the first line is half faded, lines are $lines")
        assertTrue(lines.all { it in lines[0] - 12..lines[0] + 12 }, "$label: every line fades like the first, lines are $lines")
    }

    @Test
    fun `a see-through text keeps the lines below its frame`() {
        DocumentStageHarness(doc(slide(longText(opacity = 0.5)))).use { h -> assertLinesFade(h.settle(4), "opacity") }
    }

    @Test
    fun `a see-through text with a style in other letter case keeps the lines below its frame`() {
        val text = longText(opacity = 0.5)
        val styled = text.copy(text = TextPayload(value = text.text!!.value, style = "Caption", color = "#FFFFFF"))
        val theme = DeckThemeSpec(typography = mapOf("caption" to TextStyleOverride(size = 40.0, lineHeight = 50.0)))
        val deck = doc(slide(styled)).copy(themes = mapOf("t" to theme), defaultTheme = "t")
        DocumentStageHarness(deck).use { h -> assertLinesFade(h.settle(4), "style") }
    }

    @Test
    fun `a text that dissolves in keeps the lines below its frame`() {
        val enter = Build.Enter(beat = 1, effect = "dissolve", durationMs = 400, curve = Curve.Linear)
        DocumentStageHarness(doc(slide(longText(builds = listOf(enter))))).use { h ->
            h.settle(4)
            assertLinesFade(h.seekSegment(h.valueStateIndex(0, 0), 0.5f), "dissolve")
        }
    }

    @Test
    fun `a see-through group keeps the lines of a text without a height`() {
        val group = NodeSpec(
            id = "group",
            frame = FrameSpec(200.0, 100.0, 400.0, 60.0),
            opacity = 0.5,
            stack = ContainerPayload(children = listOf(longText(height = null).copy(frame = FrameSpec(0.0, 0.0, 400.0)))),
        )
        DocumentStageHarness(doc(slide(group))).use { h -> assertLinesFade(h.settle(4), "group") }
    }

    @Test
    fun `a text that a magic move fades out keeps the lines below its frame`() {
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear)
        val deck = doc(slide(longText(), move), SlideSpec(id = "b", background = Fill.Solid("#000000")))
        DocumentStageHarness(deck).use { h ->
            h.settle(4)
            assertLinesFade(h.seekSegment(h.crossFromStateIndex(0), 0.25f), "magic move")
        }
    }

    @Test
    fun `a wipe shows the lines below the frame while it plays`() {
        val enter = Build.Enter(beat = 1, effect = "wipe", durationMs = 400, curve = Curve.Linear)
        DocumentStageHarness(doc(slide(longText(builds = listOf(enter))))).use { h ->
            h.settle(4)
            val frame = h.seekSegment(h.valueStateIndex(0, 0), 0.9f)
            val lines = (0..3).map { frame.line(it) }
            assertTrue(lines.all { it > 200 }, "every line shows, lines are $lines")
        }
    }

    @Test
    fun `text that fits its frame needs no larger layer`() {
        val reach = TextReach(DeckThemes.buildTypography(), emptyMap(), pxPerSp = 2f)
        assertTrue(NodeVisualOverflow.of(longText(height = 250.0), text = reach).isNone, "a frame with room for all lines")
        val long = NodeVisualOverflow.of(longText(), text = reach)
        assertFalse(long.isNone, "a frame with room for one line")
        assertTrue(long.px == 0f && long.reachPx >= 150f, "only the text needs room: $long")
    }
}
