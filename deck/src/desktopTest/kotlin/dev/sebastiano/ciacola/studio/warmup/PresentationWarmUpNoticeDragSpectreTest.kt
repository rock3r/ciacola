package dev.sebastiano.ciacola.studio.warmup

import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.studio.bindWarmUpNoticePersistence
import dev.sebastiano.ciacola.studio.loadPersistedWarmUpNoticePosition
import dev.sebastiano.spectre.core.AutomatorNode
import java.awt.Point
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.jetbrains.jewel.foundation.JewelFlags
import org.junit.Rule

/**
 * Real-window checks of the warm-up notice: it starts in the bottom-right corner of the stage, moves
 * by its title, stays inside the window when dragged past an edge or when the window shrinks, saves where it is,
 * and goes back to the corner on a double-click. Moving it never pauses, resumes or restarts the
 * warm-up. The screenshots show the notice next to a real Jewel popup, the effect browser.
 */
class PresentationWarmUpNoticeDragSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun QaStudio.completedUnits(): Int = warmUpController.progress?.completedUnits ?: 0

    private fun QaStudio.notice(): AutomatorNode = checkNotNull(automator.findOneByTestTag("ciacola-warmup-notice"))

    private fun QaStudio.handle(): AutomatorNode =
        checkNotNull(automator.findOneByTestTag("ciacola-warmup-drag-handle"))

    @Test
    fun theNoticeMovesByItsTitleStaysInsideAndResetsOnDoubleClick(): Unit = runSpectreTestWithStudio { studio ->
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            automator.waitUntil(description = "the warm-up starts in Studio", timeout = 15.seconds) {
                warmUpController.phase == WarmUpPhase.Warming && completedUnits() > 0
            }
            // A long plan, held by Pause, keeps the notice on screen in its warming state.
            onUi {
                bindWarmUpNoticePersistence(studioWorkspace, storyboardDir)
                val plan = PresentationWarmUpPlanner.plan(animatic.stateDescriptors)
                warmUpController.reset()
                warmUpController.schedule((0 until 8).flatMap { copy -> plan.map { it.copy(key = copy to it.key) } })
            }
            automator.click(automator.waitForNode(tag = "ciacola-warmup-pause", timeout = 10.seconds))
            automator.waitUntil(description = "Pause holds the run", timeout = 5.seconds) { warmUpController.userPaused }
            settle()
            val scale = pixelScale()
            val margin = (WARM_UP_NOTICE_MARGIN.value * scale).roundToInt()
            val windowWidth = onUi { (window.contentPane.width * scale).roundToInt() }

            // Default place: the bottom-right corner of the stage, at the margin, clear of the inspector (#508).
            val start = notice().boundsInWindow
            val stage = checkNotNull(automator.findOneByTestTag("ciacola-preview-viewport")).boundsInWindow
            assertTrue(stage.right < windowWidth - 100, "the inspector is open beside the stage ($stage)")
            assertNear(stage.right - margin, start.right, "the notice starts at the stage's right margin")
            assertNear(stage.bottom - margin, start.bottom, "the notice starts at the stage's bottom margin")
            assertEquals(WarmUpNoticePosition.Default, studioWorkspace.warmUpNoticePosition)
            val default = saveScreenshot("warmup-notice-default.png")
            saveCloseUp(default, start, scale, "warmup-notice-frame-closeup.png")

            // Drag it by its title far past the top-left corner: it stops at the margin.
            val unitsBefore = completedUnits()
            val from = handle().centerOnScreen
            val windowOrigin = onUi { window.locationOnScreen }
            awtDrag(from, Point(windowOrigin.x + 2, windowOrigin.y + 2), steps = 24)
            settle()
            assertEquals(WarmUpNoticePosition(0f, 0f), studioWorkspace.warmUpNoticePosition, "dragged to the corner")
            val moved = notice().boundsInWindow
            assertNear(margin.toFloat(), moved.left, "the notice stops at the left margin")
            assertTrue(moved.top < start.top - 100, "the notice moved up ($start -> $moved)")
            assertTrue(moved.top >= margin, "the notice stays below the top of its area ($moved)")
            assertEquals(WarmUpNoticePosition(0f, 0f), loadPersistedWarmUpNoticePosition(storyboardDir), "saved")
            assertTrue(warmUpController.userPaused, "the drag does not resume the warm-up")
            assertEquals(WarmUpPhase.Warming, warmUpController.phase, "the drag does not restart the warm-up")
            assertEquals(unitsBefore, completedUnits(), "the drag does not draw or drop units")
            saveScreenshot("warmup-notice-moved.png")

            // Drag it back towards the bottom-right, then shrink the window: it stays fully inside.
            awtDrag(handle().centerOnScreen, Point(windowOrigin.x + 4_000, windowOrigin.y + 4_000), steps = 24)
            settle()
            assertEquals(WarmUpNoticePosition.Default, studioWorkspace.warmUpNoticePosition, "clamped to the corner")
            val bounds = onUi { window.bounds }
            onUi { window.setSize(bounds.width - 300, bounds.height - 200) }
            settle()
            val shrunkWidth = onUi { (window.contentPane.width * scale).roundToInt() }
            val shrunkHeight = onUi { (window.contentPane.height * scale).roundToInt() }
            val inShrunk = notice().boundsInWindow
            assertTrue(
                inShrunk.left >= margin - 1 && inShrunk.right <= shrunkWidth - margin + 1 &&
                    inShrunk.bottom <= shrunkHeight - margin + 1,
                "the notice stays inside the smaller window ($inShrunk in $shrunkWidth x $shrunkHeight)",
            )
            saveScreenshot("warmup-notice-window-shrunk.png")
            onUi { window.bounds = bounds }
            settle()

            // Move it away, then double-click the title: it goes back to the corner, and that is saved.
            awtDrag(handle().centerOnScreen, Point(windowOrigin.x + 2, windowOrigin.y + 2), steps = 24)
            settle()
            assertEquals(WarmUpNoticePosition(0f, 0f), studioWorkspace.warmUpNoticePosition)
            val title = handle().centerOnScreen
            awtClick(title)
            awtClick(title)
            settle()
            assertEquals(WarmUpNoticePosition.Default, studioWorkspace.warmUpNoticePosition, "reset on double-click")
            assertEquals(WarmUpNoticePosition.Default, loadPersistedWarmUpNoticePosition(storyboardDir), "reset saved")
            val reset = notice().boundsInWindow
            assertNear(start.right, reset.right, "back at the right margin")
            assertNear(start.bottom, reset.bottom, "back at the bottom margin")
            saveScreenshot("warmup-notice-reset.png")

            // Next to a real Jewel popup: the effect browser, drawn in the window for the comparison.
            val previousRenderer = JewelFlags.useCustomPopupRenderer
            try {
                JewelFlags.useCustomPopupRenderer = false
                automator.click(checkNotNull(automator.findOneByTestTag("ciacola-studio-tab-design")))
                settle()
                onUi {
                    elementController.selectNode("s1:eyebrow")
                    studioWorkspace.openAddAnimationForNode("s1:eyebrow")
                }
                automator.waitForNode(tag = "ciacola-animate-add-menu", timeout = 10.seconds)
                settle()
                val withPopup = saveScreenshot("warmup-notice-next-to-effect-browser.png")
                val popup = checkNotNull(automator.findOneByTestTag("ciacola-animate-add-menu")).boundsInWindow
                saveCloseUp(withPopup, popup, scale, "effect-browser-frame-closeup.png")
                // Esc closes it. Under Gradle the test app is never the active app, so no window has
                // the keyboard, and here the popup is drawn inside the window: Spectre's own key press
                // then finds no recipient. `input` sends the key to the window's canvas instead, as
                // macOS does for the key window, and Compose hands it to the popup.
                input.tap(KeyEvent.VK_ESCAPE)
                automator.waitUntil(description = "Esc closes the effect browser", timeout = 5.seconds) {
                    automator.findByTestTag("ciacola-animate-add-menu").isEmpty()
                }
                settle()
            } finally {
                JewelFlags.useCustomPopupRenderer = previousRenderer
            }
        }
    }

    private fun runSpectreTestWithStudio(block: suspend (QaStudio) -> Unit) =
        dev.sebastiano.spectre.testing.runSpectreTest(timeout = 180.seconds) {
            block(
                qa.launchStudio(
                    deckId = DeckCatalog.FOUNDATION_ID,
                    timelineDocked = true,
                    worker = "warmup-notice-drag",
                    presentationWarmUp = true,
                ),
            )
        }

    /** Saves the bottom-right corner of [bounds] from [shot], with room around it for the shadow. */
    private fun saveCloseUp(shot: File, bounds: androidx.compose.ui.geometry.Rect, scale: Double, name: String) {
        val image = ImageIO.read(shot)
        val pad = (24 * scale).roundToInt()
        val size = (140 * scale).roundToInt()
        val right = (bounds.right.roundToInt() + pad).coerceAtMost(image.width)
        val bottom = (bounds.bottom.roundToInt() + pad).coerceAtMost(image.height)
        val left = (right - size - pad).coerceAtLeast(0)
        val top = (bottom - size - pad).coerceAtLeast(0)
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", File(shot.parentFile, name))
    }

    private fun assertNear(expected: Float, actual: Float, message: String) {
        assertTrue(abs(expected - actual) <= 2f, "$message: expected $expected, got $actual")
    }
}
