package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A shimmer or sheen draws its node through an offscreen layer. The layer must hold the outer half of
 * a centred stroke too, or the stroke gets thinner while the effect plays and pops back at the end.
 */
class ContentEffectStrokeOverflowTest {

    /** A 20 px outline centred on the frame x 100..900, y 60..140, so it reaches 10 px past each edge. */
    private fun doc(effect: String) = DeckDocument(
        id = "content-effect-overflow",
        stage = compactStage(1000, 200),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "outline",
                        frame = FrameSpec(100.0, 60.0, 800.0, 80.0),
                        shape = ShapePayload(
                            geometry = ShapeGeometry.Rect,
                            stroke = StrokeSpec(color = "#FFCC00", width = 20.0),
                        ),
                        builds = listOf(Build.Emphasis(beat = 1, effect = effect, durationMs = 400, curve = Curve.Linear)),
                    ),
                ),
            ),
        ),
    )

    private fun assertOuterStrokeDraws(effect: String) = DocumentStageHarness(doc(effect)).use { h ->
        h.settle(4)
        // The middle of the outer half of each side: 5 px past the frame.
        val outer = mapOf("top" to (500 to 55), "bottom" to (500 to 145), "left" to (95 to 100), "right" to (905 to 100))
        val rest = h.renderCurrent()
        for ((side, at) in outer) {
            val red = rest.pixelRgba(at.first, at.second)[0]
            assertTrue(red > 200, "control: the $side stroke draws at rest (red $red)")
        }
        val mid = h.seekSegment(h.valueStateIndex(0, 0), 0.5f)
        // The band of the effect shades the stroke, so the inner half next to it says what to expect.
        val inner = mapOf("top" to (500 to 65), "bottom" to (500 to 135), "left" to (105 to 100), "right" to (895 to 100))
        for ((side, at) in outer) {
            val red = mid.pixelRgba(at.first, at.second)[0]
            val beside = inner.getValue(side).let { (x, y) -> mid.pixelRgba(x, y)[0] }
            assertTrue(beside > 100, "control: the inner half of the $side stroke draws during $effect (red $beside)")
            assertTrue(abs(red - beside) < 40, "the outer half of the $side stroke draws during $effect like the inner half (red $red, inner $beside)")
        }
    }

    @Test
    fun `an outline keeps its outer stroke through a shimmer`() = assertOuterStrokeDraws("shimmer")

    @Test
    fun `an outline keeps its outer stroke through a sheen`() = assertOuterStrokeDraws("sheen")
}
