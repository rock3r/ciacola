package dev.sebastiano.ciacola.qa

import androidx.compose.ui.awt.ComposeWindow
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Frame
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/** "Set Agent…" and the HUD's "Open Panel" in the Story window, with the Review window already open behind it. */
class SetAgentReviewWindowSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun `Set agent brings an open Review window to the front with the keyboard, also when minimized`(): Unit =
        runSpectreTest(timeout = 120.seconds) {
            with(qa.launchStudio(worker = "set-agent-front")) {
                val panel = openReviewPanel()
                focusStory(panel)
                onUi { reviewWindow.openForAgentConfiguration() }
                awaitKeyboard(panel)

                onUi { panel.extendedState = Frame.ICONIFIED }
                automator.waitUntil(description = "Review window minimized", timeout = 10.seconds) { panel.isMinimized }
                focusStory(panel)
                onUi { reviewWindow.openForAgentConfiguration() }
                awaitKeyboard(panel)
                assertFalse(panel.isMinimized, "the Review window is open again")
                automator.waitUntil(description = "Conversation ID field focused", timeout = 10.seconds) {
                    automator.findOneByTestTag("ciacola-review-panel-conv-id-input")?.isFocused == true
                }
            }
        }

    @Test
    fun `Open panel brings an open Review window to the front with the keyboard`(): Unit =
        runSpectreTest(timeout = 120.seconds) {
            // Without a conversation, the button opens the agent settings instead.
            System.setProperty("ciacola.conversationId", "qa-conversation")
            try {
                with(qa.launchStudio(worker = "open-panel-front")) {
                    settle()
                    assertTrue(reviewStore.effectiveConversationId().isNotBlank())
                    automator.click(automator.waitForNode(tag = "ciacola-app-bar-mode-review", timeout = 10.seconds))
                    automator.waitForNode(tag = "ciacola-review-mode-hud", timeout = 5.seconds)
                    val panel = openReviewPanel()
                    // Away from the button at the top of the stage: a click on the panel itself would focus it too.
                    onUi { panel.setLocation(window.x + 40, window.y + window.height / 2) }
                    settle()
                    focusStory(panel)
                    val button = automator.waitForNode(tag = "ciacola-review-mode-open-panel", timeout = 5.seconds)
                    assertTrue(button.boundsOnScreen.maxY < panel.y, "the panel does not cover the button")
                    automator.click(button)
                    awaitKeyboard(panel)
                }
            } finally {
                System.clearProperty("ciacola.conversationId")
            }
        }

    @Test
    fun `Set agent leaves the Review window behind while presenting`(): Unit = runSpectreTest(timeout = 120.seconds) {
        with(qa.launchStudio(worker = "set-agent-presenting")) {
            settle()
            // The stage may keep moving while presenting, so this waits for each state, not for an idle UI.
            onUi { studioWorkspace.switchMode(StudioMode.Present) }
            onUi { reviewWindow.visible = true }
            automator.waitUntil(description = "Review window showing", timeout = 10.seconds) { reviewPanelWindow?.isShowing == true }
            val panel = checkNotNull(reviewPanelWindow)
            focusStory(panel)
            assertTrue(studioWorkspace.isStageShownToAudience, "still presenting")
            onUi { reviewWindow.openForAgentConfiguration() }
            delay(1_000)
            assertTrue(window.isFocused, "the slide keeps the keyboard")
            assertFalse(panel.isFocused)
        }
    }

    private val ComposeWindow.isMinimized: Boolean get() = extendedState and Frame.ICONIFIED != 0

    private suspend fun QaStudio.focusStory(panel: ComposeWindow) {
        automator.focusWindow(automator.waitForNode(tag = "ciacola-review-stage", timeout = 10.seconds))
        automator.waitUntil(description = "Story window focused", timeout = 10.seconds) { window.isFocused && !panel.isFocused }
    }

    private suspend fun QaStudio.awaitKeyboard(panel: ComposeWindow) =
        automator.waitUntil(description = "Review window focused", timeout = 10.seconds) { panel.isFocused }
}
