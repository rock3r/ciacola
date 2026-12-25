package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** An element that a step moves travels there, also from or to a place that its alignment gives. It does not jump. */
class AlignedPlaceBlendTest {

    private val size = FrameSpec(w = 100.0, h = 100.0)

    private fun square(frame: FrameSpec, align: String?, change: String, path: String? = null) = NodeSpec(
        id = "s",
        frame = frame,
        align = align,
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FFFFFF")),
        builds = listOf(
            Build.Change(beat = 1, set = Json.parseToJsonElement(change).jsonObject, durationMs = 1000, curve = Curve.Linear, path = path),
        ),
    )

    /** Where the square is, at each of [fractions] of the step. */
    private fun places(node: NodeSpec, vararg fractions: Float): List<Pair<Int, Int>> {
        val doc = DeckDocument(
            id = "aligned-place",
            stage = compactStage(400, 240),
            slides = listOf(
                SlideSpec(id = "a", background = Fill.Solid("#000000"), beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node)),
            ),
        )
        return DocumentStageHarness(doc).use { h ->
            h.settle(4)
            fractions.map { t -> h.seekSegment(h.valueStateIndex(0, 0), t).topLeft() }
        }
    }

    private fun RenderedFrame.topLeft(): Pair<Int, Int> {
        for (y in 0 until height) for (x in 0 until width) if (pixelRgba(x, y)[0] > 128) return x to y
        error("The square does not show.")
    }

    private fun assertPlaces(expected: List<Pair<Int, Int>>, actual: List<Pair<Int, Int>>) = assertTrue(
        expected.zip(actual).all { (e, a) -> abs(e.first - a.first) <= 1 && abs(e.second - a.second) <= 1 },
        "expected $expected, but the square is at $actual",
    )

    @Test
    fun `an aligned element moves to a position`() {
        val node = square(size, align = "center", change = """{"frame":{"x":0,"y":0}}""")
        assertPlaces(listOf(120 to 56, 75 to 35, 30 to 14), places(node, 0.2f, 0.5f, 0.8f))
    }

    @Test
    fun `an element moves from one alignment to another`() {
        val node = square(size, align = "topStart", change = """{"align":"bottomEnd"}""")
        assertPlaces(listOf(60 to 28, 150 to 70, 240 to 112), places(node, 0.2f, 0.5f, 0.8f))
    }

    @Test
    fun `a position with one axis counts the other as zero`() {
        val node = square(size.copy(x = 100.0), align = null, change = """{"frame":{"y":100}}""")
        assertPlaces(listOf(100 to 20, 100 to 50, 100 to 80), places(node, 0.2f, 0.5f, 0.8f))
    }

    @Test
    fun `an aligned element follows a path from where it is`() {
        val node = square(size, align = "center", change = """{"frame":{"x":250,"y":70}}""", path = "M 0 0 L 100 0")
        assertPlaces(listOf(170 to 70, 200 to 70, 230 to 70), places(node, 0.2f, 0.5f, 0.8f))
    }

    @Test
    fun `an element with a position still moves in a straight line`() {
        val node = square(size.copy(x = 200.0, y = 100.0), align = "center", change = """{"frame":{"x":0,"y":0}}""")
        assertPlaces(listOf(160 to 80, 100 to 50, 40 to 20), places(node, 0.2f, 0.5f, 0.8f))
    }

    @Test
    fun `a copy of a move along a path stays where the move ends`() {
        val node = square(size.copy(x = 20.0, y = 40.0), align = null, change = """{"frame":{"x":220,"y":40}}""", path = "M 0 0 L 200 0")
        val slide = SlideSpec(id = "a", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))
        val copied = DeckStructureEdits.duplicateBuild(DeckDocument(id = "copy", slides = listOf(slide)), "a", "s", 0).slides.single().nodes.single()
        // The copy plays in the second half of the step.
        assertPlaces(listOf(120 to 40, 220 to 40, 220 to 40, 220 to 40), places(copied, 0.25f, 0.6f, 0.75f, 0.95f))
    }
}
