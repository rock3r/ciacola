package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * A text box without a width stays on one line inside a row or column, at rest and during a Magic
 * Move, and a change build that moves a text area's text, or turns the area into a box, moves the
 * text while the build plays.
 */
class TextBoxFlowAndChangeBuildTest {

    private fun RenderedFrame.inkRows(): IntRange? {
        var first = -1
        var last = -1
        for (y in 0 until height) {
            if ((0 until width).any { x -> pixelRgba(x, y)[0] > 128 }) {
                if (first < 0) first = y
                last = y
            }
        }
        return if (first < 0) null else first..last
    }

    private fun text(value: String, layout: String? = null, verticalAlign: String? = null) =
        TextPayload(RichTextValue.Plain(value), size = TEXT_SIZE, color = "#FFFFFF", layout = layout, verticalAlign = verticalAlign)

    /** A narrow row or column holding one text node with no width. */
    private fun flow(id: String, isRow: Boolean, layout: String?, x: Double = 0.0): NodeSpec {
        val payload = ContainerPayload(children = listOf(NodeSpec(id = "t", text = text(LONG, layout = layout))))
        return NodeSpec(
            id = id,
            frame = FrameSpec(x = x, y = 0.0, w = 160.0, h = FRAME_H),
            row = if (isRow) payload else null,
            column = if (isRow) null else payload,
        )
    }

    private fun slide(id: String, nodes: List<NodeSpec>, magicMove: Boolean = false, beats: Int = 1) = SlideSpec(
        id = id,
        background = Fill.Solid("#000000"),
        beats = List(beats) { BeatSpec() },
        nodes = nodes,
        transition = if (magicMove) TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear) else null,
    )

    private fun doc(vararg slides: SlideSpec) = DeckDocument(id = "text-box-flow", stage = compactStage(STAGE_W, STAGE_H), slides = slides.toList())

    private fun renderStill(node: NodeSpec): IntRange = DocumentStageHarness(doc(slide("a", listOf(node)))).use { it.settle(4) }.inkRows()!!

    private fun magicMoveAt(progress: Float, from: NodeSpec, to: NodeSpec): IntRange =
        DocumentStageHarness(doc(slide("a", listOf(from), magicMove = true), slide("b", listOf(to)))).use { h ->
            h.settle(4)
            h.seekSegment(h.crossFromStateIndex(0), progress)
        }.inkRows()!!

    private fun assertOneLine(rows: IntRange, what: String) = assertTrue(rows.last - rows.first < TEXT_SIZE * 1.5, "$what stays on one line, was $rows")

    private fun assertWraps(rows: IntRange, what: String) = assertTrue(rows.last - rows.first > TEXT_SIZE * 1.5, "$what wraps, was $rows")

    @Test
    fun `a text box without a width stays on one line inside a narrow row or column`() {
        for (isRow in listOf(true, false)) {
            val kind = if (isRow) "row" else "column"
            assertWraps(renderStill(flow("g", isRow, layout = null)), "a text area in a $kind")
            assertOneLine(renderStill(flow("g", isRow, layout = TextLayouts.BOX)), "a text box in a $kind")
        }
    }

    @Test
    fun `a text box without a width stays on one line inside a row or column during a magic move`() {
        for (isRow in listOf(true, false)) {
            val kind = if (isRow) "row" else "column"
            // The same container on both slides travels; different containers draw as static overlays.
            assertOneLine(
                magicMoveAt(0.5f, flow("g", isRow, TextLayouts.BOX), flow("g", isRow, TextLayouts.BOX, x = 80.0)),
                "a text box in a moving $kind",
            )
            assertOneLine(
                magicMoveAt(0.02f, flow("g1", isRow, TextLayouts.BOX), flow("g2", isRow, TextLayouts.BOX, x = 80.0)),
                "a text box in a $kind that leaves",
            )
        }
    }

    /** A bottom aligned text area that a change build on beat 1 changes with [set]. */
    private fun changedArea(set: JsonObject) = NodeSpec(
        id = "t",
        frame = FrameSpec(x = 0.0, y = 0.0, w = 300.0, h = FRAME_H),
        text = text("Ow", verticalAlign = TextVerticalAligns.BOTTOM),
        builds = listOf(Build.Change(beat = 1, durationMs = 400, curve = Curve.Linear, set = set)),
    )

    private fun duringChange(set: JsonObject, fraction: Float): IntRange =
        DocumentStageHarness(doc(slide("a", listOf(changedArea(set)), beats = 2))).use { h ->
            h.settle(4)
            h.seekSegment(h.valueStateIndex(0, 0), fraction)
        }.inkRows()!!

    @Test
    fun `a change build that moves a text area's text moves it while it plays`() {
        val toTop = buildJsonObject { putJsonObject("text") { put("verticalAlign", TextVerticalAligns.TOP) } }
        val toBox = buildJsonObject { putJsonObject("text") { put("layout", TextLayouts.BOX) } }
        for ((what, set) in listOf("a change to the top" to toTop, "a change to a text box" to toBox)) {
            val before = duringChange(set, 0f)
            val late = duringChange(set, 0.99f)
            assertTrue(before.last >= FRAME_H.toInt() - 40, "$what: the text starts at the bottom, was $before")
            assertTrue(late.first < 20, "$what: the text is at the top before the step settles, was $late")
        }
    }

    /** The top row of the text at the start, along the way at [fractions], and at rest after the change. */
    private fun inkTops(from: String, to: String, fractions: FloatArray): List<Int> {
        val set = buildJsonObject { putJsonObject("text") { put("verticalAlign", to) } }
        val area = changedArea(set).let { it.copy(text = it.text!!.copy(verticalAlign = from)) }
        return DocumentStageHarness(doc(slide("a", listOf(area), beats = 2))).use { h ->
            val before = h.settle(4)
            val moving = fractions.map { h.seekSegment(h.valueStateIndex(0, 0), it) }
            (listOf(before) + moving + h.jumpAndSettle(Storyboard.Index(0, 1), 6)).map { it.inkRows()!!.first }
        }
    }

    @Test
    fun `a change of the vertical alignment moves the text evenly`() {
        val fractions = floatArrayOf(0.01f, 0.25f, 0.45f, 0.55f, 0.75f, 0.99f)
        val changes = listOf(
            TextVerticalAligns.TOP to TextVerticalAligns.BOTTOM,
            TextVerticalAligns.BOTTOM to TextVerticalAligns.TOP,
            TextVerticalAligns.TOP to TextVerticalAligns.MIDDLE,
        )
        for ((from, to) in changes) {
            val tops = inkTops(from, to, fractions)
            val way = tops.last() - tops.first()
            assertTrue(abs(way) > 50, "$from to $to moves the text, but only by $way px")
            fractions.forEachIndexed { i, t ->
                val expected = tops.first() + way * t
                assertTrue(abs(tops[i + 1] - expected) <= 4f, "$from to $to at $t: expected about $expected but was ${tops[i + 1]}")
            }
        }
    }

    private companion object {
        const val STAGE_W = 480
        const val STAGE_H = 240
        const val FRAME_H = 200.0
        const val TEXT_SIZE = 48.0
        const val LONG = "Ow Ow Ow Ow Ow Ow Ow"
    }
}
