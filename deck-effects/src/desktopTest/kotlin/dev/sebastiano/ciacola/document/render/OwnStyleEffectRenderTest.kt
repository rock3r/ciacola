package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MotionChannelSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

/** Effects that play by word or letter on a text where one word, drawn in red, has a font or a size of its own. */
@OptIn(ExperimentalTestApi::class)
class OwnStyleEffectRenderTest {

    private val black = Fill.Solid("#000000")

    private class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val centerY get() = (top + bottom) / 2f
        override fun toString() = "[$left, $top, $right, $bottom]"
    }

    private fun RenderedFrame.box(inked: (IntArray) -> Boolean): Box {
        val pixels = (0 until width * height).filter { inked(pixelRgba(it % width, it / width)) }
        assertTrue(pixels.isNotEmpty(), "the frame must show the letters")
        return Box(pixels.minOf { it % width }, pixels.first() / width, pixels.maxOf { it % width }, pixels.last() / width)
    }

    private fun RenderedFrame.white() = box { it[1] > 128 }

    private fun RenderedFrame.red() = box { it[0] > 128 && it[1] < 64 }

    /** [check] gets the text at rest and the frame at [t] of [build], which plays on the second step. */
    private fun atProgress(t: Float, runs: List<TextRun>, build: Build, check: (rest: RenderedFrame, frame: RenderedFrame) -> Unit) {
        val text = NodeSpec(
            id = "text",
            frame = FrameSpec(x = 100.0, y = 100.0, w = 1000.0, h = 300.0),
            text = TextPayload(RichTextValue.Runs(runs), font = "Inter", size = 200.0, color = "#FFFFFF"),
            builds = listOf(build),
        )
        val document = DeckDocument(
            id = "own-style",
            stage = compactStage(1200, 500),
            fonts = listOf(
                DeckFontDeclaration(family = "Inter", src = "Inter-Regular.ttf", weight = 400),
                DeckFontDeclaration(family = "Nanum Pen Script", src = "NanumPenScript-Regular.ttf", weight = 400),
            ),
            slides = listOf(SlideSpec(id = "a", background = black, beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(text))),
        )
        DocumentStageHarness(document).use { stage ->
            val rest = stage.jumpAndSettle(Storyboard.Index(0, 1))
            check(rest, stage.seekSegment(stage.valueStateIndex(0, 0), t))
        }
    }

    /** The line has the height of Inter, whose letters start lower than those of the other font. */
    @Test
    fun scrambleKeepsAWordWithItsOwnFontOnTheLine() = runComposeUiTest {
        val runs = listOf(TextRun("on "), TextRun("nnn", font = "Nanum Pen Script", color = "#FF0000"))
        // All characters are the same as at rest, so only their place can differ.
        val args = mapOf("characters" to JsonPrimitive("n"))
        val scramble = Build.Enter(beat = 1, effect = "scramble", by = DeliveryBy.Word, durationMs = 1000, curve = Curve.Linear, args = args)
        atProgress(0.8f, runs, scramble) { rest, frame ->
            assertTrue(abs(rest.red().bottom - frame.red().bottom) <= 6, "the word is at ${frame.red()}, and at rest at ${rest.red()}")
        }
    }

    @Test
    fun spinTurnsASmallWordAroundItself() = runComposeUiTest {
        val runs = listOf(TextRun("on "), TextRun("oo", size = 60.0, color = "#FF0000"))
        val spin = Build.Emphasis(beat = 1, effect = "spin", by = DeliveryBy.Word, durationMs = 1000, curve = Curve.Linear)
        atProgress(0.5f, runs, spin) { rest, frame ->
            // The middle of a line is a little above the middle of the letter "o".
            assertTrue(abs(rest.red().centerY - frame.red().centerY) <= 24f, "the word is at ${frame.red()}, and at rest at ${rest.red()}")
        }
    }

    /** Letters that only come closer grow away from the point the viewer looks at, which the whole text shares. */
    @Test
    fun aSmallWordComesCloserFromTheSamePointAsTheRest() = runComposeUiTest {
        val runs = listOf(TextRun("H "), TextRun("HH", size = 60.0, color = "#FF0000"))
        val channels = mapOf("offsetZ" to 1.5, "offsetY" to 0.0, "opacity" to 1.0).mapValues { (_, at) -> MotionChannelSpec(from = at, to = at) }
        val closer = Build.Enter(beat = 1, effect = "rise", by = DeliveryBy.Word, durationMs = 1000, curve = Curve.Linear, channels = channels)
        atProgress(0.5f, runs, closer) { rest, frame ->
            fun viewedAt(before: Box, after: Box): Float {
                val growth = (after.bottom - after.top + 1f) / (before.bottom - before.top + 1f)
                assertTrue(growth > 1.2f, "the letters come closer: $after, at rest $before")
                return (before.bottom + 1f - (after.bottom + 1f) / growth) / (1f - 1f / growth)
            }
            val word = viewedAt(rest.red(), frame.red())
            val others = viewedAt(rest.white(), frame.white())
            assertTrue(abs(word - others) <= 20f, "the word is seen from $word, and the rest from $others")
        }
    }

    /** Almost edge-on, the viewer already sees the back of the word, which must not show. */
    @Test
    fun aSmallWordThatTurnsAwayDoesNotShowItsBack() = runComposeUiTest {
        val runs = listOf(TextRun("H "), TextRun("HH", size = 60.0, color = "#FF0000"))
        val channels = mapOf("rotationX" to -85.0, "offsetY" to 0.0, "opacity" to 1.0).mapValues { (_, at) -> MotionChannelSpec(from = at, to = at) }
        val turned = Build.Enter(beat = 1, effect = "rise", by = DeliveryBy.Word, durationMs = 1000, curve = Curve.Linear, channels = channels)
        atProgress(0.5f, runs, turned) { rest, frame ->
            rest.red()
            frame.white()
            val brightest = (0 until frame.width * frame.height).maxOf {
                val pixel = frame.pixelRgba(it % frame.width, it / frame.width)
                if (pixel[1] < 24) pixel[0] else 0
            }
            assertTrue(brightest < 24, "the back of the word shows, with a red of $brightest")
        }
    }

    @Test
    fun trackingKeepsLargeLettersOffSmallOnes() = runComposeUiTest {
        // The large word is right of the middle, so it moves towards the last word.
        val runs = listOf(
            TextRun("we ship ", size = 48.0, color = "#0000FF"),
            TextRun("FAST"),
            TextRun(" now", size = 48.0, color = "#FF0000"),
        )
        val breathe = Build.Emphasis(beat = 1, effect = "trackingBreathe", by = DeliveryBy.Character, durationMs = 1000, curve = Curve.Linear)
        atProgress(0.5f, runs, breathe) { rest, frame ->
            assertTrue(frame.white().right > rest.white().right + 20, "the letters move apart: ${frame.white()}, at rest ${rest.white()}")
            assertTrue(frame.white().right < frame.red().left, "the words overlap: ${frame.white()} and ${frame.red()}")
        }
    }
}
