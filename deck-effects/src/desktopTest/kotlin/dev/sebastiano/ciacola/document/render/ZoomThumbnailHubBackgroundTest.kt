package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.ZoomBackground
import dev.sebastiano.ciacola.document.ZoomPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A zoom thumbnail without a background of its own shows the hub behind everything the target draws. */
class ZoomThumbnailHubBackgroundTest {

    /** How many pixels of the hub have the green background of the slide in the thumbnail. */
    private fun greenPixels(background: ZoomBackground): Int {
        val loupe = NodeSpec(
            id = "lens",
            loupe = LoupePayload(
                mode = LoupeModes.GLASS,
                target = "dot",
                zoom = 2.0,
                size = 200.0,
                thickness = 0.0,
                children = listOf(
                    NodeSpec(
                        id = "dot",
                        frame = FrameSpec(310.0, 170.0, 20.0, 20.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
                    ),
                ),
            ),
        )
        val card = NodeSpec(id = "card", frame = FrameSpec(0.0, 0.0, 640.0, 360.0), zoom = ZoomPayload(target = "t", background = background))
        val doc = DeckDocument(
            id = "zoom-hub-background",
            stage = compactStage(640, 360),
            slides = listOf(
                SlideSpec(id = "hub", background = Fill.Solid("#400000"), nodes = listOf(card)),
                SlideSpec(id = "t", background = Fill.Solid("#00FF00"), nodes = listOf(loupe)),
            ),
        )
        return DocumentStageHarness(doc, initialConfig = DocumentRenderConfig(baseDensity = 1f, fontsDir = bundledFontsDirPath())).use { h ->
            val frame = h.settle(6)
            assertTrue(frame.pixelRgba(320, 180).take(3).all { it > 200 }, "the thumbnail draws the dot")
            frame.width * frame.height - frame.countNonMatchingPixels(0, 255, 0, tolerance = 40)
        }
    }

    @Test
    fun `a glass loupe in a thumbnail on the hub's background has the hub's colour in its lens`() {
        assertEquals(0, greenPixels(ZoomBackground.Hub))
        assertTrue(greenPixels(ZoomBackground.Target) > 200_000, "a thumbnail with its own background still draws it")
    }
}
