package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Review mode in a real Studio window (#197): it opens with a HUD on the stage, a click on the HUD
 * never starts a comment, and `F3` enters and leaves Review mode.
 */
class ReviewModeHudSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun reviewModeShowsItsHudAndF3TogglesTheMode(): Unit = runSpectreTest(timeout = 120.seconds) {
        val studio = qa.launchStudio(worker = "review-mode-hud")
        with(studio) {
            settle()
            assertNull(automator.findOneByTestTag("ciacola-review-mode-hud"), "Edit mode shows no review HUD")

            automator.click(automator.waitForNode(tag = "ciacola-app-bar-mode-review", timeout = 10.seconds))
            automator.waitForNode(tag = "ciacola-review-mode-hud", timeout = 5.seconds)
            automator.waitForNode(tag = "ciacola-review-mode-hint", timeout = 5.seconds)
            assertTrue(review.inspectModeEnabled, "Review mode is click-to-comment")

            // The HUD sits over the stage, but a click on it is a click on the HUD.
            onUi { reviewWindow.visible = false }
            automator.click(automator.waitForNode(tag = "ciacola-review-mode-open-panel", timeout = 5.seconds))
            automator.waitUntil(description = "Open panel shows the Review panel", timeout = 5.seconds) {
                reviewWindow.visible
            }
            assertNull(review.pendingSelection, "A click on the HUD must not start a comment")

            settle()
            automator.pressKey(KeyEvent.VK_F3)
            automator.waitUntil(description = "F3 leaves Review mode", timeout = 5.seconds) {
                studioWorkspace.mode == StudioMode.Edit
            }
            assertEquals(false, review.inspectModeEnabled, "Edit mode never keeps a hidden inspect state")
            automator.waitUntil(description = "HUD gone in Edit", timeout = 5.seconds) {
                automator.findOneByTestTag("ciacola-review-mode-hud") == null
            }

            automator.pressKey(KeyEvent.VK_F3)
            automator.waitUntil(description = "F3 enters Review mode", timeout = 5.seconds) {
                studioWorkspace.mode == StudioMode.Review
            }
            automator.waitForNode(tag = "ciacola-review-mode-hud", timeout = 5.seconds)
        }
    }
}
