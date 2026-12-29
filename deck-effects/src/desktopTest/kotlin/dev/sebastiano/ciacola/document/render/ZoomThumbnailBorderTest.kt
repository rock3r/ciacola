package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.ZoomPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The border of a zoom thumbnail is a stroke like any other: its width and dashes are in stage units. */
class ZoomThumbnailBorderTest {

    /** A 320 x [height] thumbnail of a green slide at (100, 50), with this red border and the default density. */
    private fun render(border: StrokeSpec, height: Double = 180.0): RenderedFrame {
        val card = NodeSpec(id = "card", frame = FrameSpec(100.0, 50.0, 320.0, height), zoom = ZoomPayload(target = "t", border = border))
        val doc = DeckDocument(
            id = "zoom-border",
            stage = compactStage(640, 360),
            slides = listOf(
                SlideSpec(id = "hub", background = Fill.Solid("#000000"), nodes = listOf(card)),
                SlideSpec(id = "t", background = Fill.Solid("#00FF00")),
            ),
        )
        return DocumentStageHarness(doc, initialConfig = DocumentRenderConfig(fontsDir = bundledFontsDirPath())).use { it.settle(6) }
    }

    private fun RenderedFrame.isRed(x: Int, y: Int): Boolean = pixelRgba(x, y).let { it[0] > 200 && it[1] < 60 }

    private fun RenderedFrame.isGreen(x: Int, y: Int): Boolean = pixelRgba(x, y).let { it[1] > 200 && it[0] < 60 }

    @Test
    fun `the border is as wide as the deck says`() {
        val frame = render(StrokeSpec(color = "#FF0000", width = 4.0))
        assertEquals((100..103).toList(), (90..130).filter { frame.isRed(it, 140) }, "the left side of the border")
        assertTrue((104..130).all { frame.isGreen(it, 140) }, "the thumbnail starts next to its border")
    }

    @Test
    fun `a dashed border has gaps that show the thumbnail`() {
        val frame = render(StrokeSpec(color = "#FF0000", width = 4.0, dash = listOf(20.0, 20.0), cap = "butt"))
        val red = (110..409).count { frame.isRed(it, 51) }
        val green = (110..409).count { frame.isGreen(it, 51) }
        assertTrue(red in 110..190, "dashes along the top side: $red pixels")
        assertTrue(green in 110..190, "gaps along the top side: $green pixels")
    }

    @Test
    fun `a dashed border stays in a frame that is thinner than the border`() {
        val frame = render(StrokeSpec(color = "#FF0000", width = 20.0, dash = listOf(20.0, 20.0), cap = "butt"), height = 16.0)
        val red = (110..409).count { frame.isRed(it, 53) }
        assertTrue(red in 110..190, "dashes along the top side: $red pixels")
    }
}
