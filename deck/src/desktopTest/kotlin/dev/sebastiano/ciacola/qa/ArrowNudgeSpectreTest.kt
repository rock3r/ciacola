package dev.sebastiano.ciacola.qa

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * In Edit mode, the arrows nudge the selected stage element once the stage holds the keyboard
 * (after a stage click that follows a click on the timeline ruler, a Layers row or an inspector
 * field), and never step the playhead or the timeline's tracks instead. Moving an element inside a build, by drag or by
 * arrow, moves its base layout on every build and creates no per-build change.
 */
class ArrowNudgeSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun arrowsNudgeAStageSelectionMadeAfterClickingTheRuler(): Unit = runSpectreTest(timeout = 120.seconds) {
        with(qa.launchStudio(worker = "nudge")) {
            val ruler = prepareInsideBuild()
            clickRulerInsideBuild(ruler)
            automator.click(eyebrow())
            settle()
            assertTrue(review.stageHasFocus, "a stage press takes the keyboard back from the timeline")

            assertArrowsNudgeBaseLayout("stage click after the ruler")
            saveScreenshot("nudge-stage-after-ruler.png")
        }
    }

    /** The Animate tab is where builds are authored: the arrows must nudge there too, not step the deck. */
    @Test
    fun arrowsNudgeWithTheAnimateTabShowing(): Unit = runSpectreTest(timeout = 120.seconds) {
        with(qa.launchStudio(worker = "nudge")) {
            prepareInsideBuild()
            onUi { studioWorkspace.activeTab = StudioInspectorTab.Animate }
            settle()
            automator.click(eyebrow())
            settle()
            assertEquals(setOf(EYEBROW), elementController.selectedNodeIds)

            assertArrowsNudgeBaseLayout("Animate tab")
            saveScreenshot("nudge-animate-tab.png")
        }
    }

    /**
     * A Layers click gives the keyboard to the tree, as in IntelliJ's Project tree (#167): the arrows
     * walk the rows there. A click on the stage then gives the keyboard back, and the arrows nudge.
     */
    @Test
    fun arrowsNudgeALayersSelectionAfterAStageClick(): Unit = runSpectreTest(timeout = 120.seconds) {
        with(qa.launchStudio(worker = "nudge")) {
            val ruler = prepareInsideBuild()
            clickRulerInsideBuild(ruler)
            automator.click(automator.waitForNode(tag = "ciacola-doc-node-item-$EYEBROW", timeout = 5.seconds))
            settle()
            assertEquals(setOf(EYEBROW), elementController.selectedNodeIds)
            automator.waitUntil(description = "a clicked layer gives the keyboard to the Layers tree", timeout = 5.seconds) {
                elementController.layersTreeHasFocus && !review.stageHasFocus
            }

            automator.click(eyebrow())
            automator.waitUntil(description = "a stage click gives the keyboard back to the stage", timeout = 5.seconds) {
                review.stageHasFocus && !elementController.layersTreeHasFocus
            }
            assertEquals(setOf(EYEBROW), elementController.selectedNodeIds)

            assertArrowsNudgeBaseLayout("stage click after a Layers click")
        }
    }

    @Test
    fun arrowsNudgeAfterLeavingAnInspectorFieldForTheStage(): Unit = runSpectreTest(timeout = 120.seconds) {
        with(qa.launchStudio(worker = "nudge")) {
            prepareInsideBuild()
            automator.click(eyebrow())
            settle()
            automator.click(automator.waitForNode(tag = "ciacola-scrub-input-ciacola-doc-frame-x", timeout = 5.seconds))
            automator.waitUntil(description = "the X field holds the keyboard", timeout = 5.seconds) {
                textInputTracker.hasFocusedTextInput
            }
            automator.click(eyebrow())
            automator.waitUntil(description = "a stage press takes the keyboard from the X field", timeout = 5.seconds) {
                review.stageHasFocus && !textInputTracker.hasFocusedTextInput
            }

            assertArrowsNudgeBaseLayout("stage click after the X field")
        }
    }

    @Test
    fun dragInsideABuildMovesTheBaseLayout(): Unit = runSpectreTest(timeout = 120.seconds) {
        with(qa.launchStudio(worker = "nudge")) {
            prepareInsideBuild()
            val before = baseState()
            val start = eyebrow().centerOnScreen
            awtDrag(start, Point(start.x + 30, start.y + 20))
            settle()
            assertEquals(setOf(EYEBROW), elementController.selectedNodeIds)
            assertTrue(elementController.editAllBuilds, "a drag moves the element on all builds by default")

            val after = baseState()
            assertEquals(before.changes, after.changes, "a plain drag inside a build creates no per-build change")
            assertEquals(before.trackCount, after.trackCount, "a plain drag inside a build adds no timeline bar")
            assertTrue(after.x > before.x && after.y > before.y, "the drag moves the base frame: $before -> $after")
            saveScreenshot("nudge-drag-inside-build.png")
        }
    }

    /** Without a selection, the arrows keep stepping the deck in Edit mode, as before. */
    @Test
    fun arrowsWithoutASelectionStillStepTheDeck(): Unit = runSpectreTest(timeout = 120.seconds) {
        with(qa.launchStudio(worker = "nudge")) {
            prepareInsideBuild()
            automator.click(eyebrow())
            settle()
            automator.pressKey(KeyEvent.VK_ESCAPE)
            automator.waitUntil(description = "Esc clears the selection", timeout = 5.seconds) {
                elementController.selectedNodeIds.isEmpty()
            }
            automator.pressKey(KeyEvent.VK_RIGHT)
            automator.waitUntil(description = "→ without a selection steps to the next build", timeout = 5.seconds) {
                animatic.currentIndex == Storyboard.Index(0, 2)
            }
            assertTrue(!store.canUndo, "arrows without a selection change no document")
        }
    }

    private suspend fun QaStudio.prepareInsideBuild(): AutomatorNode {
        val ruler = openTimeline()
        restOnBeat(sceneIndex = 0, frameIndex = 1)
        onUi { studioWorkspace.activeTab = StudioInspectorTab.Design }
        settle()
        return ruler
    }

    /** Clicks the ruler inside Build 1, so the timeline holds the keyboard and the playhead stays there. */
    private suspend fun QaStudio.clickRulerInsideBuild(ruler: AutomatorNode) {
        val beat = controller.snapshot.snapshot.eventBeats.first { it.sceneIndex == 0 && it.frameIndex == 1 }
        awtClick(rulerPoint(ruler, beat.timeMs + 50))
        settle()
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex)
        assertTrue(!review.stageHasFocus, "the ruler click moves the keyboard to the timeline")
    }

    private suspend fun QaStudio.eyebrow(): AutomatorNode = stageText("FOUNDATION / PROVISIONAL", exact = true)

    private data class BaseState(val x: Double, val y: Double, val changes: Int, val trackCount: Int)

    private fun QaStudio.baseState(): BaseState {
        val slide = checkNotNull(elementController.activeSlide())
        val node = checkNotNull(DocumentThemeResolver.findNode(slide.nodes, EYEBROW))
        // Without an explicit frame, the element sits where the layout puts it at Beat 1.
        val fallback = elementController.nodeStageBounds(EYEBROW)
        val frame: FrameSpec? = node.frame
        return BaseState(
            x = frame?.x ?: fallback?.left?.toDouble() ?: 0.0,
            y = frame?.y ?: fallback?.top?.toDouble() ?: 0.0,
            changes = node.builds.count { it is Build.Change },
            trackCount = controller.snapshot.snapshot.tracks.size,
        )
    }

    private suspend fun QaStudio.assertArrowsNudgeBaseLayout(route: String) {
        val index = animatic.currentIndex
        val playhead = controller.playheadMs
        val selectedTrack = controller.selection
        val before = baseState()
        assertTrue(elementController.editAllBuilds, "$route: All builds is the default scope")

        automator.pressKey(KeyEvent.VK_RIGHT)
        settle()
        val input = inputFor(window)
        input.keyPress(KeyEvent.VK_SHIFT)
        try {
            input.keyPress(KeyEvent.VK_RIGHT)
            input.keyRelease(KeyEvent.VK_RIGHT)
        } finally {
            input.keyRelease(KeyEvent.VK_SHIFT)
        }
        settle()
        automator.pressKey(KeyEvent.VK_DOWN)
        settle()

        val after = baseState()
        assertEquals(before.x + 11.0, after.x, "$route: → then ⇧→ nudge the base frame by 1 + 10")
        assertEquals(before.y + 1.0, after.y, "$route: ↓ nudges the base frame by 1")
        assertEquals(before.changes, after.changes, "$route: a nudge inside a build creates no per-build change")
        assertEquals(before.trackCount, after.trackCount, "$route: a nudge adds no timeline bar")
        assertEquals(index, animatic.currentIndex, "$route: the arrows do not step the deck")
        assertEquals(playhead, controller.playheadMs, "$route: the arrows do not move the playhead")
        assertEquals(selectedTrack, controller.selection, "$route: the arrows do not walk the timeline's tracks")
    }

    private companion object {
        const val EYEBROW = "s1:eyebrow"
    }
}
