package dev.sebastiano.ciacola.studio.warmup

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Real-window checks of the presentation warm-up: the notice appears when presenting starts,
 * Pause holds the run, Present now (button, Esc or the Next key) uncovers the stage on the beat
 * where presenting started, and slide navigation works normally afterwards.
 */
class PresentationWarmUpSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun QaStudio.phase(): WarmUpPhase = warmUpController.phase

    private fun QaStudio.completedUnits(): Int = warmUpController.progress?.completedUnits ?: 0

    @Test
    fun pauseResumeThenEscPresentsNowAndNavigationWorks(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            deckId = DeckCatalog.FOUNDATION_ID,
            timelineDocked = true,
            worker = "warmup-pause-esc",
            presentationWarmUp = true,
        )
        with(studio) {
            enterPresent()
            assertTrue(warmUpController.isCovering, "the notice covers the stage while warming up")
            val start = Storyboard.Index(0, 0)
            assertEquals(start, warmUpController.startIndex)

            automator.click(automator.waitForNode(tag = "ciacola-warmup-pause", timeout = 5.seconds))
            automator.waitUntil(description = "Pause holds the run", timeout = 5.seconds) {
                phase() == WarmUpPhase.Paused
            }
            // A unit that was mid-way when Pause landed may still finish; after that, nothing moves.
            delay(500)
            val heldAt = completedUnits()
            delay(800)
            assertEquals(heldAt, completedUnits(), "no unit is drawn while paused")
            assertTrue(automator.findByText("Paused at", false).isNotEmpty(), "the status says the run is paused")

            automator.click(automator.waitForNode(tag = "ciacola-warmup-pause", timeout = 5.seconds))
            automator.waitUntil(description = "Resume restarts the run", timeout = 5.seconds) {
                completedUnits() > heldAt
            }
            assertEquals(WarmUpPhase.Running, phase(), "the run is still going (${completedUnits()}/${warmUpController.plan.size})")

            automator.pressKey(KeyEvent.VK_ESCAPE)
            automator.waitUntil(description = "Esc presents now", timeout = 5.seconds) {
                !warmUpController.isCovering
            }
            assertEquals(WarmUpPhase.Stopped, phase())
            settle()
            assertTrue(automator.findOneByTestTag("ciacola-warmup-notice") == null, "the notice is gone")
            assertEquals(StudioMode.Present, studioWorkspace.mode, "Esc in the notice does not leave presenting")
            assertEquals(start, animatic.presentedIndex, "the stage shows the beat where presenting started")

            assertNavigationWorks(start)
        }
    }

    @Test
    fun presentNowButtonStopsAtOnceAndNextKeyDoesNotSkipABeat(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            deckId = DeckCatalog.FOUNDATION_ID,
            timelineDocked = true,
            worker = "warmup-present-now",
            presentationWarmUp = true,
        )
        with(studio) {
            enterPresent()
            val start = Storyboard.Index(0, 0)

            automator.click(automator.waitForNode(tag = "ciacola-warmup-present-now", timeout = 5.seconds))
            automator.waitUntil(description = "Present now uncovers the stage", timeout = 5.seconds) {
                !warmUpController.isCovering
            }
            val stoppedAt = completedUnits()
            settle()
            assertTrue(
                phase() == WarmUpPhase.Stopped || phase() == WarmUpPhase.Finished,
                "the run ends on Present now (was ${phase()})",
            )
            delay(600)
            assertEquals(stoppedAt, completedUnits(), "no unit is drawn after Present now")
            assertEquals(start, animatic.presentedIndex)
            assertEquals(null, automator.findOneByTestTag("ciacola-warmup-notice"))

            assertNavigationWorks(start)
        }
    }

    @Test
    fun nextKeyDuringWarmUpPresentsNowWithoutAdvancing(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            deckId = DeckCatalog.FOUNDATION_ID,
            timelineDocked = true,
            worker = "warmup-next-key",
            presentationWarmUp = true,
        )
        with(studio) {
            enterPresent()
            val start = Storyboard.Index(0, 0)
            assertTrue(warmUpController.isCovering, "the run is still going (${completedUnits()}/${warmUpController.plan.size})")
            automator.pressKey(KeyEvent.VK_RIGHT)
            automator.waitUntil(description = "Next presents now", timeout = 5.seconds) {
                !warmUpController.isCovering
            }
            assertEquals(WarmUpPhase.Stopped, phase())
            settle()
            assertEquals(start, animatic.presentedIndex, "the Next key that ends the warm-up does not advance")
            assertNavigationWorks(start)
        }
    }

    @Test
    fun presentingMidScrubWarmsUpAndPresentNowKeepsTheScrubbedSpot(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            deckId = DeckCatalog.FOUNDATION_ID,
            timelineDocked = true,
            worker = "warmup-mid-scrub",
            presentationWarmUp = true,
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            // Leave the live animatic half-way between the first two build steps, like a scrub.
            onUi {
                val from = animatic.stateDescriptors.indexOfFirst { it.sceneIndex == 0 && it.frameIndex == 0 }
                animatic.seekToSegment(from, 0.5f)
            }
            settle()
            assertTrue(animatic.currentIndex != animatic.targetIndex, "the stage is between two build steps")

            automator.click(automator.waitForNode(tag = "ciacola-app-bar-mode-present", timeout = 5.seconds))
            automator.waitUntil(description = "the warm-up notice appears", timeout = 10.seconds) {
                automator.findOneByTestTag("ciacola-warmup-notice") != null
            }
            val startCurrent = warmUpController.startIndex
            val startTarget = warmUpController.startTarget
            delay(600)
            assertTrue(warmUpController.isCovering, "a scrubbed start does not end the warm-up (${phase()})")
            assertTrue(completedUnits() > 0, "the run draws units")

            automator.click(automator.waitForNode(tag = "ciacola-warmup-present-now", timeout = 5.seconds))
            automator.waitUntil(description = "Present now uncovers the stage", timeout = 5.seconds) {
                !warmUpController.isCovering
            }
            settle()
            assertEquals(WarmUpPhase.Stopped, phase())
            assertEquals(startCurrent, animatic.currentIndex, "Present now does not snap back a build step")
            assertEquals(startTarget, animatic.targetIndex)
        }
    }

    /** Rests on the first beat in Studio, then presents with the app bar's Present button. */
    private suspend fun QaStudio.enterPresent() {
        restOnBeat(sceneIndex = 0, frameIndex = 0)
        assertFalse(warmUpController.isCovering, "no warm-up runs while editing")
        automator.click(automator.waitForNode(tag = "ciacola-app-bar-mode-present", timeout = 5.seconds))
        automator.waitUntil(description = "the warm-up notice appears", timeout = 10.seconds) {
            automator.findOneByTestTag("ciacola-warmup-notice") != null
        }
        assertEquals(StudioMode.Present, studioWorkspace.mode)
    }

    private suspend fun QaStudio.assertNavigationWorks(start: Storyboard.Index) {
        automator.pressKey(KeyEvent.VK_RIGHT)
        automator.waitUntil(
            description = "→ advances from $start (at ${animatic.presentedIndex})",
            timeout = 5.seconds,
        ) { animatic.presentedIndex != start }
        settle()
        automator.pressKey(KeyEvent.VK_LEFT)
        automator.waitUntil(
            description = "← returns to $start (at ${animatic.presentedIndex})",
            timeout = 5.seconds,
        ) { animatic.presentedIndex == start }
        assertFalse(warmUpController.isCovering, "navigation never brings the notice back")
    }
}
