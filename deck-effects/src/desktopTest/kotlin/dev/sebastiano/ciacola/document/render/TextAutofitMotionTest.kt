package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** "Shrink text to fit" also holds while the text animates, not only while it rests. */
class TextAutofitMotionTest {

    private val words = "A scene begins with one deterministic state and ends with another."
    private val long = TextPayload(value = RichTextValue.Plain(words), size = 60.0, color = "#FFFFFF", autofit = true)

    private fun area(height: Double, text: TextPayload = long, builds: List<Build> = emptyList()) =
        NodeSpec(id = "t", frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = height), text = text, builds = builds)

    private fun card(child: NodeSpec) =
        NodeSpec(id = "card", frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 400.0), stack = ContainerPayload(children = listOf(child)))

    private fun slide(id: String, node: NodeSpec, steps: Int = 1, transition: TransitionSpec? = null) =
        SlideSpec(id = id, background = Fill.Solid("#000000"), beats = List(steps) { BeatSpec() }, nodes = listOf(node), transition = transition)

    private fun <T> onStage(vararg slides: SlideSpec, block: (DocumentStageHarness) -> T): T =
        DocumentStageHarness(DeckDocument(id = "autofit-motion", stage = compactStage(480, 400), slides = slides.toList())).use(block)

    /** The first and last row with a pixel brighter than half in [channel] (0 is red, 1 is green). */
    private fun RenderedFrame.inkRows(channel: Int = 0): IntRange? {
        val rows = (0 until height).filter { y -> (0 until width).any { x -> pixelRgba(x, y)[channel] > 128 } }
        return if (rows.isEmpty()) null else rows.first()..rows.last()
    }

    private fun assertRows(expected: IntRange?, actual: IntRange?, tolerance: Int, message: String) {
        assertNotNull(expected, "$message: no ink at rest")
        assertNotNull(actual, "$message: no ink")
        assertTrue(
            abs(expected.first - actual.first) <= tolerance && abs(expected.last - actual.last) <= tolerance,
            "$message: expected rows $expected, was $actual",
        )
    }

    @Test
    fun `text that builds in or out by pieces has the size it rests at`() {
        for (by in listOf(DeliveryBy.Paragraph, DeliveryBy.Word, DeliveryBy.Character)) {
            val enter = Build.Enter(beat = 1, effect = "dissolve", by = by, durationMs = 400, curve = Curve.Linear)
            onStage(slide("a", area(120.0, builds = listOf(enter)), steps = 2)) { h ->
                val rest = h.jumpAndSettle(Storyboard.Index(0, 1)).inkRows()
                assertRows(rest, h.seekSegment(h.valueStateIndex(0, 0), 0.9f).inkRows(), tolerance = 2, "enter by $by")
            }
            val exit = Build.Exit(beat = 1, effect = "dissolve", by = by, durationMs = 400, curve = Curve.Linear)
            onStage(slide("a", area(120.0, builds = listOf(exit)), steps = 2)) { h ->
                val rest = h.jumpAndSettle(Storyboard.Index(0, 0)).inkRows()
                assertRows(rest, h.seekSegment(h.valueStateIndex(0, 0), 0.1f).inkRows(), tolerance = 2, "exit by $by")
            }
        }
    }

    @Test
    fun `a paragraph keeps its own time when the fitted text wraps differently`() {
        val text = long.copy(
            value = RichTextValue.Runs(listOf(TextRun("$words\n", color = "#00FF00"), TextRun("Then it stops.", color = "#FF0000"))),
            color = null,
        )
        val enter = Build.Enter(
            beat = 1,
            effect = "dissolve",
            by = DeliveryBy.Paragraph,
            durationMs = 200,
            curve = Curve.Linear,
            stagger = Stagger(ms = 400),
        )
        onStage(slide("a", area(160.0, text, listOf(enter)), steps = 2)) { h ->
            val rest = h.jumpAndSettle(Storyboard.Index(0, 1))
            // 600 ms in all: at 300 ms the first paragraph is in and the second has not started.
            val halfway = h.seekSegment(h.valueStateIndex(0, 0), 0.5f)
            assertRows(rest.inkRows(channel = 1), halfway.inkRows(channel = 1), tolerance = 1, "the first paragraph")
            assertEquals(null, halfway.inkRows(channel = 0), "the second paragraph has not started")
            val late = h.seekSegment(h.valueStateIndex(0, 0), 0.97f)
            assertRows(rest.inkRows(channel = 0), late.inkRows(channel = 0), tolerance = 2, "the second paragraph")
        }
    }

    /** Text that changes over beat 1 has its resting size before and after near the ends of the change. */
    private fun assertChangeFits(set: JsonObject, message: String) {
        val change = Build.Change(beat = 1, durationMs = 400, curve = Curve.Linear, set = set)
        onStage(slide("a", area(120.0, builds = listOf(change)), steps = 2)) { h ->
            val before = h.jumpAndSettle(Storyboard.Index(0, 0)).inkRows()
            val after = h.jumpAndSettle(Storyboard.Index(0, 1)).inkRows()
            assertRows(before, h.seekSegment(h.valueStateIndex(0, 0), 0.02f).inkRows(), tolerance = 12, "$message, start")
            assertRows(after, h.seekSegment(h.valueStateIndex(0, 0), 0.98f).inkRows(), tolerance = 12, "$message, end")
        }
    }

    @Test
    fun `a text morph from a change fits each side to its own frame`() {
        assertChangeFits(
            buildJsonObject { putJsonObject("text") { put("value", "$words And then again.") } },
            "new words in the same frame",
        )
        assertChangeFits(
            buildJsonObject {
                putJsonObject("text") { put("color", "#FFFF00") }
                putJsonObject("frame") { put("h", 380.0) }
            },
            "a new colour in a taller frame",
        )
    }

    /** Text that a Magic Move carries from [from] to [to] has its resting size near both ends of the move. */
    private fun assertMoveFits(from: NodeSpec, to: NodeSpec, message: String) {
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear)
        onStage(slide("a", from, transition = move), slide("b", to)) { h ->
            val before = h.jumpAndSettle(Storyboard.Index(0, 0)).inkRows()
            val after = h.jumpAndSettle(Storyboard.Index(1, 0)).inkRows()
            assertRows(before, h.seekSegment(h.crossFromStateIndex(0), 0.02f).inkRows(), tolerance = 12, "$message, start")
            assertRows(after, h.seekSegment(h.crossFromStateIndex(0), 0.98f).inkRows(), tolerance = 12, "$message, end")
        }
    }

    private val yellow = long.copy(color = "#FFFF00")

    @Test
    fun `a text morph in a magic move fits each side to its own frame`() =
        assertMoveFits(area(120.0), area(380.0, yellow), "both sides shrink")

    @Test
    fun `a magic move between two heights of the same text starts at the size of the first slide`() =
        assertMoveFits(area(120.0), area(380.0), "same text")

    @Test
    fun `a magic move from a text that shrinks to one that does not starts at the fitted size`() =
        assertMoveFits(area(120.0), area(380.0, long.copy(autofit = null, size = 40.0)), "only the first side shrinks")

    @Test
    fun `a text inside a moving container fits each side to its own frame`() {
        assertMoveFits(card(area(120.0)), card(area(380.0, yellow)), "both sides shrink")
        assertMoveFits(card(area(120.0)), card(area(380.0, long.copy(autofit = null, size = 40.0))), "only the first side shrinks")
    }
}
