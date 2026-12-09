package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * With the Presenter View open, the review composer (agent feedback) still opens from the real
 * keyboard in Edit mode (`⌥⌘M`, Ask Agent) and in Review mode (a stage click). In Present mode it stays closed.
 */
class AskAgentWithPresenterViewSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun theComposerOpensWithThePresenterViewOpenUntilPresenting(): Unit = runSpectreTest(timeout = 180.seconds) {
        // A small Presenter View below the stage: real clicks on the stage must reach the Story window.
        val studio = qa.launchStudio(
            worker = "ask-agent-presenter-view",
            presenterWindowSize = DpSize(420.dp, 240.dp),
            presenterWindowPosition = WindowPosition(80.dp, 720.dp),
        )
        with(studio) {
            openTimeline()
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            val presenter = openPresenterWindow()
            assertEquals(StudioMode.Edit, studioWorkspace.mode)
            assertTrue(studioWorkspace.isAudiencePresenting, "the open Presenter View still pauses background work")
            assertFalse(studioWorkspace.isStageShownToAudience)

            suspend fun pressAskAgent() {
                onUi { review.stageFocusRequester.requestFocus() }
                automator.waitUntil(description = "the stage holds the keyboard", timeout = 5.seconds) { review.stageHasFocus }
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
            }

            suspend fun closeComposer() {
                awaitComposerFocus()
                // Closing is not under test; keys typed into a popup do not always reach it here.
                onUi { review.dismissActivePopups() }
                automator.waitUntil(description = "the composer closes", timeout = 5.seconds) { review.pendingSelection == null }
                settle()
            }

            // Edit mode: Ask Agent about the selected element.
            onUi { elementController.selectNode(EYEBROW) }
            settle()
            pressAskAgent()
            automator.waitUntil(description = "Ask Agent opens the composer in Edit mode", timeout = 5.seconds) {
                review.pendingSelection?.target?.nodeId == EYEBROW
            }
            automator.waitForNode(tag = "ciacola-review-composer-popup", timeout = 5.seconds)
            settle()
            saveScreenshot("ask-agent-presenter-view-1-edit-composer.png")
            saveScreenshot("ask-agent-presenter-view-2-presenter-window.png", targetWindow = presenter)
            closeComposer()

            // Review mode: a click on the stage opens the composer. (A click, not `C` / `⌘M`: with the
            // Presenter View open, Spectre sends keys to that window, and the pin keys live on the stage.
            // Ask Agent is bound in every Studio window, so `⌥⌘M` above works from either.)
            onUi { studioWorkspace.switchMode(StudioMode.Review) }
            settle()
            assertTrue(review.inspectModeEnabled, "Review mode turns on review inspect")
            val stage: Rectangle = checkNotNull(automator.waitForNode(tag = "ciacola-review-stage", timeout = 10.seconds).boundsOnScreen)
            awtClick(Point(stage.x + stage.width / 3, stage.y + stage.height * 15 / 100))
            automator.waitUntil(description = "a stage click opens the composer in Review mode", timeout = 5.seconds) {
                review.pendingSelection != null
            }
            automator.waitForNode(tag = "ciacola-review-composer-popup", timeout = 5.seconds)
            settle()
            saveScreenshot("ask-agent-presenter-view-3-review-composer.png")
            closeComposer()

            // Present mode with the Presenter View still open: no composer.
            onUi { studioWorkspace.switchMode(StudioMode.Present) }
            settle()
            assertTrue(studioWorkspace.isStageShownToAudience)
            pressAskAgent()
            delay(1_000)
            settle()
            assertNull(review.pendingSelection, "no composer while presenting")
            assertNull(automator.findOneByTestTag("ciacola-review-composer-popup"), "no composer popup while presenting")
            saveScreenshot("ask-agent-presenter-view-4-present-no-composer.png")

            onUi { studioWorkspace.switchMode(StudioMode.Edit) }
            settle()
            closePresenterWindow()
        }
    }

    private companion object {
        const val EYEBROW = "s1:eyebrow"
    }
}
