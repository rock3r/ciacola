package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A text that leaves in a Magic Move with a motion preset moves by the font size it is drawn with. */
class MagicMoveUnmatchedTextSizeTest {

    /** The base theme's title is 72 sp, which is 144 px at the density of a real slide. */
    private val titlePx = 144.0

    private fun title(size: Double?, builds: List<Build> = emptyList()) = NodeSpec(
        id = "title",
        frame = FrameSpec(x = 40.0, y = 60.0, w = 700.0),
        text = TextPayload(RichTextValue.Plain("HH"), style = "title", size = size, color = "#FFFFFF"),
        builds = builds,
    )

    /** How far [leaving] has moved up from its place on the last step, late in its exit. */
    private fun rise(leaving: NodeSpec, beats: Int = 1): Int {
        val black = Fill.Solid("#000000")
        val dot = NodeSpec(
            id = "dot",
            frame = FrameSpec(740.0, 340.0, 40.0, 40.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FF0000")),
        )
        val transition = TransitionSpec(
            type = TransitionType.MagicMove,
            durationMs = 1000,
            curve = Curve.Linear,
            phases = Phases(exit = Timing(delayMs = 0, durationMs = 1000, curve = Curve.Linear)),
            unmatchedExit = "rise",
        )
        val doc = DeckDocument(
            id = "leaving-title",
            stage = compactStage(800, 400),
            slides = listOf(
                SlideSpec(id = "a", background = black, beats = List(beats) { BeatSpec() }, transition = transition, nodes = listOf(leaving, dot)),
                SlideSpec(id = "b", background = black, nodes = listOf(dot)),
            ),
        )
        val config = DocumentRenderConfig(baseDensity = 2f, fontsDir = bundledFontsDirPath())
        return DocumentStageHarness(doc, initialConfig = config).use { h ->
            val atRest = h.jumpAndSettle(Storyboard.Index(0, beats - 1)).lowestInk()
            atRest - h.seekSegment(h.crossFromStateIndex(0), 0.8f).lowestInk()
        }
    }

    /** The lowest row with a pixel of the white title. The red dot has no blue. */
    private fun RenderedFrame.lowestInk(): Int {
        for (y in height - 1 downTo 0) for (x in 0 until width) if (pixelRgba(x, y)[2] > 60) return y
        error("the title is not drawn")
    }

    private fun assertSameRise(leaving: NodeSpec, beats: Int = 1) {
        val expected = rise(title(size = titlePx))
        assertTrue(expected > 20, "the title must be on its way, got $expected")
        val actual = rise(leaving, beats)
        assertTrue(abs(expected - actual) <= 2, "expected a move of $expected, got $actual")
    }

    @Test
    fun `a title with the size of the theme moves as far as one with the same size of its own`() {
        assertSameRise(title(size = null))
    }

    @Test
    fun `a title that grew on an earlier step moves by its new size`() {
        val grow = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("text") { put("size", titlePx) } })
        assertSameRise(title(size = 40.0, builds = listOf(grow)), beats = 2)
    }
}
