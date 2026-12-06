package dev.sebastiano.ciacola.qa

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderPurpose
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.theme.DeckThemePreset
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
 * Studio's selection hugs what an element draws, and every element can be selected:
 *
 * - A code card whose `fit` is not `fillWidth` hugs its code inside a much wider frame. Selected, its
 *   outline and handles match the drawn card within 1 px, and a click in the empty part of the
 *   frame, right of the card, selects nothing.
 * - A specimen that marks its frame as a live region (`stageHitRegion`) but handles no pointer input
 *   is selected by a click, as any other element. A second click on it keeps it selected.
 */
class StageContentBoundsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private val specimens = deckSpecimens {
        specimen("fixture.liveRegionText", label = "Live region text") {
            content {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .let { if (purpose == RenderPurpose.Present) it.stageHitRegion() else it },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    BasicText("Hello world", style = TextStyle(color = Color(0xFF1F2937), fontSize = 64.sp))
                }
            }
        }
    }

    private fun fixture(): DeckDocument = DeckDocument(
        id = "stage-content-bounds-fixture",
        title = "Stage Content Bounds Fixture",
        slides = listOf(
            SlideSpec(
                id = "bounds",
                title = "Bounds",
                background = Fill.Solid("#F3F5FD"),
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    // No `fit`: the card hugs two short lines, far narrower than its 1700-unit frame.
                    NodeSpec(
                        id = "code",
                        frame = FrameSpec(x = 128.0, y = 160.0, w = 1700.0),
                        code = CodePayload(value = "BasicText(text,\n  color = { fadingColor })", language = "kotlin"),
                    ),
                    NodeSpec(
                        id = "sample",
                        frame = FrameSpec(x = 128.0, y = 620.0, w = 900.0, h = 200.0),
                        specimen = SpecimenPayload(ref = "fixture.liveRegionText"),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun selectionHugsTheCodeCardAndLiveRegionSpecimensAreSelectable(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.KeynoteLight,
            worker = "stage-content-bounds",
            documentFactory = { fixture() to specimens },
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            settle()

            val stage: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-direct-edit", timeout = 10.seconds).boundsOnScreen)
            val unitsPerPoint = 1920.0 / stage.width
            fun at(x: Double, y: Double) = Point(stage.x + (x / unitsPerPoint).roundToInt(), stage.y + (y / unitsPerPoint).roundToInt())
            fun boundsOf(tag: String): Rectangle? = automator.findOneByTestTag(tag)?.boundsOnScreen

            // 1. Selecting the code card: the outline and handles hug the drawn card.
            val card = checkNotNull(boundsOf("doc-warp-surface-code")) { "the code card is drawn" }
            println("STAGE_CONTENT_BOUNDS card=$card stage=$stage")
            assertTrue(card.width * unitsPerPoint < 1300.0, "the fixture card hugs its code: $card")
            awtClick(Point(card.x + 20, card.y + card.height / 2))
            settle()
            saveScreenshot("stage-content-bounds-code-selected.png")
            assertEquals(setOf("code"), elementController.selectedNodeIds)
            val outline = checkNotNull(boundsOf("ciacola-doc-stage-handles-code")) { "the selection box" }
            println("STAGE_CONTENT_BOUNDS outline=$outline")
            val edges = listOf(
                outline.x - card.x,
                outline.y - card.y,
                (outline.x + outline.width) - (card.x + card.width),
                (outline.y + outline.height) - (card.y + card.height),
            )
            assertTrue(edges.all { abs(it) <= 1 }, "the selection box $outline matches the drawn card $card within 1 px")

            // 2. Hit testing follows the card: the empty frame right of it is slide background.
            awtClick(at(1600.0, (card.y - stage.y + card.height / 2) * unitsPerPoint))
            settle()
            delay(600)
            assertEquals(emptySet(), elementController.selectedNodeIds, "a click right of the card selects nothing")

            // 3. A live-region specimen with no pointer input of its own is selected by a click.
            awtClick(at(300.0, 720.0))
            settle()
            saveScreenshot("stage-content-bounds-specimen-selected.png")
            assertEquals(setOf("sample"), elementController.selectedNodeIds, "a click selects the live-region specimen")
            delay(600)
            awtClick(at(320.0, 720.0))
            settle()
            assertEquals(setOf("sample"), elementController.selectedNodeIds, "a second click keeps it selected")
        }
    }
}
