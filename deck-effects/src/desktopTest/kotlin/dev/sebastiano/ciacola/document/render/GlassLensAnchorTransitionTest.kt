package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import kotlin.test.Test
import kotlin.test.assertTrue

/** A glass lens with an `anchor` stays at that point of its slide while a transition moves the slide. */
class GlassLensAnchorTransitionTest {

    /**
     * A white square of 20 px around (320, 160), under a lens that shows it twice as large. So the slide is
     * white at (320, 175) only inside the lens.
     */
    private fun slide(id: String, background: String, transition: TransitionSpec? = null) = SlideSpec(
        id = id,
        background = Fill.Solid(background),
        transition = transition,
        nodes = listOf(
            NodeSpec(
                id = "$id-lens",
                frame = FrameSpec(0.0, 0.0, 640.0, 320.0),
                loupe = LoupePayload(
                    mode = LoupeModes.GLASS,
                    target = "$id-target",
                    anchor = Vec2(320.0, 160.0),
                    zoom = 2.0,
                    size = 160.0,
                    thickness = 0.0,
                    children = listOf(
                        NodeSpec(
                            id = "$id-target",
                            frame = FrameSpec(310.0, 150.0, 20.0, 20.0),
                            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun assertMagnifiedAt(frame: RenderedFrame, x: Int, label: String) {
        val pixel = frame.pixelRgba(x, 175)
        assertTrue(pixel.all { it > 250 }, "$label: the lens is not at x = $x, the colour there is ${pixel.toList()}")
    }

    @Test
    fun `an anchored lens moves with its slide in a push`() {
        val push = TransitionSpec(type = TransitionType.Push, direction = "left", durationMs = 1000, curve = Curve.Linear)
        val deck = DeckDocument(
            id = "lens-anchor",
            stage = compactStage(640, 320),
            slides = listOf(slide("a", "#800000", push), slide("b", "#000080")),
        )
        DocumentStageHarness(deck).use { h ->
            assertMagnifiedAt(h.settle(6), 320, "slide a at rest")
            // Slide a has moved 160 px to the left.
            assertMagnifiedAt(h.seekSegment(h.crossFromStateIndex(0), 0.25f), 160, "slide a leaves")
            // Slide b still has 160 px to go.
            assertMagnifiedAt(h.seekSegment(h.crossFromStateIndex(0), 0.75f), 480, "slide b arrives")
            assertMagnifiedAt(h.jumpAndSettle(Storyboard.Index(1, 0)), 320, "slide b at rest")
        }
    }
}
