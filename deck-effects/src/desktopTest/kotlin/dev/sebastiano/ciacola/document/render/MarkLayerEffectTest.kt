package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.effects.v2.BuildEffects
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

/**
 * A mark sits on its text's glyphs, but its own layer effects still move its ink: a mark that
 * moves in travels with the effect and comes to rest on the text.
 */
class MarkLayerEffectTest {

    private fun doc() = DeckDocument(
        id = "mark-layer-effect",
        stage = compactStage(1000, 400),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "m",
                        mark = MarkPayload(anchor = "t", start = 5, end = 14, color = "#FF0000", opacity = 1.0, shape = MarkStyles.SHAPE_RECT),
                        // A short move, so the mark stays on stage halfway through it.
                        builds = listOf(Build.Enter(beat = 1, effect = BuildEffects.MOVE_IN, args = mapOf("distance" to JsonPrimitive(200)))),
                    ),
                    NodeSpec(
                        id = "t",
                        frame = FrameSpec(100.0, 150.0, 800.0, 100.0),
                        text = TextPayload(RichTextValue.Plain("Draw attention here")),
                    ),
                ),
            ),
        ),
    )

    /** The mean x of the mark's red ink, and how many pixels it covers. */
    private fun redInk(frame: RenderedFrame, width: Int, height: Int): Pair<Double, Int> {
        var sum = 0L
        var count = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val p = frame.pixelRgba(x, y)
                if (p[0] > 200 && p[1] < 80 && p[2] < 80) {
                    sum += x
                    count++
                }
            }
        }
        return (if (count == 0) Double.NaN else sum.toDouble() / count) to count
    }

    @Test
    fun `a mark that moves in carries its ink with the effect and rests on its text`() {
        DocumentStageHarness(doc()).use { h ->
            val (restX, restCount) = redInk(h.jumpAndSettle(Storyboard.Index(0, 1)), h.width, h.height)
            assertTrue(restCount > 200, "the mark draws at rest ($restCount red pixels)")
            val (midX, midCount) = redInk(h.seekSegment(h.valueStateIndex(0, 0), 0.5f), h.width, h.height)
            assertTrue(midCount > 0, "the mark draws halfway through its move ($midCount red pixels)")
            assertTrue(abs(midX - restX) > 20.0, "halfway through, the ink is away from its resting place (mid x $midX, rest x $restX)")
        }
    }
}
