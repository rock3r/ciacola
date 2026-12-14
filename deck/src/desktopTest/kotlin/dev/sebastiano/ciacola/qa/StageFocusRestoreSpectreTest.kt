package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.withFrameNanos
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.withTimeout
import org.junit.Rule

/**
 * Presenting keys must keep working after closing Studio or dismissing a review popup:
 * keyboard focus must return cleanly to the stage.
 */
class StageFocusRestoreSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun arrowsStillPresentAfterInteractingWithStudioAndClosingIt(): Unit = runSpectreTest(timeout = 120.seconds) {
        val studio = qa.launchStudio(worker = "fix-stage")
        with(studio) {
            openTimeline()
            restOnBeat(sceneIndex = 0, frameIndex = 0)

            // Click a track row and zoom buttons inside Studio, then enter Present mode -> stage arrows must work!
            val firstTrackId = controller.snapshot.snapshot.tracks.first().trackId
            automator.click(automator.waitForNode(tag = "ciacola-doc-track-row-$firstTrackId", timeout = 5.seconds))
            settle()
            automator.click(automator.waitForNode(tag = "ciacola-doc-timeline-zoom-in", timeout = 5.seconds))
            settle()
            automator.click(automator.waitForNode(tag = "ciacola-app-bar-mode-present", timeout = 5.seconds))
            automator.waitUntil(description = "studio closed in Present mode", timeout = 5.seconds) { !timelineWindow.authoringActive }
            // Keys go to the element that has the keyboard: wait until Present hands it to the stage.
            awaitStageKeyboard("Present hands the keyboard to the stage")

            automator.pressKey(KeyEvent.VK_RIGHT)
            automator.waitUntil(description = "→ after closing Studio reaches (0, 1)", timeout = 5.seconds) {
                animatic.currentIndex == Storyboard.Index(0, 1)
            }
            automator.pressKey(KeyEvent.VK_RIGHT)
            automator.waitUntil(description = "→ reaches (0, 2)", timeout = 5.seconds) {
                animatic.currentIndex == Storyboard.Index(0, 2)
            }
        }
    }

    /**
     * A clicker cannot click (#327): with keyboard focus in an inspector field, its F5 must start
     * presenting and its Page Down must then step the deck, never land in the text field.
     */
    @Test
    fun clickerKeysWorkWhileAnInspectorFieldHasFocus(): Unit = runSpectreTest(timeout = 120.seconds) {
        val studio = qa.launchStudio(worker = "fix-stage")
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi {
                studioWorkspace.activeTab = StudioInspectorTab.Design
                elementController.selectNode("s1:eyebrow")
            }
            settle()
            automator.click(automator.waitForNode(tag = "ciacola-scrub-input-ciacola-doc-frame-x", timeout = 5.seconds))
            automator.waitUntil(description = "the X field holds the keyboard", timeout = 5.seconds) {
                textInputTracker.hasFocusedTextInput
            }

            automator.pressKey(KeyEvent.VK_F5)
            automator.waitUntil(description = "F5 from the X field starts presenting", timeout = 5.seconds) {
                studioWorkspace.mode == StudioMode.Present
            }
            awaitStageKeyboard("Present hands the keyboard to the stage")
            automator.pressKey(KeyEvent.VK_PAGE_DOWN)
            automator.waitUntil(description = "Page Down then steps one build step", timeout = 5.seconds) {
                animatic.currentIndex == Storyboard.Index(0, 1)
            }

            val input = inputFor(window)
            input.keyPress(KeyEvent.VK_SHIFT)
            try {
                input.keyPress(KeyEvent.VK_F5)
                input.keyRelease(KeyEvent.VK_F5)
            } finally {
                input.keyRelease(KeyEvent.VK_SHIFT)
            }
            automator.waitUntil(description = "Shift+F5 stops presenting", timeout = 5.seconds) {
                studioWorkspace.mode == StudioMode.Edit
            }
            awaitStageKeyboard("the stage has the keyboard again")
            // Esc stopping the show is covered by ClickerKeysTest.
        }
    }

    @Test
    fun arrowsAndEscWorkAfterDismissingTheReviewComposer(): Unit = runSpectreTest(timeout = 120.seconds) {
        val studio = qa.launchStudio(worker = "fix-stage")
        with(studio) {
            automator.click(automator.waitForNode(tag = "ciacola-app-bar-mode-review", timeout = 10.seconds))
            automator.waitUntil(description = "inspect on", timeout = 5.seconds) { review.inspectModeEnabled }
            settle()
            automator.click(automator.waitForNode(tag = "ciacola-review-stage", timeout = 5.seconds))
            automator.waitForNode(tag = "ciacola-review-note-input", timeout = 5.seconds)
            automator.waitUntil(description = "composer focused", timeout = 5.seconds) {
                automator.findOneByTestTag("ciacola-review-note-input")?.isFocused == true
            }
            automator.pressKey(KeyEvent.VK_ESCAPE)
            automator.waitUntil(description = "composer closed", timeout = 5.seconds) { review.pendingSelection == null }
            onUi { review.inspectModeEnabled = false }
            automator.waitUntil(description = "inspect off", timeout = 5.seconds) { !review.inspectModeEnabled }
            awaitStageKeyboard("the stage has the keyboard again")

            val before = animatic.currentIndex
            automator.pressKey(KeyEvent.VK_RIGHT)
            automator.waitUntil(description = "→ after closing the composer advances (still $before)", timeout = 5.seconds) {
                animatic.currentIndex != before
            }
            // Esc must still reach the Escape chain (it must not be swallowed forever). In Review, Esc
            // leaves for Edit (#513). Studio opens the Overview from the App Bar, not with Esc.
            assertEquals(StudioMode.Review, studioWorkspace.mode, "still in Review before Esc")
            automator.pressKey(KeyEvent.VK_ESCAPE)
            automator.waitUntil(description = "Esc leaves Review after the composer was dismissed", timeout = 5.seconds) {
                studioWorkspace.mode == StudioMode.Edit
            }
            assertFalse(studioWorkspace.overview.isVisible, "Esc outside full screen does not open the Overview")

            // The Overview opens from the App Bar. StudioEscapeHierarchyTest covers Esc closing it.
            automator.click(automator.waitForNode(tag = "ciacola-app-bar-overview", timeout = 5.seconds))
            automator.waitUntil(description = "the App Bar opens the Overview", timeout = 5.seconds) {
                automator.findByText("FOUNDATION / PROVISIONAL", true).size > 1
            }
        }
    }

    /**
     * Right after a mode change Studio gives the keyboard back to the stage when the layout takes it.
     * Tab moves it on purpose: the control it reaches must keep it, so arrows drive that control
     * instead of nudging the stage.
     */
    @Test
    fun tabToAnAuthoringControlRightAfterAModeChangeKeepsFocusThere(): Unit = runSpectreTest(timeout = 120.seconds) {
        val studio = qa.launchStudio(worker = "fix-stage")
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            onUi { studioWorkspace.switchMode(StudioMode.Review) }
            automator.waitUntil(description = "Review mode", timeout = 5.seconds) { studioWorkspace.mode == StudioMode.Review }
            onUi { studioWorkspace.switchMode(StudioMode.Edit) }
            awaitStageKeyboard("Edit hands the keyboard to the stage")

            automator.pressKey(KeyEvent.VK_TAB)
            automator.waitUntil(description = "Tab moves the keyboard to an authoring control", timeout = 5.seconds) {
                timelineWindow.focusOnAuthoringControl
            }
            // Watch past the end of Studio's recovery window: the stage must never take it back.
            onUi {
                val until = System.nanoTime() + STAGE_RECOVERY_WATCH.inWholeNanoseconds
                while (System.nanoTime() < until) {
                    withFrameNanos { }
                    check(!review.stageHasFocus && timelineWindow.focusOnAuthoringControl) {
                        "the stage took the keyboard back from the control Tab reached"
                    }
                }
            }
        }
    }

    /**
     * Waits until the stage holds the keyboard for [STAGE_KEYBOARD_HELD_FRAMES] frames in a row. After a
     * mode change or a closed popup, focus can reach the stage and leave it again for a few frames,
     * while Studio gives it back whenever it loses it (StudioWorkspaceAuthoring). A key sent in that
     * window has no recipient.
     */
    private suspend fun QaStudio.awaitStageKeyboard(description: String) {
        automator.waitUntil(description = description, timeout = 5.seconds) { review.stageHasFocus }
        onUi {
            withTimeout(5.seconds) {
                var held = 0
                while (held < STAGE_KEYBOARD_HELD_FRAMES) {
                    withFrameNanos { }
                    held = if (review.stageHasFocus) held + 1 else 0
                }
            }
        }
    }

    private companion object {
        const val STAGE_KEYBOARD_HELD_FRAMES = 3

        /** Longer than Studio's two-second recovery window after a mode change. */
        val STAGE_RECOVERY_WATCH = 3.seconds
    }
}
