package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.LoupeShapes
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** A change of a text or a loupe starts at what the step before shows, and nothing disappears on the way. */
class ChangeWithoutJumpTest {

    private val black = Fill.Solid("#000000")

    private fun NodeSpec.changingTo(json: String) =
        copy(builds = listOf(Build.Change(beat = 1, set = Json.parseToJsonElement(json).jsonObject, durationMs = 1000, curve = Curve.Linear)))

    private fun <T> onSteps(vararg nodes: NodeSpec, density: Float = 1f, block: (DocumentStageHarness) -> T): T {
        val slide = SlideSpec(id = "a", background = black, beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())
        val config = DocumentRenderConfig(baseDensity = density, fontsDir = bundledFontsDirPath())
        val document = DeckDocument(id = "steps", stage = compactStage(1200, 700), slides = listOf(slide))
        return DocumentStageHarness(document, initialConfig = config).use(block)
    }

    private fun text(surface: String? = null, words: String = "Draw attention here") = NodeSpec(
        id = "t",
        frame = FrameSpec(100.0, 150.0, 800.0, 100.0),
        text = TextPayload(RichTextValue.Plain(words), size = 40.0, surface = surface?.let { SurfaceSpec(fill = Fill.Solid(it)) }),
    )

    private val mark = NodeSpec(
        id = "m",
        mark = MarkPayload(anchor = "t", start = 5, end = 14, color = "#FF0000", opacity = 1.0, shape = MarkStyles.SHAPE_RECT),
    )

    private fun RenderedFrame.count(matches: (IntArray) -> Boolean): Int =
        (0 until height).sumOf { y -> (0 until width).count { x -> matches(pixelRgba(x, y)) } }

    private fun RenderedFrame.redPixels() = count { it[0] > 200 && it[1] < 60 && it[2] < 60 }

    private fun assertMarkStays(rest: RenderedFrame, moving: RenderedFrame, what: String) {
        val expected = rest.redPixels()
        assertTrue(expected > 1_000, "$what: the mark draws at rest ($expected red pixels)")
        assertTrue(abs(moving.redPixels() - expected) < expected / 20, "$what: the mark stays (${moving.redPixels()} of $expected red pixels)")
    }

    @Test
    fun `a mark stays while only the background of its text changes`() {
        onSteps(text("#102030").changingTo("""{"text":{"surface":{"fill":"#203040"}}}"""), mark) { h ->
            assertMarkStays(h.settle(6), h.seekSegment(h.valueStateIndex(0, 0), 0.5f), "change")
        }
        val move = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, curve = Curve.Linear)
        val slides = listOf(
            SlideSpec(id = "a", background = black, transition = move, nodes = listOf(text("#102030"), mark)),
            SlideSpec(id = "b", background = black, nodes = listOf(text("#203040"), mark)),
        )
        DocumentStageHarness(DeckDocument(id = "move", stage = compactStage(1200, 700), slides = slides)).use { h ->
            assertMarkStays(h.settle(6), h.seekSegment(h.crossFromStateIndex(0), 0.5f), "Magic Move")
        }
    }

    @Test
    fun `a mark still hides while the words change`() {
        onSteps(text().changingTo("""{"text":{"value":"Draw something here"}}"""), mark) { h ->
            assertTrue(h.settle(6).redPixels() > 1_000, "the mark draws at rest")
            assertTrue(h.seekSegment(h.valueStateIndex(0, 0), 0.5f).redPixels() < 50, "the mark hides halfway")
        }
    }

    @Test
    fun `words travel to their new line when the text also gets narrower`() {
        for (align in listOf("start", "center")) {
            val wide = NodeSpec(
                id = "t",
                frame = FrameSpec(x = 50.0, y = 50.0, w = 1000.0),
                text = TextPayload(RichTextValue.Plain("A scene begins with one state"), size = 50.0, color = "#FFFFFF", align = align),
            )
            onSteps(wide.changingTo("""{"frame":{"w":450},"text":{"color":"#FFFF00"}}""")) { h ->
                fun RenderedFrame.lowestInk() = (0 until height).last { y -> (0 until width).any { x -> pixelRgba(x, y)[0] > 128 } }
                val first = h.settle(6).lowestInk()
                val rows = listOf(first) + (1..19).map { h.seekSegment(h.valueStateIndex(0, 0), it / 20f).lowestInk() }
                assertTrue(rows.last() - first > 30, "$align: the text takes one more line ($rows)")
                val jump = rows.zipWithNext { a, b -> abs(b - a) }.max()
                assertTrue(jump * 3 < rows.last() - first, "$align: the last words move step by step ($rows)")
            }
        }
    }

    private fun loupe(mode: String, shape: String? = null) = NodeSpec(
        id = "lens",
        frame = FrameSpec(0.0, 0.0, 1200.0, 700.0),
        loupe = LoupePayload(
            mode = mode,
            shape = shape,
            target = "target",
            zoom = 1.0,
            size = if (mode == LoupeModes.GLASS) 400.0 else null,
            align = if (mode == LoupeModes.CALLOUT) "center" else null,
            thickness = if (mode == LoupeModes.GLASS) 0.0 else null,
            lensFill = Fill.Solid("#00FF00"),
            children = listOf(
                NodeSpec(
                    id = "target",
                    frame = FrameSpec(595.0, 345.0, 10.0, 10.0),
                    shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#00FF00")),
                ),
            ),
        ),
    )

    private fun isGreen(p: IntArray) = p[1] > 200 && p[0] < 60 && p[2] < 60

    // The app draws at density 2, where a lens without its own size is larger than the number in the theme.
    @Test
    fun `a callout lens grows and shrinks from its default diameter`() {
        onSteps(loupe(LoupeModes.CALLOUT).changingTo("""{"loupe":{"diameter":300}}"""), density = 2f) { h ->
            fun RenderedFrame.lensWidth() = (0 until height).maxOf { y -> (0 until width).count { x -> isGreen(pixelRgba(x, y)) } }
            val rest = h.settle(6).lensWidth()
            assertTrue(rest in 490..522, "the lens is 520 wide at rest ($rest)")
            val start = h.seekSegment(h.valueStateIndex(0, 0), 0.02f).lensWidth()
            assertTrue(abs(rest - start) < 15, "the change starts at the width at rest ($rest, then $start)")
        }
    }

    @Test
    fun `the corners of a glass lens change from their default radius`() {
        onSteps(loupe(LoupeModes.GLASS, LoupeShapes.ROUNDED_RECT).changingTo("""{"loupe":{"cornerRadius":0}}"""), density = 2f) { h ->
            // The lens goes from (400, 225) to (800, 475).
            fun RenderedFrame.greenInCorner() = (225 until 285).sumOf { y -> (400 until 460).count { x -> isGreen(pixelRgba(x, y)) } }
            val rest = h.settle(6).greenInCorner()
            val start = h.seekSegment(h.valueStateIndex(0, 0), 0.02f).greenInCorner()
            assertTrue(rest in 2_000..3_300, "the corner is round at rest ($rest green pixels)")
            assertTrue(abs(rest - start) < 100, "the change starts at the corner at rest ($rest, then $start)")
        }
    }
}
