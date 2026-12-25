package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A text area keeps its frame and places the text at its vertical alignment; a text box's height
 * follows its text whatever `frame.h` says.
 */
class TextLayoutRenderTest {

    private fun doc(text: TextPayload) = DeckDocument(
        id = "text-layout-render",
        stage = compactStage(STAGE_W, STAGE_H),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                nodes = listOf(NodeSpec(id = "t", frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = FRAME_H), text = text)),
            ),
        ),
    )

    private fun render(text: TextPayload): RenderedFrame = DocumentStageHarness(doc(text)).use { it.settle(4) }

    /** The first and last rows holding a pixel brighter than [threshold] in [channel]. */
    private fun RenderedFrame.inkRows(channel: Int, threshold: Int = 128): IntRange? {
        var first = -1
        var last = -1
        for (y in 0 until height) {
            if ((0 until width).any { x -> pixelRgba(x, y)[channel] > threshold }) {
                if (first < 0) first = y
                last = y
            }
        }
        return if (first < 0) null else first..last
    }

    private fun white(verticalAlign: String? = null, layout: String? = null) =
        TextPayload(RichTextValue.Plain("Ow"), size = TEXT_SIZE, color = "#FFFFFF", verticalAlign = verticalAlign, layout = layout)

    @Test
    fun `a text area places its text at the top, middle or bottom of its frame`() {
        val top = render(white()).inkRows(0)!!
        val explicitTop = render(white(TextVerticalAligns.TOP)).inkRows(0)!!
        val middle = render(white(TextVerticalAligns.MIDDLE)).inkRows(0)!!
        val bottom = render(white(TextVerticalAligns.BOTTOM)).inkRows(0)!!

        assertEquals(top, explicitTop, "top is the default")
        assertTrue(top.first < 40, "top text starts near the frame top, was $top")
        assertTrue(bottom.last in (FRAME_H.toInt() - 40) until FRAME_H.toInt(), "bottom text ends near the frame bottom, was $bottom")
        val middleCentre = (middle.first + middle.last) / 2
        assertTrue(middleCentre in (FRAME_H.toInt() / 2 - 12)..(FRAME_H.toInt() / 2 + 12), "middle text is centred, was $middle")
        assertEquals(top.last - top.first, bottom.last - bottom.first, "alignment moves the text, it does not resize it")
    }

    @Test
    fun `text taller than its frame starts at the frame top whatever its alignment`() {
        val lines = RichTextValue.Plain(List(6) { "Ow" }.joinToString("\n"))
        val top = render(white().copy(value = lines)).inkRows(0)!!
        assertTrue(top.last > FRAME_H.toInt() - 40, "control: the text fills the frame, was $top")
        assertEquals(top, render(white(TextVerticalAligns.MIDDLE).copy(value = lines)).inkRows(0)!!)
        assertEquals(top, render(white(TextVerticalAligns.BOTTOM).copy(value = lines)).inkRows(0)!!)
    }

    @Test
    fun `text taller than its padded frame starts below the top padding whatever its alignment`() {
        val lines = RichTextValue.Plain(List(6) { "Ow" }.joinToString("\n"))
        val padded = white().copy(value = lines, surface = SurfaceSpec(padding = PaddingSpec(top = 30.0, bottom = 50.0)))
        val plainTop = render(white().copy(value = lines)).inkRows(0)!!
        val top = render(padded).inkRows(0)!!
        assertEquals(plainTop.first + 30, top.first, "the text starts below the top padding")
        assertTrue(top.last > FRAME_H.toInt() - 50, "the text runs over the bottom padding, was $top")
        assertEquals(top, render(padded.copy(verticalAlign = TextVerticalAligns.MIDDLE)).inkRows(0)!!)
        assertEquals(top, render(padded.copy(verticalAlign = TextVerticalAligns.BOTTOM)).inkRows(0)!!)
    }

    @Test
    fun `a text area surface fills the frame while its text sits at the bottom`() {
        val surface = SurfaceSpec(fill = Fill.Solid("#0000FF"))
        val frame = render(white(TextVerticalAligns.BOTTOM).copy(surface = surface))
        val blue = frame.inkRows(2)!!
        assertEquals(0, blue.first, "the surface starts at the frame top")
        assertTrue(blue.last >= FRAME_H.toInt() - 2, "the surface reaches the frame bottom, was $blue")
    }

    @Test
    fun `a text box hugs its text and ignores the stored frame height`() {
        val surface = SurfaceSpec(fill = Fill.Solid("#0000FF"))
        val area = render(white().copy(surface = surface)).inkRows(2)!!
        val box = render(white(layout = TextLayouts.BOX).copy(surface = surface)).inkRows(2)!!

        assertTrue(area.last >= FRAME_H.toInt() - 2, "the area fills its frame height, was $area")
        assertTrue(box.last < FRAME_H.toInt() / 2, "the box is only as tall as one line, was $box")
        assertTrue(box.last - box.first + 1 >= TEXT_SIZE.toInt(), "the box still holds the line, was $box")
    }

    private companion object {
        const val STAGE_W = 400
        const val STAGE_H = 240
        const val FRAME_H = 200.0
        const val TEXT_SIZE = 48.0
    }
}
