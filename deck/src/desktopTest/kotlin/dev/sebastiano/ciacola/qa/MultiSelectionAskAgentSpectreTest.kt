package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.review.allNodeIds
import dev.sebastiano.ciacola.review.allTargets
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.io.File
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * "Ask Agent…" with two elements selected on the stage opens one composer about both, keeps both
 * selected while the composer is open and after it closes, and queues one comment that carries both.
 */
class MultiSelectionAskAgentSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun askingAboutTwoSelectedElementsKeepsBothSelected(): Unit = runSpectreTest(timeout = 180.seconds) {
        with(qa.launchStudio(worker = "multi-ask-agent")) {
            openTimeline()
            // Build 2 of slide 1: the eyebrow and the prose are both on stage.
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            onUi { studioWorkspace.activeTab = StudioInspectorTab.Design }
            settle()

            val stage: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-doc-stage-direct-edit", timeout = 10.seconds).boundsOnScreen)
            val unitsPerPoint = 1920.0 / stage.width
            fun centerOf(id: String): Point {
                val r = checkNotNull(elementController.nodeStageBounds(id)) { "no stage bounds for $id" }
                return Point(stage.x + (r.center.x / unitsPerPoint).roundToInt(), stage.y + (r.center.y / unitsPerPoint).roundToInt())
            }
            val eyebrow = centerOf(EYEBROW)
            val prose = centerOf(PROSE)
            awtClick(eyebrow)
            settle()
            awtClick(prose, modifierKeys = listOf(KeyEvent.VK_SHIFT))
            settle()
            val both = setOf(EYEBROW, PROSE)
            assertEquals(both, elementController.selectedNodeIds, "Shift-click adds the prose to the selection")
            val primary = elementController.selectedNodeId

            // Right-click an element of the selection: the selection stays, and the menu asks about both.
            awtClick(prose, buttonMask = InputEvent.BUTTON3_DOWN_MASK)
            settle()
            assertEquals(both, elementController.selectedNodeIds, "right-click on a selected element keeps the selection")
            val askItem = automator.allNodes().lastOrNull { it.text == "Ask Agent…" || "Ask Agent…" in it.texts }
                ?: error("no Ask Agent item; texts: " + automator.allNodes().mapNotNull { it.text }.take(80))
            saveScreenshot("multi-ask-agent-1-menu.png")
            automator.click(askItem)

            automator.waitUntil(description = "the composer opens about both elements", timeout = 5.seconds) {
                review.pendingSelection?.additionalTargets?.isNotEmpty() == true
            }
            automator.waitForNode(tag = "ciacola-review-composer-popup", timeout = 5.seconds)
            settle()
            val pending = assertNotNull(review.pendingSelection)
            assertEquals(both, pending.allTargets.mapNotNull { it.nodeId }.toSet())
            assertEquals(primary, pending.target.nodeId, "the primary element stays the comment's target")
            assertTrue(pending.allTargets.all { it.bounds != null }, "both elements are outlined: ${pending.allTargets}")
            assertEquals(both, elementController.selectedNodeIds, "the selection stays while the composer is open")
            assertEquals(primary, elementController.selectedNodeId)
            saveScreenshot("multi-ask-agent-2-composer.png")

            automator.click(automator.waitForNode(tag = "ciacola-review-note-input", timeout = 5.seconds))
            automator.typeText("Align these two on the same left edge")
            automator.waitUntil(description = "note typed", timeout = 5.seconds) {
                automator.findOneByTestTag("ciacola-review-note-input")?.editableText?.contains("left edge") == true
            }
            automator.click(automator.waitForNode(tag = "ciacola-review-queue-button", timeout = 10.seconds))
            automator.waitUntil(description = "the comment is queued", timeout = 10.seconds) {
                reviewStore.comments.any { it.additionalTargets.isNotEmpty() }
            }
            automator.waitUntil(description = "the composer closes", timeout = 5.seconds) { review.pendingSelection == null }
            settle()

            val comment = reviewStore.comments.single { it.additionalTargets.isNotEmpty() }
            assertEquals(both, comment.allNodeIds.toSet(), "the queued comment carries both elements")
            assertEquals(primary, comment.nodeId)
            val shot = assertNotNull(comment.screenshotPath, "a screenshot with both elements outlined")
            assertTrue(File(shot).length() > 0L)
            val prompt = reviewStore.formatAgentMessage(listOf(comment))
            val slideId = checkNotNull(comment.slideId)
            assertTrue("(nodeId=$EYEBROW) at `slides[id=\"$slideId\"].nodes[id=\"$EYEBROW\"]`" in prompt, prompt)
            assertTrue("(nodeId=$PROSE) at `slides[id=\"$slideId\"].nodes[id=\"$PROSE\"]`" in prompt, prompt)

            assertEquals(both, elementController.selectedNodeIds, "the selection stays after the composer closes")
            assertEquals(primary, elementController.selectedNodeId)
            saveScreenshot("multi-ask-agent-3-after-queue.png")
            File(shot).copyTo(File(evidenceDir, "multi-ask-agent-4-attached-screenshot.png"), overwrite = true)

            // The keyboard shortcut asks about the whole selection too; Esc closes the composer.
            onUi { review.stageFocusRequester.requestFocus() }
            settle()
            val input = inputFor(window)
            val primaryKey = if (System.getProperty("os.name").startsWith("Mac")) KeyEvent.VK_META else KeyEvent.VK_CONTROL
            input.keyPress(primaryKey)
            input.keyPress(KeyEvent.VK_ALT)
            try {
                input.keyPress(KeyEvent.VK_M)
                input.keyRelease(KeyEvent.VK_M)
            } finally {
                input.keyRelease(KeyEvent.VK_ALT)
                input.keyRelease(primaryKey)
            }
            automator.waitUntil(description = "the shortcut opens the composer about both", timeout = 5.seconds) {
                review.pendingSelection?.additionalTargets?.isNotEmpty() == true
            }
            awaitComposerFocus()
            automator.pressKey(KeyEvent.VK_ESCAPE)
            automator.waitUntil(description = "Esc closes the composer", timeout = 5.seconds) { review.pendingSelection == null }
            settle()
            assertEquals(both, elementController.selectedNodeIds, "Esc on the composer keeps the selection")

            val panel = openReviewPanel()
            saveScreenshot("multi-ask-agent-5-review-feed.png", targetWindow = panel)
        }
    }

    private companion object {
        const val EYEBROW = "s1:eyebrow"
        const val PROSE = "s1:prose"
    }
}
