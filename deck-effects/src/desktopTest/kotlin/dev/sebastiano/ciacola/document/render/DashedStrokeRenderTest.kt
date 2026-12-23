package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import kotlin.test.Test
import kotlin.test.assertTrue

/** Dash lists that Skia itself refuses still draw: an odd number of lengths, and a length that is too large. */
class DashedStrokeRenderTest {

    /** Draws a horizontal line from x = 20 to x = 380 with [dash], and returns its frame. */
    private fun renderLine(dash: List<Double>): RenderedFrame = DocumentStageHarness(
        DeckDocument(
            id = "dashes",
            stage = compactStage(400, 100),
            slides = listOf(
                SlideSpec(
                    id = "a",
                    background = Fill.Solid("#000000"),
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "line",
                            frame = FrameSpec(20.0, 48.0, 360.0, 4.0),
                            shape = ShapePayload(
                                geometry = ShapeGeometry.Line,
                                stroke = StrokeSpec(color = "#FFFFFF", width = 10.0, dash = dash, cap = "butt"),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    ).use { it.settle(4) }

    /** Whether the line is drawn [at] units from its start, compared with the background above it. */
    private fun RenderedFrame.isDrawn(at: Int): Boolean = pixelRgba(20 + at, 50)[0] > pixelRgba(20 + at, 20)[0] + 100

    private fun RenderedFrame.assertPattern(drawn: List<Int>, gaps: List<Int>) {
        for (at in drawn) assertTrue(isDrawn(at), "a dash at $at")
        for (at in gaps) assertTrue(!isDrawn(at), "a gap at $at")
    }

    @Test
    fun `an odd dash list draws twice, with dashes and gaps swapped the second time`() {
        // 40 on, 20 off, 10 on, then 40 off, 20 on, 10 off, and again from 140.
        renderLine(listOf(40.0, 20.0, 10.0)).assertPattern(
            drawn = listOf(20, 65, 120, 160),
            gaps = listOf(50, 90, 135, 190),
        )
    }

    @Test
    fun `a single dash length is also the gap`() {
        renderLine(listOf(30.0)).assertPattern(drawn = listOf(15, 75), gaps = listOf(45, 105))
    }

    @Test
    fun `a dash length beyond the Float range draws a line without gaps`() {
        renderLine(listOf(1e39, 5.0)).assertPattern(drawn = listOf(15, 180, 340), gaps = emptyList())
    }

    @Test
    fun `an even dash list draws as written`() {
        renderLine(listOf(40.0, 20.0)).assertPattern(drawn = listOf(20, 80), gaps = listOf(50, 110))
    }
}
