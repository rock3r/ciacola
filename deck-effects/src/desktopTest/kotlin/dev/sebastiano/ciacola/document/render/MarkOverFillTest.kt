package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkEdits
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** A highlight added to a text shows, also when the text or its container has an opaque fill. */
class MarkOverFillTest {

    private val blue = SurfaceSpec(fill = Fill.Solid("#0000FF"))

    /** Green text, so no pixel of the text, the blue fill or the black slide has any red in it. */
    private fun text(frame: FrameSpec, surface: SurfaceSpec? = null) = NodeSpec(
        id = "t",
        frame = frame,
        text = TextPayload(RichTextValue.Plain("Draw attention here"), size = 48.0, color = "#00FF00", surface = surface),
    )

    /** The slide with only [node], once a highlight over the whole text is added and drawn. */
    private fun highlighted(node: NodeSpec): RenderedFrame {
        val base = DeckDocument(
            id = "mark-over-fill",
            stage = compactStage(1000, 300),
            slides = listOf(
                SlideSpec(id = "s", background = Fill.Solid("#000000"), beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node)),
            ),
        )
        val (marked, _) = assertNotNull(MarkEdits.addMark(base, "s", "t", MarkStyles.HIGHLIGHTER, beat = 1))
        return DocumentStageHarness(marked).use { it.jumpAndSettle(Storyboard.Index(0, 1)) }
    }

    private fun RenderedFrame.count(matches: (r: Int, g: Int, b: Int) -> Boolean): Int {
        var count = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val (r, g, b) = pixelRgba(x, y)
                if (matches(r, g, b)) count++
            }
        }
        return count
    }

    /** Glyph pixels with the highlight's ink over them. */
    private fun RenderedFrame.tintedGlyphPixels() = count { r, g, _ -> r > 60 && g > 234 }

    private fun assertHighlightOnBlue(node: NodeSpec, what: String) {
        val frame = highlighted(node)
        val ink = frame.count { r, g, b -> r in 60..140 && g in 40..130 && b > 120 }
        assertTrue(ink > 500, "$what: the highlight shows on the fill ($ink pixels)")
        // The ink is translucent: the glyphs under it stay bright green on the darker fill.
        val glyphs = frame.tintedGlyphPixels()
        assertTrue(glyphs > 100, "$what: the text still reads through the highlight ($glyphs pixels)")
    }

    @Test
    fun `a highlight shows on a text with an opaque fill`() {
        assertHighlightOnBlue(text(FrameSpec(100.0, 60.0, 800.0, 120.0), blue), "text")
    }

    @Test
    fun `a highlight shows on a text in a container with an opaque fill`() {
        val frame = FrameSpec(100.0, 60.0, 800.0, 160.0)
        val stacked = text(FrameSpec(20.0, 20.0, 760.0, 100.0))
        assertHighlightOnBlue(NodeSpec(id = "c", frame = frame, stack = ContainerPayload(children = listOf(stacked), surface = blue)), "stack")
        val inFlow = text(FrameSpec(w = 760.0, h = 100.0))
        assertHighlightOnBlue(NodeSpec(id = "c", frame = frame, column = ContainerPayload(children = listOf(inFlow), surface = blue)), "column")
    }

    @Test
    fun `a highlight shows on a text that is grouped with a filled shape`() {
        val card = NodeSpec(
            id = "card",
            frame = FrameSpec(0.0, 0.0, 800.0, 160.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#0000FF")),
        )
        val group = ContainerPayload(children = listOf(card, text(FrameSpec(20.0, 20.0, 760.0, 100.0))))
        assertHighlightOnBlue(NodeSpec(id = "g", frame = FrameSpec(100.0, 60.0, 800.0, 160.0), stack = group), "group")
    }

    @Test
    fun `a highlight stays under the glyphs of a text without a fill`() {
        val frame = highlighted(text(FrameSpec(100.0, 60.0, 800.0, 120.0)))
        val ink = frame.count { r, g, b -> r in 60..140 && g in 40..130 && b < 60 }
        assertTrue(ink > 500, "the highlight shows ($ink pixels)")
        // A few pixels of tolerance for the edges of the glyphs.
        val tinted = frame.tintedGlyphPixels()
        assertTrue(tinted < 20, "the highlight is not over the glyphs ($tinted pixels)")
    }
}
