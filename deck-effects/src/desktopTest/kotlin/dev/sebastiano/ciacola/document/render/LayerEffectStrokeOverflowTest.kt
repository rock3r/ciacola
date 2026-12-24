package dev.sebastiano.ciacola.document.render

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
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

/**
 * A stroke that reaches past its shape's frame draws the same while a layer build plays as it does
 * at rest. A translucent graphics layer draws offscreen at the size of the node frame, so before the
 * layers grew by the node's overflow, the outer half of the stroke and its round corners were cut.
 */
class LayerEffectStrokeOverflowTest {

    /** A dashed, round-capped 4 px outline with 10 px corners, on the frame x 64..936, y 78..122. */
    private val outline = NodeSpec(
        id = "outline",
        frame = FrameSpec(64.0, 78.0, 872.0, 44.0),
        shape = ShapePayload(
            geometry = ShapeGeometry.Rect,
            stroke = StrokeSpec(color = "#FFCC00", width = 4.0, dash = listOf(12.0, 8.0), cap = "round"),
            cornerRadius = 10.0,
        ),
    )

    /** A horizontal 4 px line with open heads at both ends, on the frame x 200..800, y 60..64. */
    private val arrow = NodeSpec(
        id = "arrow",
        frame = FrameSpec(200.0, 60.0, 600.0, 4.0),
        shape = ShapePayload(
            geometry = ShapeGeometry.Line,
            stroke = StrokeSpec(color = "#FFCC00", width = 4.0),
            heads = LineHeads(HeadStyle.Open, HeadStyle.Open),
        ),
    )

    private val fadeMoveExit = Build.Exit(
        beat = 1,
        effect = "fadeMove",
        direction = "right",
        args = mapOf("distance" to JsonPrimitive(120)),
        durationMs = 320,
        curve = Curve.Preset("keynote.fadeMoveExit"),
    )

    private fun buildDoc(node: NodeSpec, build: Build) = DeckDocument(
        id = "stroke-overflow-build",
        stage = compactStage(1000, 200),
        slides = listOf(
            SlideSpec(
                id = "a",
                background = Fill.Solid("#000000"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(node.copy(builds = listOf(build))),
            ),
        ),
    )

    /** Ink box of the bright pixels: `[left, top, right, bottom]`, inclusive, or `null` when blank. */
    private fun RenderedFrame.inkBox(threshold: Int = 24): IntArray? {
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = -1
        var bottom = -1
        for (y in 0 until height) for (x in 0 until width) {
            val p = pixelRgba(x, y)
            if (maxOf(p[0], p[1]) > threshold) {
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
            }
        }
        return if (right < 0) null else intArrayOf(left, top, right, bottom)
    }

    /** Sum of the red channel over rows [rows] and all columns. */
    private fun RenderedFrame.rowInk(rows: IntRange): Long {
        var sum = 0L
        for (y in rows) for (x in 0 until width) sum += pixelRgba(x, y)[0]
        return sum
    }

    private fun capture(doc: DeckDocument, fractions: List<Float>, tag: String): List<RenderedFrame> =
        DocumentStageHarness(doc).use { h ->
            h.settle(4)
            val rest = h.renderCurrent()
            val from = h.valueStateIndex(0, 0)
            listOf(rest) + fractions.map { f ->
                h.seekSegment(from, f).also { frame ->
                    System.getenv("CIACOLA_STROKE_OVERFLOW_OUT")?.let { writePng(frame, File(it, "$tag-${(f * 1000).toInt()}.png")) }
                }
            }
        }

    @Test
    fun `a dashed outline keeps its outer stroke and round corners through a fadeMove exit`() {
        // 80 ms and 160 ms into the 320 ms exit.
        val frames = capture(buildDoc(outline, fadeMoveExit), listOf(0.25f, 0.5f), "outline-fade-move")
        val rest = checkNotNull(frames[0].inkBox()) { "the outline draws at rest" }
        // At rest the 4 px stroke is centred on the frame: it reaches 2 px past each edge.
        assertEquals(listOf(62, 76, 937, 123), rest.toList(), "outline ink box at rest")
        // Rows 76..77 hold only the outer half of the top stroke, rows 78..79 only its inner half.
        val restRatio = frames[0].rowInk(76..77).toDouble() / frames[0].rowInk(78..79)
        for ((i, frame) in frames.drop(1).withIndex()) {
            val label = "fadeMove exit at ${listOf(80, 160)[i]} ms"
            val box = checkNotNull(frame.inkBox()) { "$label: the outline still draws" }
            assertEquals(rest[1], box[1], "$label: the outer half of the top stroke draws")
            assertEquals(rest[3], box[3], "$label: the outer half of the bottom stroke draws")
            val shift = box[0] - rest[0]
            assertTrue(shift >= 0, "$label: the outline moves right ($shift px)")
            assertEquals(rest[2] - rest[0], box[2] - box[0], "$label: the side strokes keep their outer halves")
            val ratio = frame.rowInk(76..77).toDouble() / frame.rowInk(78..79)
            assertTrue(
                ratio > restRatio * 0.8 && ratio < restRatio * 1.25,
                "$label: outer to inner stroke ink ratio $ratio stays near the rest ratio $restRatio",
            )
        }
    }

    @Test
    fun `a dashed outline keeps its outer stroke through a dissolve enter`() {
        val frames = capture(buildDoc(outline, Build.Enter(beat = 1, effect = "dissolve", durationMs = 400, curve = Curve.Linear)), listOf(0.5f), "outline-enter")
        val box = checkNotNull(frames[1].inkBox()) { "the outline draws mid-enter" }
        assertEquals(listOf(62, 76, 937, 123), box.toList(), "outline ink box mid-enter")
    }

    @Test
    fun `line heads that reach past a thin frame draw through a dissolve exit`() {
        val frames = capture(buildDoc(arrow, Build.Exit(beat = 1, effect = "dissolve", durationMs = 400, curve = Curve.Linear)), listOf(0.5f), "arrow-exit")
        val rest = checkNotNull(frames[0].inkBox()) { "the arrow draws at rest" }
        assertTrue(rest[1] < 58 && rest[3] > 65, "the heads reach past the 4 px frame at rest (${rest.toList()})")
        val box = checkNotNull(frames[1].inkBox()) { "the arrow draws mid-exit" }
        assertEquals(rest.toList(), box.toList(), "arrow ink box mid-exit")
    }

    @Test
    fun `line heads that reach past a thin frame draw through a wipe and an iris`() {
        val rest = checkNotNull(
            capture(buildDoc(arrow, Build.Exit(beat = 1, effect = "wipe", durationMs = 400, curve = Curve.Linear)), emptyList(), "arrow-rest")[0].inkBox(),
        ) { "the arrow draws at rest" }

        // Halfway through a left-to-right wipe, the left head shows and the right one does not yet.
        val wipe = Build.Enter(beat = 1, effect = "wipe", direction = "leftToRight", durationMs = 400, curve = Curve.Linear)
        val wiped = checkNotNull(capture(buildDoc(arrow, wipe), listOf(0.5f), "arrow-wipe")[1].inkBox()) { "the arrow draws mid-wipe" }
        assertEquals(rest.take(2), wiped.take(2), "left and top of the arrow mid-wipe")
        assertEquals(rest[3], wiped[3], "bottom of the arrow mid-wipe")
        assertTrue(wiped[2] in 480..520, "the wipe is halfway along the arrow (${wiped.toList()})")

        // The hole opens in the middle, so both heads still show early in the exit.
        val iris = Build.Exit(beat = 1, effect = "iris", durationMs = 400, curve = Curve.Linear)
        val frame = capture(buildDoc(arrow, iris), listOf(0.1f), "arrow-iris")[1]
        val irised = checkNotNull(frame.inkBox()) { "the arrow draws early in the iris exit" }
        assertEquals(rest.toList(), irised.toList(), "both heads early in the iris")
        assertTrue(frame.pixelRgba(500, 62)[0] < 24, "the iris hides the middle of the arrow")
    }

    @Test
    fun `a dashed outline that a magic move fades out keeps its outer stroke`() {
        val doc = DeckDocument(
            id = "stroke-overflow-magic-move",
            stage = compactStage(1000, 200),
            slides = listOf(
                SlideSpec(
                    id = "a",
                    background = Fill.Solid("#000000"),
                    nodes = listOf(outline),
                    transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400, curve = Curve.Linear),
                ),
                SlideSpec(id = "b", background = Fill.Solid("#000000")),
            ),
        )
        DocumentStageHarness(doc).use { h ->
            h.settle(4)
            val frame = h.seekSegment(h.crossFromStateIndex(0), 0.25f)
            val box = checkNotNull(frame.inkBox()) { "the outline draws mid-fade" }
            assertEquals(listOf(62, 76, 937, 123), box.toList(), "outline ink box mid magic move")
        }
    }
}
