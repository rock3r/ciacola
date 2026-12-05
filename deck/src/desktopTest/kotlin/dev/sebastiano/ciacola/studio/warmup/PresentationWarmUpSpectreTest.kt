package dev.sebastiano.ciacola.studio.warmup

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Real-window checks of the background presentation warm-up: it starts when the deck loads in
 * Studio, shows its notice there, holds on Pause, and never shows on stage. Present starts at once,
 * whether the warm-up is finished or not.
 */
class PresentationWarmUpSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun QaStudio.completedUnits(): Int = warmUpController.progress?.completedUnits ?: 0

    @Test
    fun noticeShowsInStudioPauseHoldsAndPresentStartsAtOnceWithoutIt(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            deckId = DeckCatalog.FOUNDATION_ID,
            timelineDocked = true,
            worker = "warmup-studio-notice",
            presentationWarmUp = true,
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            assertTrue(studioWorkspace.mode != StudioMode.Present, "the deck loads in Studio")
            automator.waitUntil(description = "the warm-up starts in Studio", timeout = 15.seconds) {
                warmUpController.phase == WarmUpPhase.Warming && completedUnits() > 0
            }
            automator.waitForNode(tag = "ciacola-warmup-notice", timeout = 5.seconds)
            automator.waitForNode(tag = "ciacola-warmup-status", timeout = 5.seconds)

            automator.click(automator.waitForNode(tag = "ciacola-warmup-pause", timeout = 5.seconds))
            automator.waitUntil(description = "Pause holds the run", timeout = 5.seconds) {
                warmUpController.userPaused
            }
            // A unit that was mid-way when Pause landed may still finish; after that, nothing moves.
            delay(500)
            val heldAt = completedUnits()
            delay(800)
            assertEquals(heldAt, completedUnits(), "no unit is drawn while paused")
            assertTrue(automator.findByText("Paused at", false).isNotEmpty(), "the status says the run is paused")

            automator.click(automator.waitForNode(tag = "ciacola-warmup-pause", timeout = 5.seconds))
            automator.waitUntil(description = "Resume restarts the run", timeout = 10.seconds) {
                completedUnits() > heldAt || warmUpController.phase == WarmUpPhase.Ready
            }

            val start = Storyboard.Index(0, 0)
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            automator.click(automator.waitForNode(tag = "ciacola-app-bar-mode-present", timeout = 5.seconds))
            automator.waitUntil(description = "Present starts", timeout = 5.seconds) {
                studioWorkspace.mode == StudioMode.Present
            }
            settle()
            assertNull(automator.findOneByTestTag("ciacola-warmup-notice"), "no notice on stage")
            assertTrue(warmUpController.presenting, "the warm-up knows it is presenting")
            val presentingAt = completedUnits()
            delay(800)
            assertEquals(presentingAt, completedUnits(), "no unit is drawn while presenting")

            assertNavigationWorks(start)
            assertNull(automator.findOneByTestTag("ciacola-warmup-notice"), "navigation never brings the notice")
        }
    }

    @Test
    fun wholeDeckWarmsUpInStudioThenPresentShowsNoNotice(): Unit = runSpectreTest(timeout = 240.seconds) {
        val studio = qa.launchStudio(
            deckId = DeckCatalog.FOUNDATION_ID,
            timelineDocked = true,
            worker = "warmup-ready",
            presentationWarmUp = true,
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            automator.waitUntil(description = "the whole deck is warmed up", timeout = 180.seconds) {
                warmUpController.phase == WarmUpPhase.Ready
            }
            automator.waitForNode(tag = "ciacola-warmup-ready", timeout = 5.seconds)
            assertTrue(warmUpController.pending.isEmpty())
            assertEquals(100, warmUpController.progress?.percent)

            automator.click(automator.waitForNode(tag = "ciacola-app-bar-mode-present", timeout = 5.seconds))
            automator.waitUntil(description = "Present starts", timeout = 5.seconds) {
                studioWorkspace.mode == StudioMode.Present
            }
            settle()
            assertNull(automator.findOneByTestTag("ciacola-warmup-notice"), "no notice on stage")
            assertNull(automator.findOneByTestTag("ciacola-warmup-ready"), "no ready text on stage")
            assertNavigationWorks(Storyboard.Index(0, 0))
        }
    }

    @Test
    fun selectingAndDraggingAStageElementWorksDuringTheWarmUp(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            deckId = DeckCatalog.FOUNDATION_ID,
            timelineDocked = true,
            worker = "warmup-select-drag",
            presentationWarmUp = true,
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            // Let the warm-up draw the displayed slide and move on to the next ones, as it does in use.
            automator.waitUntil(description = "the warm-up draws past the displayed slide", timeout = 20.seconds) {
                completedUnits() >= 4 || warmUpController.phase == WarmUpPhase.Ready
            }
            val eyebrowId = "s1:eyebrow"
            assertTrue(stageInspectionRegistry.nodes.containsKey(eyebrowId), "the live stage still owns its nodes")
            val boundsBefore = checkNotNull(stageInspectionRegistry.liveStageBoundsOf(eyebrowId))

            automator.click(checkNotNull(automator.findOneByTestTag("ciacola-studio-tab-design")))
            settle()
            val eyebrow = stageText("FOUNDATION / PROVISIONAL", exact = true)
            automator.click(eyebrow)
            settle()
            assertEquals(eyebrowId, elementController.selectedNodeId, "a click on the stage selects the element")

            val from = eyebrow.centerOnScreen
            awtDrag(from, Point(from.x + 80, from.y + 40), steps = 16)
            settle()
            assertTrue(store.canUndo, "the drag moved the element")
            assertEquals(eyebrowId, elementController.selectedNodeId, "the element stays selected")
            val boundsAfter = checkNotNull(stageInspectionRegistry.liveStageBoundsOf(eyebrowId))
            assertTrue(
                boundsAfter.left > boundsBefore.left && boundsAfter.top > boundsBefore.top,
                "the live bounds follow the drag ($boundsBefore -> $boundsAfter)",
            )
        }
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
    }
}
