package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * A code card that is only as large as its code changes its size together with the words that stay in it, so
 * its edge never hides them. The card is dark green, and the last words are a comment in pure red.
 */
class CodeChangeCardGrowthTest {

    /** Code on a slide with two steps. The second step shows [after], or the same code when it is null. */
    private fun <T> onStage(before: String, after: String?, block: DocumentStageHarness.() -> T): T {
        val deck = DeckDocument(
            id = "card-growth",
            stage = compactStage(STAGE_W, STAGE_H),
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("code.comment" to "#FF0000"))),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    background = Fill.Solid("#000000"),
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "code",
                            // Without a height, so that the card also gets taller with its code.
                            frame = FrameSpec(x = 0.0, y = 0.0, w = STAGE_W.toDouble()),
                            code = CodePayload(
                                value = before,
                                language = "kotlin",
                                // Only a card with round corners cuts off what is outside it.
                                surface = SurfaceSpec(fill = Fill.Solid("#004000"), cornerRadius = 8.0, padding = PaddingSpec(12.0)),
                            ),
                            builds = listOfNotNull(
                                after?.let {
                                    Build.Change(beat = 1, durationMs = 1000, set = buildJsonObject { putJsonObject("code") { put("value", it) } })
                                },
                            ),
                        ),
                    ),
                ),
            ),
        )
        return DocumentStageHarness(deck).use(block)
    }

    private class Box(val left: Int, val top: Int, val right: Int, val bottom: Int, val pixels: Int)

    private fun RenderedFrame.boxOf(matches: (IntArray) -> Boolean): Box? {
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = -1
        var bottom = -1
        var pixels = 0
        for (y in 0 until height) for (x in 0 until width) {
            if (!matches(pixelRgba(x, y))) continue
            left = minOf(left, x)
            top = minOf(top, y)
            right = maxOf(right, x)
            bottom = maxOf(bottom, y)
            pixels++
        }
        return if (pixels == 0) null else Box(left, top, right, bottom, pixels)
    }

    private fun RenderedFrame.comment(): Box? = boxOf { (r, g, b) -> r >= 130 && g <= 90 && b <= 90 }

    private fun RenderedFrame.card(): Box = assertNotNull(boxOf { (r, g, b) -> r <= 4 && g in 60..68 && b <= 4 }, "the card")

    /** Plays the change and checks the comment and the card along the axis on which [start] and [end] read them. */
    private fun assertCommentStaysInCard(before: String, after: String, start: (Box) -> Int, end: (Box) -> Int) = onStage(before, after) {
        val oldFrame = jumpAndSettle(Storyboard.Index(0, 0))
        val newFrame = jumpAndSettle(Storyboard.Index(0, 1))
        val old = assertNotNull(oldFrame.comment(), "the comment before the step")
        val new = assertNotNull(newFrame.comment(), "the comment after the step")
        val grows = start(new) > start(old)
        assertTrue(abs(start(new) - start(old)) > 40, "the comment goes from ${start(old)} to ${start(new)}")

        var lastWord = start(old)
        var lastEdge = end(oldFrame.card())
        for (fraction in listOf(0.05f, 0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f, 0.95f)) {
            val frame = seekSegment(valueStateIndex(0, 0), fraction)
            val comment = assertNotNull(frame.comment(), "the comment shows at $fraction")
            assertTrue(comment.pixels > old.pixels * 0.8f, "at $fraction ${comment.pixels} of ${old.pixels} pixels of the comment show")
            val word = start(comment)
            val edge = end(frame.card())
            // The words start to move 150 ms into the step, which is 880 ms long.
            if (fraction <= 0.1f) assertTrue(abs(word - start(old)) <= 1, "at $fraction the comment is still at ${start(old)}, not at $word")
            assertTrue(end(comment) < edge, "at $fraction the comment ends at ${end(comment)}, inside the card that ends at $edge")
            assertTrue(if (grows) word >= lastWord - 1 else word <= lastWord + 1, "at $fraction the comment goes from $lastWord to $word")
            assertTrue(if (grows) edge >= lastEdge - 1 else edge <= lastEdge + 1, "at $fraction the card goes from $lastEdge to $edge")
            lastWord = word
            lastEdge = edge
        }
        assertTrue(abs(lastWord - start(new)) <= 2, "the comment ends at ${start(new)}, not at $lastWord")
        assertTrue(abs(lastEdge - end(newFrame.card())) <= 2, "the card ends at ${end(newFrame.card())}, not at $lastEdge")
    }

    @Test
    fun `the end of the longest line stays visible while the line gets longer`() =
        assertCommentStaysInCard(SHORT, LONG, start = { it.left }, end = { it.right })

    @Test
    fun `the end of the longest line stays visible while the line gets shorter`() =
        assertCommentStaysInCard(LONG, SHORT, start = { it.left }, end = { it.right })

    @Test
    fun `the last line stays visible while new lines push it down`() =
        assertCommentStaysInCard("// same", "val a = 1\nval b = 2\nval c = 3\n// same", start = { it.top }, end = { it.bottom })

    /** This one was so before too: it guards what must not change. */
    @Test
    fun `at rest, code that changes looks like code that does not`() {
        fun still(code: String) = onStage(code, after = null) { jumpAndSettle(Storyboard.Index(0, 0)) }
        val short = still(SHORT)
        val long = still(LONG)
        onStage(SHORT, LONG) {
            assertFramesEqual(short, jumpAndSettle(Storyboard.Index(0, 0)), "before the step", tolerance = 0)
            assertFramesEqual(long, jumpAndSettle(Storyboard.Index(0, 1)), "after the step", tolerance = 0)
        }
    }

    private companion object {
        const val STAGE_W = 1200
        const val STAGE_H = 300
        const val SHORT = "run(1) // same"
        const val LONG = "run(1, 2222, 3333, 4444) // same"
    }
}
