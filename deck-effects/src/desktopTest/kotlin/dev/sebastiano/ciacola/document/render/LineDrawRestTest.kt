package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.HeadStyle
import dev.sebastiano.ciacola.document.LineHeads
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.effects.deckHeadLengthPx
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A Line Draw build draws the line that stays on the slide after it: its last frame is the slide at rest. */
class LineDrawRestTest {

    private val directions = listOf("startToEnd", "endToStart", "fromCenter", "clockwise", "counterClockwise")

    private fun harness(shape: ShapePayload, frame: FrameSpec, direction: String): DocumentStageHarness {
        val draw = Build.Enter(beat = 1, effect = "lineDraw", direction = direction, durationMs = 1000, curve = Curve.Linear)
        val slide = SlideSpec(
            id = "s",
            background = Fill.Solid("#000000"),
            beats = listOf(BeatSpec(), BeatSpec()),
            nodes = listOf(NodeSpec(id = "line", frame = frame, shape = shape, builds = listOf(draw))),
        )
        return DocumentStageHarness(DeckDocument(id = "line-draw", stage = compactStage(400, 240), slides = listOf(slide)))
    }

    private fun DocumentStageHarness.drawnAt(fraction: Float): RenderedFrame = seekSegment(valueStateIndex(0, 0), fraction)

    private fun DocumentStageHarness.atRest(): RenderedFrame = jumpAndSettle(Storyboard.Index(0, 1))

    private fun RenderedFrame.level(x: Int, y: Int): Int = pixelRgba(x, y)[0]

    private fun RenderedFrame.drawnPixels(): Int = (0 until height).sumOf { y -> (0 until width).count { x -> level(x, y) > 128 } }

    /** The pixels that this frame draws and [rest] does not. */
    private fun RenderedFrame.drawnOutside(rest: RenderedFrame): Int =
        (0 until height).sumOf { y -> (0 until width).count { x -> level(x, y) > 200 && rest.level(x, y) < 50 } }

    private fun rect(stroke: StrokeSpec) = ShapePayload(geometry = ShapeGeometry.Rect, stroke = stroke)

    private val rectFrame = FrameSpec(60.0, 40.0, 280.0, 160.0)

    @Test
    fun `the dashes of an outline stay where they are when it is drawn`() {
        val shape = rect(StrokeSpec(color = "#FFFFFF", width = 6.0, dash = listOf(20.0, 14.0)))
        for (direction in directions) {
            harness(shape, rectFrame, direction).use { h ->
                val rest = h.atRest()
                val halfway = h.drawnAt(0.5f)
                val share = halfway.drawnPixels().toFloat() / rest.drawnPixels()
                assertTrue(share in 0.4f..0.6f, "$direction draws half of the outline halfway, not $share")
                assertTrue(halfway.drawnOutside(rest) <= 8, "$direction draws ${halfway.drawnOutside(rest)} px in the gaps halfway")
                assertFramesEqual(rest, h.drawnAt(1f), "the last frame of $direction", tolerance = 8, maxDifferingPixels = 8)
                assertFramesEqual(halfway, h.drawnAt(0.5f), "$direction on the way back", tolerance = 8, maxDifferingPixels = 8)
            }
        }
    }

    @Test
    fun `a head at the end of an open path stays there when the path is drawn from its end`() {
        // It goes up from (40, 160) to (180, 80) and down to (320, 160), so counterclockwise starts at its end.
        val shape = ShapePayload(
            geometry = ShapeGeometry.Path("M 0 80 L 140 0 L 280 80"),
            stroke = StrokeSpec(color = "#FFFFFF", width = 6.0),
            heads = LineHeads(end = HeadStyle.Filled),
        )
        harness(shape, FrameSpec(40.0, 80.0, 280.0, 80.0), "counterClockwise").use { h ->
            val rest = h.atRest()
            assertTrue(rest.level(310, 154) > 200, "the head is at the end at rest")
            val later = h.drawnAt(0.6f)
            assertTrue(later.level(310, 154) > 200, "the head is at the end while the line is drawn")
            assertTrue(later.level(60, 149) < 50, "the start of the path is not drawn yet")
            assertTrue(later.drawnOutside(rest) <= 8, "${later.drawnOutside(rest)} px are drawn where the line is not at rest")
            assertFramesEqual(rest, h.drawnAt(1f), "the last frame", tolerance = 8, maxDifferingPixels = 8)
        }
    }

    @Test
    fun `a straight line is drawn from its start in both turns`() {
        val shape = ShapePayload(geometry = ShapeGeometry.Line, stroke = StrokeSpec(color = "#FFFFFF", width = 6.0))
        for (direction in listOf("clockwise", "counterClockwise")) {
            harness(shape, FrameSpec(40.0, 40.0, 310.0, 170.0), direction).use { h ->
                val halfway = h.drawnAt(0.5f)
                assertTrue(halfway.level(102, 74) > 200, "$direction draws the first half first")
                assertTrue(halfway.level(288, 176) < 50, "$direction draws the second half later")
            }
        }
    }

    @Test
    fun `the head of a thick line is wider than the line`() {
        val shape = ShapePayload(
            geometry = ShapeGeometry.Line,
            stroke = StrokeSpec(color = "#FFFFFF", width = 40.0),
            heads = LineHeads(end = HeadStyle.Filled),
        )
        fun RenderedFrame.heightAt(x: Int): Int = (0 until height).count { level(x, it) > 128 }
        harness(shape, FrameSpec(40.0, 120.0, 300.0, 0.0), "startToEnd").use { h ->
            // The head ends at x 340 at rest, and at x 220 when 60% of the line is drawn.
            for ((frame, tip) in listOf(h.atRest() to 340, h.drawnAt(0.6f) to 220, h.drawnAt(1f) to 340)) {
                assertTrue(frame.heightAt(80) in 38..42, "the line is ${frame.heightAt(80)} px wide")
                assertTrue(frame.heightAt(tip - 55) >= 50, "the head is ${frame.heightAt(tip - 55)} px wide at x ${tip - 55}")
                assertTrue(frame.heightAt(tip - 8) <= 14, "the head is ${frame.heightAt(tip - 8)} px wide near its tip")
            }
        }
    }

    @Test
    fun `heads keep their length on lines up to 24 px`() {
        assertEquals(listOf(10f, 16.8f, 36f, 36f), listOf(1f, 4f, 10f, 24f).map(::deckHeadLengthPx))
        assertEquals(60f, deckHeadLengthPx(40f))
    }
}
