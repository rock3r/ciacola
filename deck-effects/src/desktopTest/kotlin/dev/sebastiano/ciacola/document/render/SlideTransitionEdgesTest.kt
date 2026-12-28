package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the edges of the two slides look like while a slide transition moves, turns or scales them. */
class SlideTransitionEdgesTest {

    private fun transition(type: TransitionType, direction: String?) =
        TransitionSpec(type = type, direction = direction, durationMs = 1000, curve = Curve.Linear)

    // ── Elements that hang off the slide ────────────────────────────────────────────────────────

    private fun bar(id: String, x: Double, w: Double, color: String) = NodeSpec(
        id = id,
        frame = FrameSpec(x, 100.0, w, 40.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid(color)),
    )

    /** Each slide has a bar over its left and its right edge. With [cut], the bars end at the edge instead. */
    private fun deckWithBars(transition: TransitionSpec, cut: Boolean): DeckDocument {
        fun bars(slide: String, color: String) = if (cut) {
            listOf(bar("$slide-left", 0.0, 80.0, color), bar("$slide-right", 320.0, 80.0, color))
        } else {
            listOf(bar("$slide-left", -80.0, 160.0, color), bar("$slide-right", 320.0, 160.0, color))
        }
        return DeckDocument(
            id = "slide-edges",
            stage = compactStage(400, 240),
            slides = listOf(
                SlideSpec(id = "a", background = Fill.Solid("#FF0000"), nodes = bars("a", "#FFFF00"), transition = transition),
                SlideSpec(id = "b", background = Fill.Solid("#0000FF"), nodes = bars("b", "#00FF00")),
            ),
        )
    }

    private fun assertCutAtTheSlideEdge(type: TransitionType, direction: String?, vararg fractions: Float) {
        val transition = transition(type, direction)
        fun frames(cut: Boolean): List<RenderedFrame> = DocumentStageHarness(deckWithBars(transition, cut)).use { h ->
            fractions.map { h.seekSegment(h.crossFromStateIndex(0), it) } + h.jumpAndSettle(Storyboard.Index(0, 0)) + h.jumpAndSettle(Storyboard.Index(1, 0))
        }
        val expected = frames(cut = true)
        val actual = frames(cut = false)
        val names = fractions.map { "at $it" } + "slide a at rest" + "slide b at rest"
        for ((i, name) in names.withIndex()) {
            // The outline of a bar is smoothed a little differently when the bar ends elsewhere.
            // That is far less than a bar that shows outside its slide, which has thousands of pixels.
            val allowed = if (i < fractions.size) 300 else 0
            assertFramesEqual(expected[i], actual[i], "$type $direction $name", maxDifferingPixels = allowed)
        }
    }

    @Test
    fun `a slide that moves shows nothing outside its edges`() {
        assertCutAtTheSlideEdge(TransitionType.Push, "left", 0.25f, 0.5f, 0.75f)
        assertCutAtTheSlideEdge(TransitionType.Push, "right", 0.5f)
        assertCutAtTheSlideEdge(TransitionType.Slide, "left", 0.25f, 0.5f, 0.75f)
        assertCutAtTheSlideEdge(TransitionType.Reveal, "left", 0.25f, 0.5f, 0.75f)
    }

    @Test
    fun `a slide that grows or shrinks shows nothing outside its edges`() {
        // Below 0.6 the slide also fades, and a faded slide was cut already.
        assertCutAtTheSlideEdge(TransitionType.Scale, "in", 0.4f, 0.7f, 0.8f)
        assertCutAtTheSlideEdge(TransitionType.Scale, "out", 0.2f, 0.3f, 0.6f)
        assertCutAtTheSlideEdge(TransitionType.Zoom, "in", 0.3f, 0.6f, 0.8f)
        assertCutAtTheSlideEdge(TransitionType.Zoom, "out", 0.2f, 0.4f, 0.7f)
    }

    @Test
    fun `a slide that turns shows nothing outside its edges`() {
        assertCutAtTheSlideEdge(TransitionType.Flip, "left", 0.25f, 0.75f)
        assertCutAtTheSlideEdge(TransitionType.Cube, "left", 0.25f, 0.5f, 0.75f)
    }

    // ── The edge that two slides share ──────────────────────────────────────────────────────────

    private fun whiteDeck(transition: TransitionSpec, stage: StageSize) = DeckDocument(
        id = "shared-edge",
        stage = stage,
        slides = listOf(
            SlideSpec(id = "a", background = Fill.Solid("#FFFFFF"), transition = transition),
            SlideSpec(id = "b", background = Fill.Solid("#FFFFFF")),
        ),
    )

    @Test
    fun `no line shows between two white slides that push each other`() {
        for (direction in listOf("left", "right", "up", "down")) {
            // An odd stage puts the shared edge between two pixels.
            DocumentStageHarness(whiteDeck(transition(TransitionType.Push, direction), compactStage(401, 241))).use { h ->
                for (fraction in listOf(0.3f, 0.5f, 0.7f)) {
                    val frame = h.seekSegment(h.crossFromStateIndex(0), fraction)
                    assertEquals(0, frame.countNonMatchingPixels(255, 255, 255), "push $direction at $fraction")
                }
            }
        }
    }

    @Test
    fun `no line shows between two pushed slides on a stage at half its size`() {
        for (direction in listOf("left", "down")) {
            DocumentStageHarness(whiteDeck(transition(TransitionType.Push, direction), compactStage(400, 240)), stageScale = 0.5f).use { h ->
                for (fraction in listOf(0.3025f, 0.5042f)) {
                    val frame = h.seekSegment(h.crossFromStateIndex(0), fraction)
                    assertEquals(0, frame.countNonMatchingPixels(255, 255, 255), "push $direction at $fraction")
                }
            }
        }
    }

    @Test
    fun `no line shows on the edge that the two faces of a cube share`() {
        for (direction in listOf("left", "right", "up", "down")) {
            DocumentStageHarness(whiteDeck(transition(TransitionType.Cube, direction), compactStage(401, 241))).use { h ->
                // Half way, the shared edge is in the middle of the stage.
                val frame = h.seekSegment(h.crossFromStateIndex(0), 0.5f)
                for (i in -5..5) {
                    val pixel = if (direction == "left" || direction == "right") frame.pixelRgba(200 + i, 120) else frame.pixelRgba(200, 120 + i)
                    assertTrue(pixel.all { it >= 251 }, "cube $direction, $i pixels from the middle: ${pixel.toList()}")
                }
            }
        }
    }
}
