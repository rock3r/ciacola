package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StrokeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The border of a container stays over the children that cover its edge, at rest and while it moves. */
class MovingContainerBorderTest {

    /** A 100 × 100 card with a white border of 10, filled by a red child. */
    private fun card(x: Double, asRow: Boolean, builds: List<Build> = emptyList()): NodeSpec {
        val content = NodeSpec(
            id = "content",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 100.0, h = 100.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FF0000")),
        )
        val container = ContainerPayload(
            children = listOf(content),
            surface = SurfaceSpec(stroke = StrokeSpec(color = "#FFFFFF", width = 10.0)),
        )
        return NodeSpec(
            id = "card",
            frame = FrameSpec(x = x, y = 60.0, w = 100.0, h = 100.0),
            stack = container.takeUnless { asRow },
            row = container.takeIf { asRow },
            builds = builds,
        )
    }

    private fun deck(vararg slides: SlideSpec) = DeckDocument(id = "border", stage = compactStage(), slides = slides.toList())

    private fun slide(id: String, card: NodeSpec, steps: Int = 1, transition: TransitionSpec? = null) =
        SlideSpec(id = id, background = Fill.Solid("#000000"), beats = List(steps) { BeatSpec() }, nodes = listOf(card), transition = transition)

    /** Counts the pixels of the border and of the child in the row through the middle of the card. */
    private fun RenderedFrame.assertBorderOverChild(at: String) {
        val row = (0 until 400).map { pixelRgba(it, 110) }
        val border = row.count { it[0] > 200 && it[1] > 200 && it[2] > 200 }
        val child = row.count { it[0] > 200 && it[1] < 50 && it[2] < 50 }
        assertTrue(border in 17..21 && child in 77..81, "$at: border $border, child $child")
    }

    @Test
    fun `a card keeps its border over its child during a magic move`() {
        for (asRow in listOf(false, true)) {
            val doc = deck(
                slide("a", card(x = 50.0, asRow), transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 400)),
                slide("b", card(x = 250.0, asRow)),
            )
            DocumentStageHarness(doc).use { h ->
                h.settle(6).assertBorderOverChild("at rest, row $asRow")
                h.seekSegment(h.crossFromStateIndex(0), 0.5f).assertBorderOverChild("halfway, row $asRow")
            }
        }
    }

    @Test
    fun `a card keeps its border over its child during a change`() {
        val move = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("frame") { put("x", 250.0) } }, durationMs = 400)
        for (asRow in listOf(false, true)) {
            DocumentStageHarness(deck(slide("a", card(x = 50.0, asRow, listOf(move)), steps = 2))).use { h ->
                h.settle(6).assertBorderOverChild("at rest, row $asRow")
                h.seekSegment(h.valueStateIndex(0, 0), 0.5f).assertBorderOverChild("halfway, row $asRow")
            }
        }
    }
}
