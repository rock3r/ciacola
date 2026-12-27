package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Offset
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.text.v2.MagicTextV2TestSupport
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * An element between whole pixels does not jump as it starts or stops moving, and a slow move does not go in
 * steps of a whole stage pixel. The stage is drawn at 0.67.
 */
class MoveStartAndEndJumpTest {

    @BeforeTest
    fun loadSkia() = MagicTextV2TestSupport.ensureComposeRegistered()

    private val shape = NodeSpec(
        id = "n",
        frame = FrameSpec(START_X, START_Y, 200.0, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
    )

    /** Equal letters with a gap between them, so that [center] can measure each one. */
    private val text = NodeSpec(
        id = "n",
        frame = FrameSpec(START_X, START_Y, 200.0, 40.0),
        text = TextPayload(RichTextValue.Plain(LETTERS), size = 20.0, color = "#FFFFFF"),
    )

    private val moved = """{"frame":{"x":$END_X,"y":$END_Y}}"""

    /** The drawn place, and the number of separate [parts] that it was measured from. */
    private data class Center(val x: Double, val y: Double, val parts: Int)

    /**
     * The centre of the white pixels. Horizontally it is the mean of the centres of the parts that have a black
     * column between them: a shape is one part, and each letter of [text] is one.
     *
     * The centre of mass of a whole line of text does not follow the line. Skia moves each letter to a quarter
     * pixel, and a letter gets lighter or darker with that. A light left end and a dark right end pull the centre
     * of a line of 120 pixels by up to half a pixel, although every letter is in its place.
     */
    private fun RenderedFrame.center(): Center {
        var sum = 0.0
        var sumY = 0.0
        val parts = mutableListOf<Double>()
        var partSum = 0.0
        var partSumX = 0.0
        for (x in 0..width) {
            var column = 0.0
            if (x < width) {
                for (y in 0 until height) {
                    val light = pixelRgba(x, y)[0]
                    column += light
                    sumY += light * y.toDouble()
                }
            }
            if (column > 0.0) {
                partSum += column
                partSumX += column * x
            } else if (partSum > 0.0) {
                parts += partSumX / partSum
                sum += partSum
                partSum = 0.0
                partSumX = 0.0
            }
        }
        assertTrue(sum > 0.0, "the element is drawn")
        return Center(parts.average(), sumY / sum, parts.size)
    }

    /** Skia puts the baseline of upright text on a whole pixel of the screen, so only a shape is checked vertically. */
    private fun isNear(expected: Center, actual: Center, node: NodeSpec): Boolean =
        actual.parts == expected.parts &&
            abs(actual.x - expected.x) < TOLERANCE &&
            (node.text != null || abs(actual.y - expected.y) < TOLERANCE)

    private fun assertNear(expected: Center, actual: Center, node: NodeSpec, what: String) =
        assertTrue(isNear(expected, actual, node), "$what, ${node.kindName()}: actual $actual, expected $expected")

    private fun NodeSpec.kindName() = if (text != null) "text" else "shape"

    private fun slide(id: String, vararg nodes: NodeSpec, beats: Int = 1, transition: TransitionSpec? = null) = SlideSpec(
        id = id,
        background = Fill.Solid("#000000"),
        transition = transition,
        beats = List(beats) { BeatSpec() },
        nodes = nodes.toList(),
    )

    private fun <T> onStage(vararg slides: SlideSpec, block: (DocumentStageHarness) -> T): T {
        val document = DeckDocument(id = "slow", stage = compactStage(480, 270), slides = slides.toList())
        return DocumentStageHarness(document, stageScale = 0.67f).use(block)
    }

    private fun onStep(node: NodeSpec, build: Build, block: (DocumentStageHarness) -> Unit) =
        onStage(slide("a", node.copy(builds = listOf(build)), beats = 2), block = block)

    private fun DocumentStageHarness.assertStraightStep(node: NodeSpec, what: String) =
        assertStraight(valueStateIndex(0, 0), Storyboard.Index(0, 1), node, what)

    /** The element is on the line between its places at rest, from just after the start to just before the end. */
    private fun DocumentStageHarness.assertStraight(segment: Int, end: Storyboard.Index, node: NodeSpec, what: String) {
        val from = settle(6).center()
        val moving = (listOf(EDGE, 0.01f) + MIDDLE + listOf(0.99f, 1f - EDGE)).associateWith { seekSegment(segment, it).center() }
        val to = jumpAndSettle(end).center()
        assertTrue(to.x - from.x > 20, "the element moves (${from.x} to ${to.x})")
        val samples = moving.map { (t, center) ->
            Triple(t, Center(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t, from.parts), center)
        }
        val report = samples.joinToString("\n") { (t, expected, actual) ->
            val mark = if (isNear(expected, actual, node)) "ok " else "BAD"
            "$mark at $t: expected $expected, actual $actual"
        }
        assertTrue(
            samples.all { (_, expected, actual) -> isNear(expected, actual, node) },
            "$what, ${node.kindName()}, from $from to $to:\n$report",
        )
    }

    private fun change(path: String? = null) = Build.Change(
        beat = 1,
        set = Json.parseToJsonElement(moved).jsonObject,
        path = path,
        durationMs = DURATION_MS,
        curve = Curve.Linear,
    )

    @Test
    fun `a motion path starts and ends where the element rests`() {
        for (node in listOf(shape, text)) {
            onStep(node, change(path = "M 0 0 L 40.2 30.2")) { h -> h.assertStraightStep(node, "motion path") }
        }
    }

    @Test
    fun `a change of the frame moves in a straight line between the places where the element rests`() {
        for (node in listOf(shape, text)) {
            onStep(node, change()) { h -> h.assertStraightStep(node, "change") }
        }
    }

    @Test
    fun `an element rests on the same pixels as one that was placed there from the start`() {
        for (node in listOf(shape, text)) {
            val end = node.copy(frame = FrameSpec(END_X, END_Y, 200.0, 40.0))
            val placedAtStart = onStage(slide("a", node)) { it.settle(6) }
            val placedAtEnd = onStage(slide("a", end)) { it.settle(6) }
            onStep(node, change()) { h ->
                assertFramesEqual(placedAtStart, h.settle(6), "before the change", tolerance = 0)
                assertFramesEqual(placedAtEnd, h.jumpAndSettle(Storyboard.Index(0, 1)), "after the change", tolerance = 0)
            }
        }
    }

    @Test
    fun `a child of a travelling container moves in a straight line`() {
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = DURATION_MS, curve = Curve.Linear)
        fun box(x: Double, y: Double, padding: Double, child: NodeSpec) =
            NodeSpec(id = "box", frame = FrameSpec(x, y, 440.0, 200.0), stack = ContainerPayload(listOf(child), padding = PaddingSpec(padding)))
        for (node in listOf(shape, text)) {
            val moved = node.copy(frame = FrameSpec(END_X, END_Y, 200.0, 40.0))
            onStage(slide("a", box(10.0, 20.0, 10.0, node), transition = move), slide("b", box(20.0, 25.0, 23.0, moved))) { h ->
                h.assertStraight(h.crossFromStateIndex(0), Storyboard.Index(1, 0), node, "child of a travelling container")
            }
        }
    }

    @Test
    fun `a child of a column ignores a change of its position`() {
        val child = shape.copy(builds = listOf(change()))
        val column = NodeSpec(id = "box", frame = FrameSpec(10.0, 20.0, 440.0, 200.0), column = ContainerPayload(listOf(child)))
        onStage(slide("a", column, beats = 2)) { h ->
            val rest = h.settle(6).center()
            for (t in MIDDLE) assertNear(rest, h.seekSegment(h.valueStateIndex(0, 0), t).center(), shape, "column at $t")
        }
    }

    @Test
    fun `the part of a pixel is 0 at rest follows an overshoot and leaves out an axis that changes size`() {
        fun at(x: Double, w: Double = 200.0) = shape.copy(frame = FrameSpec(x, START_Y, w, 40.0))
        val from = at(START_X)
        val to = at(END_X)
        assertEquals(Offset.Zero, changePlaceFraction(from, to, from, 0f))
        assertEquals(Offset.Zero, changePlaceFraction(from, to, to, 1f))
        // At 1.1 the stack puts the element at round(144.62), and the line is at 100 + 41 * 1.1 = 145.1.
        assertEquals(0.1f, changePlaceFraction(from, to, at(144.62), 1.1f).x, 0.001f)
        assertEquals(0f, changePlaceFraction(from, at(END_X, w = 150.0), at(110.45, w = 187.5), 0.25f).x)
    }

    @Test
    fun `an enter an exit and an emphasis meet the element at rest`() {
        val distance = mapOf("distance" to JsonPrimitive(40))
        for (node in listOf(shape, text)) {
            onStep(node, Build.Enter(beat = 1, effect = "moveIn", args = distance, durationMs = DURATION_MS, curve = Curve.Linear)) { h ->
                val last = h.seekSegment(h.valueStateIndex(0, 0), 1f - EDGE).center()
                assertNear(h.jumpAndSettle(Storyboard.Index(0, 1)).center(), last, node, "enter ends")
            }
            onStep(node, Build.Exit(beat = 1, effect = "moveIn", args = distance, durationMs = DURATION_MS, curve = Curve.Linear)) { h ->
                assertNear(h.settle(6).center(), h.seekSegment(h.valueStateIndex(0, 0), EDGE).center(), node, "exit starts")
            }
            onStep(node, Build.Emphasis(beat = 1, effect = "shake", durationMs = DURATION_MS)) { h ->
                assertNear(h.settle(6).center(), h.seekSegment(h.valueStateIndex(0, 0), EDGE).center(), node, "emphasis starts")
                val last = h.seekSegment(h.valueStateIndex(0, 0), 1f - EDGE).center()
                assertNear(h.jumpAndSettle(Storyboard.Index(0, 1)).center(), last, node, "emphasis ends")
            }
        }
    }

    @Test
    fun `a Magic Move starts and ends where the slides draw the element`() {
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = DURATION_MS, curve = Curve.Linear)
        for (node in listOf(shape, text)) {
            val target = node.copy(frame = FrameSpec(END_X, END_Y, 200.0, 40.0))
            onStage(slide("a", node, transition = move), slide("b", target)) { h ->
                assertNear(h.settle(6).center(), h.seekSegment(h.crossFromStateIndex(0), EDGE).center(), node, "Magic Move starts")
                val last = h.seekSegment(h.crossFromStateIndex(0), 1f - EDGE).center()
                assertNear(h.jumpAndSettle(Storyboard.Index(1, 0)).center(), last, node, "Magic Move ends")
            }
        }
    }

    private companion object {
        // Drawn at x = 100 and 141, y = 60 and 91: rounding takes 0.4 off the start and adds 0.4 to the end.
        const val START_X = 100.4
        const val START_Y = 60.4
        const val END_X = 140.6
        const val END_Y = 90.6
        const val DURATION_MS = 4000

        /** Two milliseconds of the move, in which an element travels 0.02 stage units. */
        const val EDGE = 0.0005f

        /** At 0.475 and 0.525 a place on whole stage pixels is 0.3 pixels to the left and to the right of the line. */
        val MIDDLE = listOf(0.25f, 0.475f, 0.525f, 0.6f, 0.75f)

        const val LETTERS = "I I I I I I I I I I I I"

        /**
         * Skia puts letters on quarter pixels, which moves the mean of [LETTERS] by less than 0.1. The jump that
         * this guards against is 0.8 * 0.67 = 0.54 pixels, and the steps are at least 0.3 at 0.475 and 0.525.
         */
        const val TOLERANCE = 0.25
    }
}
