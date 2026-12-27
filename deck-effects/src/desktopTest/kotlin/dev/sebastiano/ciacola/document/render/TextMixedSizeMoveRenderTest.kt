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
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A "%" with a size of its own keeps that size when the size of its text changes, up to the last moving frame. */
@OptIn(ExperimentalTestApi::class)
class TextMixedSizeMoveRenderTest {

    private val black = Fill.Solid("#000000")

    private fun percent(size: Double, builds: List<Build> = emptyList(), number: String = "99") = NodeSpec(
        id = "percent",
        frame = FrameSpec(x = 20.0, y = 20.0, w = 560.0, h = 260.0),
        text = TextPayload(
            // Both sizes of the text use the same runs. The colour only tells the letters apart.
            RichTextValue.Runs(listOf(TextRun(text = number), TextRun(text = "%", size = 48.0, color = "#FF0000"))),
            font = "Inter",
            size = size,
            color = "#FFFFFF",
        ),
        builds = builds,
    )

    private fun deck(slides: List<SlideSpec>) = DeckDocument(
        id = "mixed-size-move",
        stage = compactStage(600, 300),
        fonts = listOf(DeckFontDeclaration(family = "Inter", src = "Inter-Regular.ttf", weight = 400)),
        slides = slides,
    )

    private fun RenderedFrame.box(inked: (IntArray) -> Boolean): List<Int> {
        val pixels = (0 until width * height).filter { inked(pixelRgba(it % width, it / width)) }
        assertTrue(pixels.isNotEmpty(), "the frame must show the letters")
        return listOf(pixels.minOf { it % width }, pixels.first() / width, pixels.maxOf { it % width }, pixels.last() / width)
    }

    private fun assertSameLetters(rest: RenderedFrame, frame: RenderedFrame, where: String) {
        val letters = mapOf<String, (IntArray) -> Boolean>(
            "99" to { it[1] > 128 },
            "%" to { it[0] > 128 && it[1] < 64 },
        )
        for ((name, inked) in letters) {
            val expected = rest.box(inked)
            val actual = frame.box(inked)
            assertTrue(
                expected.indices.all { abs(expected[it] - actual[it]) <= TOLERANCE_PX },
                "$where: $name is at $actual, and at rest at $expected",
            )
        }
    }

    @Test
    fun aChangeBuildStartsAndEndsOnTheTextAtRest() = runComposeUiTest { checkChange(number = "99") }

    /** The "%" is a word here, so it moves on its own and keeps its size. */
    @Test
    fun aWordWithItsOwnSizeStaysOnTheLine() = runComposeUiTest { checkChange(number = "99 ") }

    /** Scramble draws the letters itself, on the baseline of the piece. */
    @Test
    fun scrambleDrawsAWordWithItsOwnSizeOnTheLine() = runComposeUiTest {
        val enter = Build.Enter(beat = 1, effect = "scramble", by = DeliveryBy.Word, durationMs = 1000, curve = Curve.Linear)
        val slide = SlideSpec(id = "a", background = black, beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(percent(200.0, listOf(enter), number = "99 ")))
        DocumentStageHarness(deck(listOf(slide))).use { stage ->
            val after = stage.jumpAndSettle(Storyboard.Index(0, 1))
            val red: (IntArray) -> Boolean = { it[0] > 128 && it[1] < 64 }
            val (_, top, _, bottom) = after.box(red)
            // Other characters are shown on the way, so the check allows for their different heights.
            val middle = stage.seekSegment(stage.valueStateIndex(0, 0), 0.8f).box(red)
            assertTrue(abs(middle[3] - bottom) < 24 && abs(middle[1] - top) < 24, "the word is at $middle, and at rest from $top to $bottom")
        }
    }

    private fun checkChange(number: String) {
        for ((from, to) in SIZES) {
            val change = Build.Change(
                beat = 1,
                durationMs = 1000,
                curve = Curve.Linear,
                set = buildJsonObject { putJsonObject("text") { put("size", to) } },
            )
            val slide = SlideSpec(id = "a", background = black, beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(percent(from, listOf(change), number)))
            DocumentStageHarness(deck(listOf(slide))).use { stage ->
                val before = stage.jumpAndSettle(Storyboard.Index(0, 0))
                val after = stage.jumpAndSettle(Storyboard.Index(0, 1))
                val step = stage.valueStateIndex(0, 0)
                assertSameLetters(before, stage.seekSegment(step, 0.001f), "step from $from to $to, first frame")
                assertSameLetters(after, stage.seekSegment(step, 0.999f), "step from $from to $to, last frame")
            }
        }
    }

    @Test
    fun aMagicMoveStartsAndEndsOnTheTextAtRest() = runComposeUiTest {
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear)
        for ((from, to) in SIZES) {
            val slides = listOf(
                SlideSpec(id = "a", background = black, nodes = listOf(percent(from)), transition = move),
                SlideSpec(id = "b", background = black, nodes = listOf(percent(to))),
            )
            DocumentStageHarness(deck(slides)).use { stage ->
                val before = stage.jumpAndSettle(Storyboard.Index(0, 0))
                val after = stage.jumpAndSettle(Storyboard.Index(1, 0))
                val cross = stage.crossFromStateIndex(0)
                assertSameLetters(before, stage.seekSegment(cross, 0.001f), "move from $from to $to, first frame")
                assertSameLetters(after, stage.seekSegment(cross, 0.999f), "move from $from to $to, last frame")
            }
        }
    }

    private companion object {
        val SIZES = listOf(100.0 to 200.0, 200.0 to 100.0)

        /** The wrong size was tens of pixels off. Edges round differently on each platform. */
        const val TOLERANCE_PX = 4
    }
}
