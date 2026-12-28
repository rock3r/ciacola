package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Code that two slides share travels in a Magic Move as one card, and its code changes token by token.
 *
 * The card is dark green on black, and comments are pure red. It goes from the top left ([OLD_X], [OLD_Y])
 * to the bottom right ([NEW_X], [NEW_Y]), and the two places do not touch the one halfway.
 */
class CodeMagicMoveTest {

    private fun code(
        value: String,
        x: Int,
        y: Int,
        fill: String = GREEN,
        fit: String? = "fillWidth",
        highlightLines: List<Int> = emptyList(),
    ) = NodeSpec(
        id = "code",
        frame = FrameSpec(x.toDouble(), y.toDouble(), CARD_W.toDouble(), CARD_H.toDouble()),
        code = CodePayload(
            value = value,
            language = "kotlin",
            fit = fit,
            highlightLines = highlightLines,
            surface = SurfaceSpec(fill = Fill.Solid(fill), padding = PaddingSpec(8.0)),
        ),
    )

    private fun <T> onStage(from: NodeSpec, to: NodeSpec, block: DocumentStageHarness.() -> T): T {
        val deck = DeckDocument(
            id = "code-magic-move",
            stage = compactStage(STAGE_W, STAGE_H),
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("code.comment" to "#FF0000"))),
            palettes = mapOf("red" to SlidePaletteSpec(accent = "#FF0000"), "blue" to SlidePaletteSpec(accent = "#0000FF")),
            slides = listOf(
                SlideSpec(
                    id = "a",
                    palette = "red",
                    background = Fill.Solid("#000000"),
                    nodes = listOf(from),
                    transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear),
                ),
                SlideSpec(id = "b", palette = "blue", background = Fill.Solid("#000000"), nodes = listOf(to)),
            ),
        )
        return DocumentStageHarness(deck).use(block)
    }

    private fun DocumentStageHarness.move(fraction: Float): RenderedFrame = seekSegment(crossFromStateIndex(0), fraction)

    private class Box(val left: Int, val top: Int, val pixels: Int)

    /** Where the red words are, or null when there are none. */
    private fun RenderedFrame.redWords(): Box? {
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var pixels = 0
        for (y in 0 until height) for (x in 0 until width) {
            val (r, g, b) = pixelRgba(x, y)
            if (r < 130 || g > 90 || b > 90) continue
            left = minOf(left, x)
            top = minOf(top, y)
            pixels++
        }
        return if (pixels == 0) null else Box(left, top, pixels)
    }

    private fun RenderedFrame.strongestRed(): Int = (0 until height).maxOf { y -> (0 until width).maxOf { x -> pixelRgba(x, y)[0] } }

    /** The card is whole at ([x], [y]), read at its lower right, away from the code. */
    private fun RenderedFrame.assertCardAt(x: Int, y: Int, label: String) =
        assertColorNear(pixelColor(x + CARD_W - 4, y + CARD_H - 4), 0, 64, 0, tolerance = 3, label = "the card $label")

    private fun RenderedFrame.assertNoCardAt(x: Int, y: Int, label: String) {
        for ((dx, dy) in listOf(4 to 4, CARD_W / 2 to CARD_H / 2, CARD_W - 4 to CARD_H - 4)) {
            assertColorNear(pixelColor(x + dx, y + dy), 0, 0, 0, tolerance = 2, label = label)
        }
    }

    private fun RenderedFrame.assertOneCardHalfway() {
        assertCardAt(MID_X, MID_Y, "halfway")
        assertNoCardAt(OLD_X, OLD_Y, "the old place")
        assertNoCardAt(NEW_X, NEW_Y, "the new place")
    }

    @Test
    fun `halfway there is one card between the two places`() {
        onStage(code("val a = 1", OLD_X, OLD_Y), code("val b = 2", NEW_X, NEW_Y)) { move(0.5f).assertOneCardHalfway() }
    }

    @Test
    fun `the move starts as the old slide and ends as the new one`() {
        val from = code("val a = 1\n// same", OLD_X, OLD_Y, highlightLines = listOf(0))
        val to = code("// same\nval total = 25", NEW_X, NEW_Y, fit = "shrinkToWidth")
        onStage(from, to) {
            val old = jumpAndSettle(Storyboard.Index(0, 0))
            val new = jumpAndSettle(Storyboard.Index(1, 0))
            assertFramesEqual(old, move(0f), "at the start")
            assertFramesEqual(new, move(1f), "at the end")
            // The new card is only as wide as its code, so this looks at the lower left.
            val mid = move(0.5f)
            assertColorNear(mid.pixelColor(MID_X + 4, MID_Y + CARD_H - 4), 0, 64, 0, tolerance = 3, label = "the card halfway")
            mid.assertNoCardAt(OLD_X, OLD_Y, "the old place")
        }
    }

    @Test
    fun `right after the start and right before the end the travelling card looks like the slides`() {
        val from = code("val a = 1\n// same", OLD_X, OLD_Y)
        val to = code("// same\nval b = 2", OLD_X, OLD_Y)
        onStage(from, to) {
            val old = jumpAndSettle(Storyboard.Index(0, 0))
            val new = jumpAndSettle(Storyboard.Index(1, 0))
            assertFramesEqual(old, move(0.0005f), "right after the start", tolerance = 10)
            assertFramesEqual(new, move(0.9995f), "right before the end", tolerance = 10)
            // Two cards that fade into each other in one place would let the background through.
            move(0.5f).assertCardAt(OLD_X, OLD_Y, "stays solid")
        }
    }

    @Test
    fun `a word that stays is between its two positions halfway`() {
        onStage(code("// same", OLD_X, OLD_Y), code("val a = 1\n// same", NEW_X, NEW_Y)) {
            val old = assertNotNull(jumpAndSettle(Storyboard.Index(0, 0)).redWords(), "the comment on the old slide")
            val new = assertNotNull(jumpAndSettle(Storyboard.Index(1, 0)).redWords(), "the comment on the new slide")
            val mid = assertNotNull(move(0.5f).redWords(), "the comment halfway")
            assertTrue(new.top - old.top > NEW_Y - OLD_Y + 5, "the comment is one line lower in the new code")
            assertTrue(abs(mid.left - (old.left + new.left) / 2) <= 2, "x ${mid.left} between ${old.left} and ${new.left}")
            assertTrue(abs(mid.top - (old.top + new.top) / 2) <= 2, "y ${mid.top} between ${old.top} and ${new.top}")
            assertTrue(mid.pixels > old.pixels / 2, "and it does not fade")
        }
    }

    @Test
    fun `words of one slide fade inside the card on its way`() {
        val short = "val a = 1"
        val long = "val a = 1\n// more"
        onStage(code(long, OLD_X, OLD_Y), code(short, NEW_X, NEW_Y)) {
            val rest = assertNotNull(jumpAndSettle(Storyboard.Index(0, 0)).redWords())
            val leaving = assertNotNull(move(0.2f).redWords(), "the old comment is still there")
            assertTrue(abs(leaving.left - rest.left - (NEW_X - OLD_X) / 5) <= 3, "it moves with the card (${rest.left} to ${leaving.left})")
            val late = move(0.8f)
            assertEquals(0, late.redWords()?.pixels ?: 0, "the old comment is gone before the end")
            late.assertNoCardAt(OLD_X, OLD_Y, "the old place")
        }
        onStage(code(short, OLD_X, OLD_Y), code(long, NEW_X, NEW_Y)) {
            val rest = assertNotNull(jumpAndSettle(Storyboard.Index(1, 0)).redWords())
            assertEquals(0, move(0.2f).redWords()?.pixels ?: 0, "the new comment comes later")
            val arriving = assertNotNull(move(0.8f).redWords(), "the new comment")
            assertTrue(abs(rest.left - arriving.left - (NEW_X - OLD_X) / 5) <= 3, "it moves with the card (${arriving.left} to ${rest.left})")
        }
    }

    @Test
    fun `words that stay make room before new words show`() {
        onStage(code("// same", OLD_X, OLD_Y), code("val a = 1\n// same", NEW_X, NEW_Y)) {
            val old = assertNotNull(jumpAndSettle(Storyboard.Index(0, 0)).redWords())
            val new = assertNotNull(jumpAndSettle(Storyboard.Index(1, 0)).redWords())
            val late = assertNotNull(move(0.7f).redWords(), "the comment that stays")
            val cardY = OLD_Y + 0.7f * (NEW_Y - OLD_Y)
            val share = (late.top - cardY - (old.top - OLD_Y)) / ((new.top - NEW_Y) - (old.top - OLD_Y))
            assertTrue(share > 0.85f, "the comment is $share of the way down inside the card")
        }
        onStage(code("val a = 1", OLD_X, OLD_Y), code("// more\nval a = 1", NEW_X, NEW_Y)) {
            assertEquals(0, move(0.52f).redWords()?.pixels ?: 0, "the new comment waits for its room")
        }
        onStage(code("// more\nval a = 1", OLD_X, OLD_Y), code("val a = 1", NEW_X, NEW_Y)) {
            assertEquals(0, move(0.48f).redWords()?.pixels ?: 0, "the old comment is gone before other words take its place")
        }
    }

    @Test
    fun `going back and playing draw the same as seeking`() {
        val fractions = listOf(0.25f, 0.5f, 0.75f)
        val from = code("val a = 1\n// same", OLD_X, OLD_Y)
        val to = code("// same\nval b = 2", NEW_X, NEW_Y)
        onStage(from, to) {
            val cross = crossFromStateIndex(0)
            for (direction in listOf(AdvanceDirection.Forward, AdvanceDirection.Backward)) {
                jumpAndSettle(if (direction == AdvanceDirection.Forward) Storyboard.Index(0, 0) else Storyboard.Index(1, 0))
                val exact = HashMap<Float, Float>()
                val (played, _) = advanceAndCaptureMultiple(
                    direction,
                    fractions,
                    matchSegment = { a, b -> minOf(a, b) == cross },
                    onCapture = { target, fraction -> exact[target] = fraction },
                )
                played.getValue(0.5f).assertCardAt(MID_X, MID_Y, "halfway, $direction")
                for (target in fractions) {
                    val sought = move(exact.getValue(target))
                    assertFramesEqual(sought, played.getValue(target), "$direction at $target", tolerance = 4)
                }
            }
        }
    }

    @Test
    fun `the same code on both slides just travels`() {
        val same = "val a = 1\n// same"
        onStage(code(same, OLD_X, OLD_Y), code(same, NEW_X, NEW_Y)) {
            val rest = jumpAndSettle(Storyboard.Index(0, 0))
            val mid = move(0.5f)
            mid.assertOneCardHalfway()
            // Halfway is a whole number of pixels away, so the card is drawn exactly as at rest.
            var worst = 0
            for (y in 0 until CARD_H) for (x in 0 until CARD_W) {
                val expected = rest.pixelRgba(OLD_X + x, OLD_Y + y)
                val actual = mid.pixelRgba(MID_X + x, MID_Y + y)
                for (channel in 0..2) worst = maxOf(worst, abs(expected[channel] - actual[channel]))
            }
            assertTrue(worst <= 4, "the card is as at rest (largest difference $worst)")
        }
    }

    @Test
    fun `the card goes from the colours of one palette to those of the other`() {
        onStage(code("val a = 1", OLD_X, OLD_Y, fill = "accent"), code("val b = 2", NEW_X, NEW_Y, fill = "accent")) {
            val mid = move(0.5f).pixelColor(MID_X + CARD_W - 4, MID_Y + CARD_H - 4)
            val expected = lerp(Color.Red, Color.Blue, 0.5f)
            assertColorNear(
                mid,
                (expected.red * 255).toInt(),
                (expected.green * 255).toInt(),
                (expected.blue * 255).toInt(),
                label = "the card halfway",
            )
        }
    }

    @Test
    fun `a card of its own blends with the default card of the other slide`() {
        fun NodeSpec.withDefaultCard() = copy(code = code?.copy(surface = null))
        val old = code("val a = 1", OLD_X, OLD_Y, fill = "accent")
        val new = code("val a = 1", NEW_X, NEW_Y, fill = "accent")
        for ((from, to) in listOf(old.withDefaultCard() to new, old to new.withDefaultCard())) {
            onStage(from, to) {
                // The middle of the card, below the code and away from the border.
                fun RenderedFrame.cardFill(x: Int, y: Int) = pixelColor(x + CARD_W / 2, y + CARD_H - 12)
                val start = jumpAndSettle(Storyboard.Index(0, 0)).cardFill(OLD_X, OLD_Y)
                val end = jumpAndSettle(Storyboard.Index(1, 0)).cardFill(NEW_X, NEW_Y)
                assertTrue(abs(start.red - end.red) + abs(start.blue - end.blue) > 0.5f, "the two cards differ")
                val expected = lerp(start, end, 0.5f)
                for (fraction in listOf(0.49f, 0.51f)) {
                    assertColorNear(
                        move(fraction).cardFill(MID_X, MID_Y),
                        (expected.red * 255).toInt(),
                        (expected.green * 255).toInt(),
                        (expected.blue * 255).toInt(),
                        tolerance = 10,
                        label = "the card at $fraction",
                    )
                }
            }
        }
    }

    @Test
    fun `a line that loses its highlight goes to its new strength`() {
        // The highlighted line is empty, so the only red is that of the line that gets dimmed.
        val value = "\n// same"
        onStage(code(value, OLD_X, OLD_Y), code(value, NEW_X, NEW_Y, highlightLines = listOf(0))) {
            val full = jumpAndSettle(Storyboard.Index(0, 0)).strongestRed()
            val dimmed = jumpAndSettle(Storyboard.Index(1, 0)).strongestRed()
            val mid = move(0.5f)
            mid.assertOneCardHalfway()
            assertTrue(mid.strongestRed() in dimmed + 20..full - 20, "${mid.strongestRed()} between $dimmed and $full")
        }
    }

    @Test
    fun `code in a stack changes on its way too`() {
        fun stack(value: String, x: Int, y: Int) = NodeSpec(
            id = "stack",
            frame = FrameSpec(x.toDouble(), y.toDouble(), CARD_W.toDouble(), CARD_H.toDouble()),
            stack = ContainerPayload(children = listOf(code(value, 0, 0))),
        )
        onStage(stack("// same", OLD_X, OLD_Y), stack("val a = 1\n// same", NEW_X, NEW_Y)) {
            val old = assertNotNull(jumpAndSettle(Storyboard.Index(0, 0)).redWords())
            val new = assertNotNull(jumpAndSettle(Storyboard.Index(1, 0)).redWords())
            val frame = move(0.5f)
            frame.assertOneCardHalfway()
            val mid = assertNotNull(frame.redWords(), "the comment halfway")
            assertTrue(abs(mid.top - (old.top + new.top) / 2) <= 2, "y ${mid.top} between ${old.top} and ${new.top}")
        }
    }

    /** This one was so before too: it guards what must not change. */
    @Test
    fun `code and another kind of element with one id still fade in their places`() {
        val shape = NodeSpec(
            id = "code",
            frame = FrameSpec(NEW_X.toDouble(), NEW_Y.toDouble(), CARD_W.toDouble(), CARD_H.toDouble()),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(GREEN)),
        )
        onStage(code("val a = 1", OLD_X, OLD_Y), shape) { move(0.5f).assertNoCardAt(MID_X, MID_Y, "between the two places") }
    }

    private companion object {
        const val GREEN = "#004000"
        const val STAGE_W = 520
        const val STAGE_H = 400
        const val CARD_W = 180
        const val CARD_H = 100
        const val OLD_X = 10
        const val OLD_Y = 10
        const val NEW_X = 330
        const val NEW_Y = 290
        const val MID_X = 170
        const val MID_Y = 150
    }
}
