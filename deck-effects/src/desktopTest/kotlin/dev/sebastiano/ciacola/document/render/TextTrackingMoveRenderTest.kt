package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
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
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A deck text that changes only its `tracking` moves its letters, between slides and in a `change` build. */
@OptIn(ExperimentalTestApi::class)
class TextTrackingMoveRenderTest {

    private fun word(
        tracking: Double,
        builds: List<Build> = emptyList(),
        value: RichTextValue = RichTextValue.Plain("MINIMUM"),
    ) = NodeSpec(
        id = "word",
        frame = FrameSpec(x = 20.0, y = 40.0, w = 560.0, h = 80.0),
        text = TextPayload(value, font = "Inter", size = 48.0, color = "#FFFFFF", tracking = tracking),
        builds = builds,
    )

    private fun deck(slides: List<SlideSpec>) = DeckDocument(
        id = "tracking-move",
        stage = compactStage(600, 160),
        fonts = listOf(DeckFontDeclaration(family = "Inter", src = "Inter-Regular.ttf", weight = 400)),
        slides = slides,
    )

    /** The centre of each letter: runs of columns with at least half coverage of white on black. */
    private fun RenderedFrame.letters(rows: IntRange = 0 until height): List<Double> {
        val columns = DoubleArray(width) { x -> rows.maxOf { y -> pixelRgba(x, y)[0] } / 255.0 }
        val out = ArrayList<Double>()
        var left = 0.0
        for (x in 1 until width) {
            val a = columns[x - 1]
            val b = columns[x]
            if (a < 0.5 && b >= 0.5) left = x - 1 + (0.5 - a) / (b - a)
            if (a >= 0.5 && b < 0.5) out += (left + x - 1 + (a - 0.5) / (a - b)) / 2
        }
        assertEquals(7, out.size, "each letter must stand apart")
        return out
    }

    private fun assertNear(expected: List<Double>, actual: List<Double>, tolerancePx: Double, where: String) {
        for (i in expected.indices) {
            val off = abs(expected[i] - actual[i])
            assertTrue(off <= tolerancePx, "$where: letter $i is %.2f px off".format(off))
        }
    }

    /** All letters are the same share of the way from [first] to [last], and that share is not an end. */
    private fun assertPartWay(first: List<Double>, middle: List<Double>, last: List<Double>, where: String) {
        val share = (middle.last() - first.last()) / (last.last() - first.last())
        assertTrue(share in 0.2..0.8, "$where: the last letter is at share $share of its way")
        assertNear(first.indices.map { first[it] + (last[it] - first[it]) * share }, middle, 1.0, where)
    }

    @Test
    fun aMagicMoveChangesTheTrackingOnTheWay() = runComposeUiTest {
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear)
        val black = Fill.Solid("#000000")
        val doc = deck(
            listOf(
                SlideSpec(id = "a", background = black, nodes = listOf(word(0.0)), transition = move),
                SlideSpec(id = "b", background = black, nodes = listOf(word(12.0))),
            ),
        )
        DocumentStageHarness(doc).use { stage ->
            val first = stage.jumpAndSettle(Storyboard.Index(0, 0)).letters()
            val last = stage.jumpAndSettle(Storyboard.Index(1, 0)).letters()
            assertTrue(last.last() - first.last() > 50, "the fixture must change the spacing")
            val cross = stage.crossFromStateIndex(0)
            assertPartWay(first, stage.seekSegment(cross, 0.5f).letters(), last, "scrubbed to the middle")
            assertNear(last, stage.seekSegment(cross, 0.999f).letters(), 1.25, "the end of the move")

            stage.jumpAndSettle(Storyboard.Index(1, 0))
            val (backwards, _) = stage.advanceAndCaptureAt(AdvanceDirection.Backward, 0.5f) { from, to -> from == cross + 1 && to == cross }
            assertPartWay(first, backwards.letters(), last, "played backwards")
        }
    }

    /** Two underlines on top of each other would leave a long half-bright end. */
    private fun assertOneUnderline(rest: RenderedFrame, middle: RenderedFrame, end: RenderedFrame) {
        // The underline is the row with the most ink.
        val row = (0 until end.height).maxBy { y -> (0 until end.width).count { x -> end.pixelRgba(x, y)[0] > 128 } }
        fun RenderedFrame.bar(): List<Int> = (0 until width).filter { x -> pixelRgba(x, row)[0] > 40 }
        val bar = middle.bar()
        assertEquals(bar.last() - bar.first() + 1, bar.size, "the underline must have no gap")
        val brightest = bar.maxOf { x -> middle.pixelRgba(x, row)[0] }
        val dim = bar.count { x -> middle.pixelRgba(x, row)[0] < brightest * 0.8 }
        assertTrue(dim <= 3, "$dim columns of the underline are dim, so it is drawn twice")
        assertTrue(bar.last() in rest.bar().last() + 20..end.bar().last() - 20, "the underline must grow on the way")
    }

    /** The value is a list of runs, as the editor writes any text with a style of its own. */
    @Test
    fun aRunListChangesTheTrackingOnTheWay() = runComposeUiTest {
        for (run in listOf(TextRun(text = "MINIMUM", color = "#FF0000"), TextRun(text = "MINIMUM", underline = true))) {
            val value = RichTextValue.Runs(listOf(run))
            val black = Fill.Solid("#000000")
            val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear)
            val doc = deck(
                listOf(
                    SlideSpec(id = "a", background = black, nodes = listOf(word(0.0, value = value)), transition = move),
                    SlideSpec(id = "b", background = black, nodes = listOf(word(12.0, value = value))),
                ),
            )
            DocumentStageHarness(doc).use { stage ->
                val rest = stage.jumpAndSettle(Storyboard.Index(0, 0))
                val inked = (0 until rest.height).filter { y -> (0 until rest.width).any { x -> rest.pixelRgba(x, y)[0] > 128 } }
                // The rows without a gap from the top hold the letters. The underline is below a gap.
                val rows = inked.first() until inked.first() + inked.indices.takeWhile { inked[it] == inked.first() + it }.size
                val first = rest.letters(rows)
                val end = stage.jumpAndSettle(Storyboard.Index(1, 0))
                val last = end.letters(rows)
                assertTrue(last.last() - first.last() > 50, "the fixture must change the spacing")
                val cross = stage.crossFromStateIndex(0)
                val middle = stage.seekSegment(cross, 0.5f)
                assertPartWay(first, middle.letters(rows), last, "$run in the middle")
                assertNear(last, stage.seekSegment(cross, 0.999f).letters(rows), 1.25, "$run at the end of the move")
                if (run.underline == true) assertOneUnderline(rest, middle, end)
            }
        }
    }

    @Test
    fun aChangeBuildChangesTheTrackingOnTheWay() = runComposeUiTest {
        val change = Build.Change(
            beat = 1,
            durationMs = 1000,
            curve = Curve.Linear,
            set = buildJsonObject { putJsonObject("text") { put("tracking", 12.0) } },
        )
        val doc = deck(
            listOf(
                SlideSpec(
                    id = "a",
                    background = Fill.Solid("#000000"),
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(word(0.0, listOf(change))),
                ),
            ),
        )
        DocumentStageHarness(doc).use { stage ->
            val first = stage.jumpAndSettle(Storyboard.Index(0, 0)).letters()
            val last = stage.jumpAndSettle(Storyboard.Index(0, 1)).letters()
            assertTrue(last.last() - first.last() > 50, "the fixture must change the spacing")
            val step = stage.valueStateIndex(0, 0)
            assertPartWay(first, stage.seekSegment(step, 0.5f).letters(), last, "scrubbed to the middle")
            assertNear(last, stage.seekSegment(step, 0.999f).letters(), 1.25, "the end of the build")
        }
    }
}
