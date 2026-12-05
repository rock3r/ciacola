package dev.sebastiano.ciacola.qa

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * A node drawn through its own `scale` is selectable, and outlined, where it draws. A real click
 * inside the scaled area but outside the unscaled frame selects the node, and the selection box
 * covers the scaled bounds: for a specimen scaled 1.4x from its top-left corner, and for a text
 * node scaled 1.5x about its centre.
 */
class ScaledNodeChromeBoundsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private val specimens = deckSpecimens {
        specimen("fixture.framedPanel", label = "Framed panel") {
            content { Box(Modifier.fillMaxSize().border(6.dp, Color(0xFF7DD3FC))) }
        }
    }

    private fun fixture(): DeckDocument = DeckDocument(
        id = "scaled-chrome-fixture",
        title = "Scaled Chrome Fixture",
        slides = listOf(
            SlideSpec(
                id = "scaled",
                title = "Scaled",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    // Draws from (128, 110) to (128 + 1190 * 1.4, 110 + 500 * 1.4) = (1794, 810).
                    NodeSpec(
                        id = "panel",
                        frame = FrameSpec(x = 128.0, y = 110.0, w = 1190.0, h = 500.0),
                        scale = ScaleValue.Uniform(1.4),
                        origin = Vec2(0.0, 0.0),
                        specimen = SpecimenPayload(ref = "fixture.framedPanel"),
                    ),
                    // Frame (760, 900)-(1160, 980), drawn 1.5x about its centre: (660, 880)-(1260, 1000).
                    NodeSpec(
                        id = "caption",
                        frame = FrameSpec(x = 760.0, y = 900.0, w = 400.0, h = 80.0),
                        scale = ScaleValue.Uniform(1.5),
                        text = TextPayload(value = RichTextValue.Plain("Scaled caption"), size = 48.0),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun clickInsideTheScaledAreaSelectsTheNodeAndTheOutlineCoversWhatItDraws(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "scaled-chrome", documentFactory = { fixture() to specimens })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            settle()

            val stage: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-direct-edit", timeout = 10.seconds).boundsOnScreen)
            val unitsPerPoint = 1920.0 / stage.width
            fun at(x: Double, y: Double) = Point(stage.x + (x / unitsPerPoint).roundToInt(), stage.y + (y / unitsPerPoint).roundToInt())
            fun stageRectOf(tag: String): List<Double>? = automator.findOneByTestTag(tag)?.boundsOnScreen?.let { r ->
                listOf((r.x - stage.x) * unitsPerPoint, (r.y - stage.y) * unitsPerPoint, (r.x + r.width - stage.x) * unitsPerPoint, (r.y + r.height - stage.y) * unitsPerPoint)
            }
            fun assertNear(expected: List<Double>, actual: List<Double>?, what: String) {
                assertTrue(actual != null && expected.indices.all { abs(expected[it] - actual[it]) <= 6.0 }, "$what: expected $expected, was $actual")
            }

            // 0. Selected from inside its frame, the specimen is outlined where it draws, not at its unscaled frame.
            awtClick(at(300.0, 300.0))
            settle()
            capture("scaled-chrome-specimen-outline.png")
            assertEquals(setOf("panel"), elementController.selectedNodeIds)
            assertNear(listOf(128.0, 110.0, 1794.0, 810.0), stageRectOf("ciacola-doc-stage-handles-panel"), "the outline covers the scaled specimen")
            // An empty spot clears the selection, with a pause so the next click is not a double click.
            awtClick(at(1880.0, 1050.0))
            settle()
            delay(600)
            assertEquals(emptySet(), elementController.selectedNodeIds)

            // 1. The specimen: (1600, 760) is inside what it draws and outside its unscaled frame (right 1318, bottom 610).
            awtClick(at(1600.0, 760.0))
            settle()
            capture("scaled-chrome-specimen-selected.png")
            println("SCALED_CHROME selected=${elementController.selectedNodeIds}")
            assertEquals(setOf("panel"), elementController.selectedNodeIds, "a click in the scaled area selects the specimen")
            assertNear(listOf(128.0, 110.0, 1794.0, 810.0), stageRectOf("ciacola-doc-stage-handles-panel"), "the selection box covers the scaled specimen")
            assertEquals(FrameSpec(x = 128.0, y = 110.0, w = 1190.0, h = 500.0), store.document.slides.first().nodes.first().frame, "a click does not move the frame")

            // 2. The text node: (680, 940) is inside its centred 1.5x bounds and left of its frame (left 760).
            awtClick(at(680.0, 940.0))
            settle()
            capture("scaled-chrome-text-selected.png")
            assertEquals(setOf("caption"), elementController.selectedNodeIds, "a click in the scaled area selects the text")
            // Its height follows its text, so only the horizontal extent is fixed by the fixture.
            val caption = stageRectOf("ciacola-doc-stage-handles-caption")
            assertNear(listOf(660.0, 1260.0), caption?.let { listOf(it[0], it[2]) }, "the selection box covers the scaled text")
        }
    }
}
