package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.GradientSpec
import dev.sebastiano.ciacola.document.GradientStop
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/** A loupe has no fill of its own: outside its lens the slide's background shows as it is. */
class LoupeSlideBackgroundTest {

    private fun render(vararg nodes: NodeSpec): RenderedFrame {
        val deck = DeckDocument(
            id = "loupe-background",
            stage = compactStage(640, 320),
            slides = listOf(
                SlideSpec(
                    id = "s",
                    background = Fill.Gradient(
                        GradientSpec(angle = 0.0, stops = listOf(GradientStop(0.0, "#FF0000"), GradientStop(1.0, "#0000FF"))),
                    ),
                    nodes = nodes.toList(),
                ),
            ),
        )
        return DocumentStageHarness(deck).use { it.settle(6) }
    }

    private fun loupe(mode: String) = NodeSpec(
        id = "lens",
        frame = FrameSpec(0.0, 0.0, 640.0, 320.0),
        loupe = LoupePayload(
            mode = mode,
            target = "target",
            zoom = 2.0,
            diameter = 80.0,
            size = 80.0,
            children = listOf(
                NodeSpec(
                    id = "target",
                    frame = FrameSpec(100.0, 150.0, 20.0, 20.0),
                    shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
                ),
            ),
        ),
    )

    @Test
    fun `a gradient background shows around the lens of a loupe`() {
        val plain = render()
        for (mode in listOf(LoupeModes.CALLOUT, LoupeModes.GLASS)) {
            val withLoupe = render(loupe(mode))
            // Along the top and bottom, away from the target, the lens and the lines between them.
            for (y in listOf(10, 310)) for (x in listOf(10, 320, 630)) {
                val expected = plain.pixelRgba(x, y)
                val actual = withLoupe.pixelRgba(x, y)
                assertTrue(
                    expected.indices.all { abs(expected[it] - actual[it]) <= 2 },
                    "$mode at ($x, $y): expected ${expected.toList()} but was ${actual.toList()}",
                )
            }
        }
    }
}
