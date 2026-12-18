package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Esc during a drag in the Animate pane of a real Studio window, with real pointer and key events:
 * a Bezier handle on the curve canvas, and the spring Damping slider. Esc with the mouse button
 * still down puts the curve back, the rest of the drag changes nothing, and no undo step is added.
 * Before the fix every later move was saved as an undo step of its own.
 */
class AnimateDragEscapeSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun build(curve: Curve) = Build.Enter(beat = 1, effect = "fadeMove", direction = "up", durationMs = 600, curve = curve)

    private fun fixture(): DeckDocument = DeckDocument(
        id = "animate-drag-escape-fixture",
        title = "Animate Drag Escape Fixture",
        slides = listOf(
            SlideSpec(
                id = "a",
                title = "Curves",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "bez",
                        frame = FrameSpec(x = 160.0, y = 160.0, w = 1200.0, h = 200.0),
                        text = TextPayload(value = RichTextValue.Plain("Bezier"), size = 120.0, weight = 700),
                        builds = listOf(build(Curve.Bezier(0.25, 0.1, 0.25, 1.0))),
                    ),
                    NodeSpec(
                        id = "spr",
                        frame = FrameSpec(x = 160.0, y = 560.0, w = 1200.0, h = 200.0),
                        text = TextPayload(value = RichTextValue.Plain("Spring"), size = 120.0, weight = 700),
                        builds = listOf(build(Curve.Spring(damping = 0.6, stiffness = 300.0))),
                    ),
                ),
            ),
        ),
    )

    private suspend fun QaStudio.selectBuildOf(nodeId: String) {
        onUi {
            studioWorkspace.inspectorWidthDp = 400f
            val track = controller.snapshot.trackRefsByTrackId.values
                .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                .single { it.nodeId == nodeId }
            controller.selectTrack(track.trackId)
            studioWorkspace.activeTab = StudioInspectorTab.Animate
        }
        settle()
        automator.waitForNode(tag = "ciacola-track-effect", timeout = 5.seconds)
        settle()
    }

    /** Scrolls the Animate pane until the node tagged [tag] is well inside the window. */
    private suspend fun QaStudio.scrollIntoView(tag: String): AutomatorNode {
        automator.waitForNode(tag = tag, timeout = 10.seconds)
        val pane = checkNotNull(automator.waitForNode(tag = "ciacola-doc-animate-panel-root", timeout = 10.seconds).boundsOnScreen)
        val content = window.contentPane.let { Rectangle(it.locationOnScreen, it.size) }
        val wheel = inputFor(window)
        repeat(40) {
            val box = automator.findOneByTestTag(tag)?.boundsOnScreen
            if (box != null && box.height > 4 && box.y > content.y + 120 && box.y + box.height < content.y + content.height - 200) {
                return checkNotNull(automator.findOneByTestTag(tag))
            }
            val down = box == null || box.height <= 4 || box.y > content.y + content.height / 2
            wheel.mouseMove(pane.x + pane.width / 2, pane.y + 160)
            wheel.mouseWheel(if (down) 1 else -1)
            delay(60)
            settle()
        }
        return checkNotNull(automator.findOneByTestTag(tag)) { "$tag is on screen" }
    }

    private fun QaStudio.curveOf(nodeId: String): Curve? =
        store.document.slides.single().nodes.single { it.id == nodeId }.builds.single().curve

    /**
     * Presses inside [tag] at ([fx], [fy]) of its bounds, drags right and up, presses Esc with the
     * button still down, drags on, releases, and checks that nothing of the drag is left.
     */
    private suspend fun QaStudio.dragWithEscape(nodeId: String, tag: String, fx: Double, fy: Double, dy: Int) {
        val bounds = checkNotNull(scrollIntoView(tag).boundsOnScreen) { "$tag has bounds" }
        waitForWindowVisualIdle()
        val docBefore = store.document
        val undoBefore = store.undoHistoryLabels()
        val curveBefore = curveOf(nodeId)
        val input = inputFor(window)
        val x = bounds.x + (bounds.width * fx).toInt()
        val y = bounds.y + (bounds.height * fy).toInt()
        input.mouseMove(x, y)
        delay(60)
        input.mousePress()
        delay(60)
        try {
            for (i in 1..8) {
                input.mouseMove(x + i * 6, y + i * dy)
                delay(20)
            }
            automator.waitForIdle()
            val dragged = curveOf(nodeId)
            println("ANIMATE_DRAG_ESCAPE $tag before=$curveBefore dragged=$dragged")
            assertNotEquals(curveBefore, dragged, "the drag edits the curve")

            input.keyPress(KeyEvent.VK_ESCAPE)
            delay(30)
            input.keyRelease(KeyEvent.VK_ESCAPE)
            delay(80)
            automator.waitForIdle()
            assertEquals(curveBefore, curveOf(nodeId), "Esc puts the curve back")

            for (i in 9..20) {
                input.mouseMove(x + i * 6, y + i * dy)
                delay(20)
            }
            automator.waitForIdle()
            println("ANIMATE_DRAG_ESCAPE $tag after Esc and more drag=${curveOf(nodeId)} undo=${store.undoHistoryLabels().size - undoBefore.size}")
            assertEquals(curveBefore, curveOf(nodeId), "the drag after Esc edits nothing while the button is still down")
        } finally {
            input.mouseRelease()
        }
        settle()
        assertEquals(curveBefore, curveOf(nodeId), "the rest of the drag changes nothing")
        assertEquals(docBefore, store.document, "the document is as it was before the drag")
        assertEquals(undoBefore, store.undoHistoryLabels(), "no undo step was added")
    }

    @Test
    fun escDuringABezierHandleDragPutsTheCurveBackAndAddsNoUndoStep(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "animate-bezier-escape", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            selectBuildOf("bez")
            dragWithEscape("bez", "ciacola-bezier-editor", fx = 0.25, fy = 0.7, dy = -2)
        }
    }

    @Test
    fun escDuringASpringSliderDragPutsTheCurveBackAndAddsNoUndoStep(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "animate-slider-escape", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            selectBuildOf("spr")
            dragWithEscape("spr", "ciacola-inspector-damping-slider", fx = 0.3, fy = 0.5, dy = 0)
        }
    }
}
