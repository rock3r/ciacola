package dev.sebastiano.ciacola.presenter

import androidx.compose.ui.awt.ComposeDialog
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.window.WindowPlacement
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.qa.SyntheticInput
import dev.sebastiano.ciacola.qa.defaultSpectreCaptureDir
import dev.sebastiano.ciacola.qa.runOnEdt
import dev.sebastiano.ciacola.qa.runOnEdtWithin
import dev.sebastiano.ciacola.qa.screenshot
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.Window
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.runners.MethodSorters

/**
 * The Quick Slide Jump opens in a native dialog window, not inside the window it is opened from.
 *
 * From the Story window and from the Presenter window, the keymap's Jump to Slide chord opens a dialog
 * that window owns, centred over it. Typing filters the slides, `Enter` jumps and closes the dialog,
 * and the opening window gets the keyboard back. `Esc` closes it without jumping. The last test does
 * the same while the slides are full screen, as when presenting (on a second display when there is
 * one). The tests run in name order so the full-screen one runs last.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class QuickSlideJumpDialogSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun fromTheStoryWindowTheJumpIsANativeDialogThatJumpsAndGivesTheStageTheKeyboardBack(): Unit =
        runSpectreTest(timeout = 120.seconds) {
            val studio = qa.launchStudio(deckId = DeckCatalog.FOUNDATION_ID, timelineDocked = false, worker = "jump-story")
            with(studio) {
                settle()
                assertTrue(presenter.slideCount >= 3, "the fixture deck needs three slides (has ${presenter.slideCount})")
                giveStageFocus()

                // Esc cancels: no jump, no mode change, the stage has the keyboard again.
                val modeBefore = studioWorkspace.mode
                var dialog = openJumpWith(input, owner = window)
                capture(window, dialog, "story")
                SyntheticInput(dialog).tap(KeyEvent.VK_ESCAPE)
                awaitClosed(dialog)
                assertEquals(0, animatic.currentIndex.sceneIndex, "Esc must not jump")
                assertEquals(modeBefore, studioWorkspace.mode, "Esc closing the dialog must not change the Studio mode")
                awaitStageFocus()

                // Type to filter, Enter jumps.
                dialog = openJumpWith(input, owner = window)
                jumpWithEnter(dialog, digit = KeyEvent.VK_3)
                automator.waitUntil(description = "slide 3 shown (at ${animatic.currentIndex})", timeout = 5.seconds) {
                    animatic.currentIndex.sceneIndex == 2
                }
                awaitStageFocus()

                // The stage has the keyboard: the next key steps the deck.
                val before = animatic.currentIndex
                input.tap(KeyEvent.VK_RIGHT)
                automator.waitUntil(description = "→ steps on from $before after the jump", timeout = 5.seconds) {
                    animatic.currentIndex != before
                }
            }
        }

    @Test
    fun fromThePresenterWindowTheJumpIsANativeDialogOverThePresenterWindow(): Unit =
        runSpectreTest(timeout = 120.seconds) {
            val studio = qa.launchStudio(deckId = DeckCatalog.FOUNDATION_ID, timelineDocked = false, worker = "jump-presenter")
            with(studio) {
                settle()
                val presenterWin = openPresenterWindow()
                val presenterInput = SyntheticInput(presenterWin)
                awaitDashboardHoldsKeyboard()

                var dialog = openJumpWith(presenterInput, owner = presenterWin)
                capture(presenterWin, dialog, "presenter")
                SyntheticInput(dialog).tap(KeyEvent.VK_ESCAPE)
                awaitClosed(dialog)
                assertEquals(0, animatic.currentIndex.sceneIndex, "Esc must not jump")
                awaitDashboardHoldsKeyboard()

                dialog = openJumpWith(presenterInput, owner = presenterWin)
                jumpWithEnter(dialog, digit = KeyEvent.VK_3)
                automator.waitUntil(description = "slide 3 shown (at ${animatic.currentIndex})", timeout = 5.seconds) {
                    animatic.currentIndex.sceneIndex == 2
                }
                awaitDashboardHoldsKeyboard()
                // Space steps on only while the dashboard itself holds the keyboard, not one of its controls.
                val before = animatic.currentIndex
                presenterInput.tap(KeyEvent.VK_SPACE)
                automator.waitUntil(description = "Space in the Presenter window steps on from $before", timeout = 5.seconds) {
                    animatic.currentIndex != before
                }
            }
        }

    @Test
    fun whileTheSlidesAreFullScreenTheJumpOpensOnTheirScreen(): Unit = runSpectreTest(timeout = 120.seconds) {
        val studio = qa.launchStudio(deckId = DeckCatalog.FOUNDATION_ID, timelineDocked = false, worker = "jump-fullscreen")
        with(studio) {
            settle()
            val screens = AwtDisplayRouter().screens()
            val target = screens.firstOrNull { !it.isPrimary } ?: screens.first()
            try {
                check(AwtDisplayRouter().presentStoryOn(target)) { "the slides window did not go full screen" }
                automator.waitUntil(description = "slides full screen on ${target.label}", timeout = 8.seconds) {
                    window.placement == WindowPlacement.Fullscreen && window.bounds.intersects(target.bounds)
                }
                // Let the full-screen animation finish.
                delay(1_500)
                settle()
                giveStageFocus()

                val dialog = openJumpWith(input, owner = window)
                val dialogCenterX = dialog.bounds.centerX.toInt()
                val dialogCenterY = dialog.bounds.centerY.toInt()
                assertTrue(
                    target.bounds.contains(dialogCenterX, dialogCenterY),
                    "the dialog (${dialog.bounds}) must open on the slides' screen (${target.bounds})",
                )
                capture(window, dialog, "fullscreen")
                jumpWithEnter(dialog, digit = KeyEvent.VK_3)
                automator.waitUntil(description = "slide 3 shown full screen (at ${animatic.currentIndex})", timeout = 5.seconds) {
                    animatic.currentIndex.sceneIndex == 2
                }
                assertEquals(WindowPlacement.Fullscreen, window.placement, "the jump must not leave full screen")
                awaitStageFocus()
                val before = animatic.currentIndex
                input.tap(KeyEvent.VK_RIGHT)
                automator.waitUntil(description = "→ steps on full screen from $before", timeout = 5.seconds) {
                    animatic.currentIndex != before
                }
            } finally {
                // Bounded: a stuck event dispatch thread must not hang the test JVM in the cleanup.
                runCatching {
                    runOnEdtWithin(5.seconds) {
                        if (window.placement == WindowPlacement.Fullscreen) window.placement = WindowPlacement.Floating
                    }
                }
                runCatching {
                    automator.waitUntil(description = "slides leave full screen", timeout = 8.seconds) {
                        window.placement == WindowPlacement.Floating
                    }
                }
                // Let the macOS full-screen exit animation finish before the next window opens.
                delay(1_500)
            }
        }
    }

    /** Presses the keymap's Jump to Slide chord in [input]'s window and returns the dialog that opens. */
    private suspend fun QaStudio.openJumpWith(input: SyntheticInput, owner: ComposeWindow): ComposeDialog {
        val stroke = checkNotNull(StudioKeymap.Default.strokeFor(StudioActions.JumpToSlide))
        val modifiers = buildList {
            if (stroke.meta) add(KeyEvent.VK_META)
            if (stroke.ctrl) add(KeyEvent.VK_CONTROL)
            if (stroke.alt) add(KeyEvent.VK_ALT)
            if (stroke.shift) add(KeyEvent.VK_SHIFT)
        }
        modifiers.forEach(input::keyPress)
        input.tap(stroke.key.nativeKeyCode)
        modifiers.reversed().forEach(input::keyRelease)

        var dialog: ComposeDialog? = null
        automator.waitUntil(description = "Jump to Slide dialog shown", timeout = 10.seconds) {
            dialog = jumpDialogs().firstOrNull { it.isShowing }
            dialog != null
        }
        val shown = checkNotNull(dialog)
        assertTrue(presenter.jumpDialogOpen)
        runOnEdt {
            assertSame(owner, shown.owner, "the window that opened the dialog owns it")
            assertTrue((shown as Window) !== owner && shown.isDisplayable, "the dialog is a native window of its own")
            val center = java.awt.Point(shown.bounds.centerX.toInt(), shown.bounds.centerY.toInt())
            assertTrue(owner.bounds.contains(center), "the dialog (${shown.bounds}) opens over its owner (${owner.bounds})")
        }
        // The dialog takes the keyboard: its field has focus without a click.
        automator.waitUntil(description = "jump field focused", timeout = 5.seconds) {
            automator.findOneByTestTag("ciacola-presenter-jump-input")?.isFocused == true
        }
        return shown
    }

    /** Types [digit] into the dialog, checks that the list follows, and confirms with Enter. */
    private suspend fun QaStudio.jumpWithEnter(dialog: ComposeDialog, digit: Int) {
        val dialogInput = SyntheticInput(dialog)
        dialogInput.tap(digit)
        val typed = (digit - KeyEvent.VK_0).toString()
        automator.waitUntil(description = "\"$typed\" typed into the jump field", timeout = 5.seconds) {
            automator.findOneByTestTag("ciacola-presenter-jump-input")?.editableText == typed
        }
        automator.waitUntil(description = "the list shows only the matching slide", timeout = 5.seconds) {
            automator.findOneByTestTag("ciacola-presenter-jump-option-$typed") != null &&
                automator.findOneByTestTag("ciacola-presenter-jump-option-1") == null
        }
        dialogInput.tap(KeyEvent.VK_ENTER)
        awaitClosed(dialog)
    }

    private suspend fun QaStudio.awaitClosed(dialog: ComposeDialog) {
        automator.waitUntil(description = "Jump to Slide dialog closed", timeout = 5.seconds) {
            !presenter.jumpDialogOpen && !dialog.isShowing && jumpDialogs().none { it.isShowing }
        }
    }

    /** Test setup: gives the stage the keyboard before the dialog opens, then waits until it has it. */
    private suspend fun QaStudio.giveStageFocus() {
        onUi { review.stageFocusRequester.requestFocus() }
        awaitStageFocus()
    }

    private suspend fun QaStudio.awaitStageFocus() {
        automator.waitUntil(description = "the stage has the keyboard", timeout = 5.seconds) { review.stageHasFocus }
    }

    /**
     * Waits until the Presenter dashboard itself holds the keyboard, as far as the semantics tree shows it.
     *
     * The dashboard is a fallback focus target. It takes the keyboard when the window opens and when the
     * dialog closes, but it is not a Tab stop, so it publishes no `Focused` semantics
     * (`PresenterDashboardFocusTest` checks that). Spectre reads focus only from those semantics, so it
     * can never report the dashboard as focused. What it can see is that the dashboard is shown and that
     * no control in the Presenter window shows focus. The keys sent next then prove that the dashboard
     * has the keyboard: the dashboard's own bindings handle the Jump to Slide chord and `Space`.
     */
    private suspend fun QaStudio.awaitDashboardHoldsKeyboard() {
        automator.waitUntil(description = "no Presenter control shows focus: the dashboard holds the keyboard", timeout = 5.seconds) {
            val dashboard = automator.findOneByTestTag("ciacola-presenter-dashboard")
            dashboard != null && automator.allNodes().none { it.surfaceId == dashboard.surfaceId && it.isFocused }
        }
    }

    private fun jumpDialogs(): List<ComposeDialog> =
        Window.getWindows().filterIsInstance<ComposeDialog>().filter { it.title == QUICK_SLIDE_JUMP_TITLE }

    /** With `CIACOLA_SPECTRE_CAPTURE_DIR` set, saves the owner window and the dialog's own window. */
    private suspend fun QaStudio.capture(owner: ComposeWindow, dialog: ComposeDialog, name: String) {
        val dir = defaultSpectreCaptureDir() ?: return
        settle()
        ImageIO.write(screenshot(owner), "png", File(dir, "quick-jump-$name-owner-window.png"))
        val content = checkNotNull(automator.findOneByTestTag("ciacola-presenter-jump-dialog"))
        ImageIO.write(automator.screenshot(content), "png", File(dir, "quick-jump-$name-dialog-window.png"))
        File(dir, "quick-jump-$name-bounds.txt").writeText(
            "owner ${owner.bounds.describe()}\ndialog ${dialog.bounds.describe()} owned by '${dialog.owner?.let { (it as? java.awt.Frame)?.title }}'\n",
        )
    }

    private fun Rectangle.describe() = "x=$x y=$y w=$width h=$height"
}
