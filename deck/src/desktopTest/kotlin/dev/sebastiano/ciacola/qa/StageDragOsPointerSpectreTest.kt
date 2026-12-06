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
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.event.MouseEvent
import javax.swing.SwingUtilities
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * A synthetic stage drag survives the real cursor. macOS posts mouse events with no button down when
 * the real cursor rests over a test window, and Compose would read one as the end of the drag. The
 * QA harness drops those events, so the box lands where the synthetic hand let it go.
 */
class StageDragOsPointerSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(): DeckDocument = DeckDocument(
        id = "os-pointer-fixture",
        title = "OS Pointer Fixture",
        slides = listOf(
            SlideSpec(
                id = "drag",
                title = "Drag",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "box",
                        frame = FrameSpec(x = 200.0, y = 200.0, w = 240.0, h = 120.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#4B5563")),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun anOsPointerEventMidDragDoesNotEndTheDrag(): Unit = runSpectreTest(timeout = 120.seconds) {
        val studio = qa.launchStudio(worker = "os-pointer", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            settle()
            val hand = inputFor(window)
            val stage: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-direct-edit", timeout = 10.seconds).boundsOnScreen)
            val unitsPerPoint = 1920.0 / stage.width
            fun at(x: Double, y: Double) = Point(stage.x + (x / unitsPerPoint).roundToInt(), stage.y + (y / unitsPerPoint).roundToInt())

            val from = at(320.0, 260.0)
            // Far from the slide's centre and edges, so no guide snaps the box.
            val to = at(320.0 + 300.0, 260.0 + 200.0)
            hand.mouseMove(from.x, from.y)
            delay(40)
            hand.mousePress()
            delay(40)
            val steps = 14
            for (i in 1..steps) {
                hand.mouseMove(from.x + (to.x - from.x) * i / steps, from.y + (to.y - from.y) * i / steps)
                delay(18)
                if (i == steps - 1) {
                    settle()
                    assertEquals("box", elementController.dragPreviewNodeId, "the drag is under way")
                    // The real cursor, resting elsewhere over the window, sends a move with no button down.
                    postOsMouseMove(window, Point(stage.x + 20, stage.y + 20))
                    settle()
                    assertEquals("box", elementController.dragPreviewNodeId, "an OS pointer event does not end the drag")
                }
            }
            delay(80)
            settle()
            hand.mouseRelease()
            settle()

            val frame = store.document.slides.first().nodes.first { it.id == "box" }.frame!!
            assertEquals(200.0 + (to.x - from.x) * unitsPerPoint, frame.x!!, 1.0, "the box follows the hand to the last step")
            assertEquals(200.0 + (to.y - from.y) * unitsPerPoint, frame.y!!, 1.0, "the box follows the hand to the last step")
        }
    }

    /** Posts a mouse move with no button down through the AWT event queue, as macOS does for the real cursor. */
    private fun postOsMouseMove(window: java.awt.Window, onScreen: Point) {
        SwingUtilities.invokeAndWait {
            val origin = window.locationOnScreen
            val target = SwingUtilities.getDeepestComponentAt(window, onScreen.x - origin.x, onScreen.y - origin.y) ?: window
            val local = Point(onScreen).also { SwingUtilities.convertPointFromScreen(it, target) }
            val event = MouseEvent(target, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), 0, local.x, local.y, 0, false, MouseEvent.NOBUTTON)
            Toolkit.getDefaultToolkit().systemEventQueue.postEvent(event)
        }
    }
}
