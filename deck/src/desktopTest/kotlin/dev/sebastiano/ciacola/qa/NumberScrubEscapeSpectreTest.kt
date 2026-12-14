package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Esc during a label scrub in a real Studio window (#504, Esc rule step 3): a drag on the Design
 * pane's `X` label, Esc with the mouse button still down, then more drag and the release. Esc puts X
 * back, the rest of the drag changes nothing, and no undo step is added.
 */
class NumberScrubEscapeSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(): DeckDocument = DeckDocument(
        id = "number-scrub-escape-fixture",
        title = "Number Scrub Escape Fixture",
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "One box",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "box",
                        frame = FrameSpec(x = 160.0, y = 160.0, w = 400.0, h = 200.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#FF0000")),
                    ),
                ),
            ),
        ),
    )

    private fun QaStudio.x(): Double? = store.document.slides.first().nodes.first { it.id == "box" }.frame?.x

    @Test
    fun escDuringALabelScrubPutsXBackAndTheRestOfTheDragChangesNothing(): Unit = runSpectreTest(timeout = 120.seconds) {
        val studio = qa.launchStudio(worker = "number-scrub-escape", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi {
                studioWorkspace.activeTab = StudioInspectorTab.Design
                studioWorkspace.elementController.selectNode("box")
            }
            settle()
            val labelTag = "ciacola-scrub-label-ciacola-doc-frame-x"
            automator.waitForNode(tag = labelTag, timeout = 5.seconds)
            settle()
            val before = x()
            val undoBefore = onUi { store.undoLabel }
            val keys = inputFor(window)
            val start = checkNotNull(automator.findOneByTestTag(labelTag)?.centerOnScreen) { "no X label" }
            keys.mouseMove(start.x, start.y)
            delay(40)
            keys.mousePress()
            delay(40)
            try {
                for (i in 1..8) {
                    keys.mouseMove(start.x + i * 5, start.y)
                    delay(18)
                }
                automator.waitForIdle()
                val scrubbed = x()
                println("NUMBER_SCRUB_ESCAPE x before=$before scrubbed=$scrubbed")
                assertNotEquals(before, scrubbed, "the drag scrubs X")

                keys.keyPress(KeyEvent.VK_ESCAPE)
                delay(30)
                keys.keyRelease(KeyEvent.VK_ESCAPE)
                delay(80)
                automator.waitForIdle()
                val afterEsc = x()
                println("NUMBER_SCRUB_ESCAPE x after Esc=$afterEsc")
                assertEquals(before, afterEsc, "Esc puts X back")

                for (i in 9..16) {
                    keys.mouseMove(start.x + i * 5, start.y)
                    delay(18)
                }
            } finally {
                keys.mouseRelease()
            }
            settle()
            val afterDrag = x()
            val undoAfter = onUi { store.undoLabel }
            println("NUMBER_SCRUB_ESCAPE x after the rest of the drag=$afterDrag undo before=$undoBefore after=$undoAfter")
            assertEquals(before, afterDrag, "the rest of the drag changes nothing")
            assertEquals(undoBefore, undoAfter, "no undo step was added")
        }
    }
}
