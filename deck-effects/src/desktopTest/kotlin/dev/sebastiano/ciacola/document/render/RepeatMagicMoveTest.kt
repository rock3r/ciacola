package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RepeatSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.Vec2
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Repeat copies keep drawing while a Magic Move carries their node to the next slide. Matched copies
 * blend between the two slides' repeats; a node that only one slide repeats fades its copies with the
 * move, and an unmatched node keeps its copies while it fades.
 *
 * Shapes, not text, so the pixels do not depend on platform glyph hinting.
 */
class RepeatMagicMoveTest {

    /** A white square at stage x 100..200, y 200..300; copy k sits k × 200 px to the right. */
    private fun squares(id: String = "squares", repeat: RepeatSpec?) = NodeSpec(
        id = id,
        frame = FrameSpec(100.0, 200.0, 100.0, 100.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
        repeat = repeat,
    )

    private fun copies(count: Int) = RepeatSpec(count = count, step = Vec2(200.0, 0.0))

    private fun doc(from: NodeSpec, to: NodeSpec) = DeckDocument(
        id = "repeat-magic-move",
        stage = compactStage(1000, 500),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                nodes = listOf(from),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear),
            ),
            SlideSpec(id = "b", background = Fill.Solid("#000000"), nodes = listOf(to)),
        ),
    )

    /** Red channel at the centre of copy [k] (0 = the original). */
    private fun RenderedFrame.copyRed(k: Int): Int = pixelRgba(150 + 200 * k, 250)[0]

    private fun midFrame(document: DeckDocument): RenderedFrame = DocumentStageHarness(document).use { h ->
        h.settle(4)
        h.seekSegment(h.crossFromStateIndex(0), 0.5f)
    }

    @Test
    fun `copies on both slides stay drawn through the move`() {
        val mid = midFrame(doc(squares(repeat = copies(2)), squares(repeat = copies(2))))
        for (k in 0..2) assertTrue(mid.copyRed(k) > 200, "copy $k draws mid-move (red ${mid.copyRed(k)})")
    }

    @Test
    fun `copies only the incoming slide has fade in with the move`() {
        val mid = midFrame(doc(squares(repeat = copies(1)), squares(repeat = copies(3))))
        assertTrue(mid.copyRed(1) > 200, "the paired copy draws (red ${mid.copyRed(1)})")
        for (k in 2..3) {
            assertTrue(mid.copyRed(k) in 60..200, "copy $k is fading in (red ${mid.copyRed(k)})")
        }
    }

    @Test
    fun `copies of a repeat that the incoming slide drops fade out with the move`() {
        val mid = midFrame(doc(squares(repeat = copies(2)), squares(repeat = null)))
        assertTrue(mid.copyRed(0) > 200, "the original draws (red ${mid.copyRed(0)})")
        for (k in 1..2) {
            assertTrue(mid.copyRed(k) in 60..200, "copy $k is fading out (red ${mid.copyRed(k)})")
        }
    }

    @Test
    fun `an unmatched node keeps its copies while it fades`() {
        val mid = midFrame(doc(squares(id = "old", repeat = copies(2)), squares(id = "new", repeat = null).copy(frame = FrameSpec(100.0, 0.0, 10.0, 10.0))))
        for (k in 1..2) {
            assertTrue(mid.copyRed(k) in 40..220, "copy $k of the leaving node draws while it fades (red ${mid.copyRed(k)})")
        }
    }
}
