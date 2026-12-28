package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Words that are in the code before and after a Build Step, looked at while the step plays. Comments are pure red. */
class CodeWordsThatStayTest {

    private fun <T> onStage(code: String, vararg change: Pair<String, JsonElement>, block: DocumentStageHarness.() -> T): T {
        val deck = DeckDocument(
            id = "words-that-stay",
            stage = compactStage(),
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("code.comment" to "#FF0000"))),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    background = Fill.Solid("#0F172A"),
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "code",
                            frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 240.0),
                            code = CodePayload(value = code, language = "kotlin", fit = "fillWidth"),
                            builds = listOf(
                                Build.Change(beat = 1, durationMs = 1000, set = JsonObject(mapOf("code" to JsonObject(change.toMap())))),
                            ),
                        ),
                    ),
                ),
            ),
        )
        return DocumentStageHarness(deck).use(block)
    }

    private fun value(code: String) = "value" to JsonPrimitive(code)

    private fun RenderedFrame.redPixels(): Int =
        (0 until 400).sumOf { x -> (0 until 240).count { y -> pixelRgba(x, y).let { it[0] > 150 && it[1] < 70 && it[2] < 70 } } }

    private fun RenderedFrame.green(): Long =
        (0 until 400).sumOf { x -> (0 until 240).sumOf { y -> pixelRgba(x, y)[1].toLong() } }

    /** All that this frame draws over the [empty] card. */
    private fun RenderedFrame.inkOver(empty: RenderedFrame): Float =
        rgba.indices.sumOf { abs((rgba[it].toInt() and 0xFF) - (empty.rgba[it].toInt() and 0xFF)) }.toFloat()

    private fun emptyCard(): RenderedFrame = onStage(" ", value(" ")) { jumpAndSettle(Storyboard.Index(0, 0)) }

    @Test
    fun `words that become a comment go to its colour during the step`() {
        onStage("total price", value("// total price")) {
            val plain = jumpAndSettle(Storyboard.Index(0, 0))
            val comment = jumpAndSettle(Storyboard.Index(0, 1))
            assertEquals(0, plain.redPixels())
            assertTrue(comment.redPixels() > 0, "a comment at rest")

            val step = valueStateIndex(0, 0)
            assertEquals(0, seekSegment(step, 0.03f).redPixels(), "the step starts with the colours that were there")
            assertTrue(seekSegment(step, 0.5f).green() in comment.green() + 1 until plain.green(), "halfway, between the two")
            assertTrue(seekSegment(step, 0.97f).redPixels() > comment.redPixels() / 2, "the step ends as a comment")
        }
    }

    @Test
    fun `going back, the words keep the colour of the comment at first`() {
        onStage("total price", value("// total price")) {
            val comment = jumpAndSettle(Storyboard.Index(0, 1)).redPixels()
            val (frames, _) = advanceAndCaptureMultiple(AdvanceDirection.Backward, listOf(0.03f, 0.97f))
            assertTrue(frames.getValue(0.97f).redPixels() > comment / 2, "the words are still a comment, not only its slashes")
            assertEquals(0, frames.getValue(0.03f).redPixels(), "and plain code at the end")
        }
    }

    @Test
    fun `a comment that opens on the line above them does not colour the words at once`() {
        onStage("alpha\nbeta", value("/*\nalpha\nbeta */")) {
            assertTrue(jumpAndSettle(Storyboard.Index(0, 1)).redPixels() > 0, "both lines are in the comment")
            assertEquals(0, seekSegment(valueStateIndex(0, 0), 0.03f).redPixels())
        }
    }

    @Test
    fun `equal lines stay visible while one of them is highlighted`() {
        val empty = emptyCard()
        onStage("yield()\nyield()", "highlightLines" to JsonArray(listOf(JsonPrimitive(0)))) {
            // The second line only gets dimmer, so no frame has less than the end of the step.
            val end = jumpAndSettle(Storyboard.Index(0, 1)).inkOver(empty)
            for (fraction in listOf(0.3f, 0.45f, 0.5f, 0.6f)) {
                val ink = seekSegment(valueStateIndex(0, 0), fraction).inkOver(empty)
                assertTrue(ink > end * 0.95f, "at $fraction the code draws $ink, and $end at the end")
            }
            val (frames, _) = advanceAndCaptureMultiple(AdvanceDirection.Backward, listOf(0.5f))
            assertTrue(frames.getValue(0.5f).inkOver(empty) > end * 0.95f, "going back")
        }
    }

    @Test
    fun `a line stays visible while an equal line is added below it`() {
        val empty = emptyCard()
        onStage("yield()", value("yield()\nyield()")) {
            val oneLine = jumpAndSettle(Storyboard.Index(0, 0)).inkOver(empty)
            for (fraction in listOf(0.3f, 0.45f, 0.5f)) {
                val ink = seekSegment(valueStateIndex(0, 0), fraction).inkOver(empty)
                assertTrue(ink > oneLine * 0.95f, "at $fraction the code draws $ink, and $oneLine before the step")
            }
        }
    }
}
