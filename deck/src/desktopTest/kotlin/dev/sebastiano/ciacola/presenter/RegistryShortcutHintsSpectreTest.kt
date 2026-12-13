package dev.sebastiano.ciacola.presenter

import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.qa.defaultSpectreCaptureDir
import dev.sebastiano.ciacola.qa.runOnEdt
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.Window
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * In a real Presenter window, the top bar reads its keys from the keymap: the tooltips show the
 * bindings in the shortcut slot, and the button labels carry no keys.
 */
class RegistryShortcutHintsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun presenterTopBarTooltipsShowTheKeymapBindings(): Unit = runSpectreTest(timeout = 120.seconds) {
        val keymap = StudioKeymap.Default
        val studio = qa.launchStudio(deckId = DeckCatalog.FOUNDATION_ID, timelineDocked = false, worker = "registry-hints")
        with(studio) {
            settle()

            // The Presenter top bar.
            val presenterWin = openPresenterWindow()
            assertEquals("Blackout", automator.waitForNode(tag = "ciacola-presenter-blackout-button", timeout = 5.seconds).text)
            assertEquals("Jump", automator.findOneByTestTag("ciacola-presenter-jump-button")?.text)

            hoverAndCheck(
                presenterWin,
                tag = "ciacola-presenter-next-beat",
                description = "Next Build Step",
                shortcut = keymap.allShortcutsText(StudioActions.Advance, StudioActions.NextStep, StudioActions.Continue),
                file = "presenter-next-tooltip.png",
            )
            hoverAndCheck(
                presenterWin,
                tag = "ciacola-presenter-blackout-button",
                description = "Blackout audience stage",
                shortcut = keymap.shortcutText(StudioActions.Blackout),
                file = "presenter-blackout-tooltip.png",
            )
            hoverAndCheck(
                presenterWin,
                tag = "ciacola-presenter-timer-play-pause",
                description = "Start timer",
                shortcut = keymap.shortcutText(StudioActions.PresenterTimerToggle),
                file = "presenter-timer-tooltip.png",
            )
        }
    }

    private suspend fun QaStudio.hoverAndCheck(window: Window, tag: String, description: String, shortcut: String?, file: String) {
        automator.moveTo(automator.waitForNode(tag = tag, timeout = 5.seconds))
        val shown = automator.waitForNode(tag = "ciacola-tooltip-shortcut", timeout = 10.seconds)
        assertEquals(shortcut, shown.text, "$tag tooltip shortcut")
        assertEquals(description, automator.findOneByTestTag("ciacola-tooltip-description")?.text, "$tag tooltip description")
        delay(400)
        captureScreen(window, file)
        automator.moveTo(window.x + window.width / 2, window.y + window.height - 40)
        automator.waitUntil(description = "$tag tooltip hidden", timeout = 5.seconds) {
            automator.findOneByTestTag("ciacola-tooltip-shortcut") == null
        }
    }

    /** Saves the screen under [window]'s top bar, with its tooltip, when `CIACOLA_SPECTRE_CAPTURE_DIR` is set. */
    private suspend fun QaStudio.captureScreen(window: Window, name: String) {
        val dir = defaultSpectreCaptureDir() ?: return
        automator.waitForIdle()
        val bounds = runOnEdt { Rectangle(window.x, window.y, window.width, TOP_BAR_CAPTURE_HEIGHT) }
        ImageIO.write(automator.screenshot(bounds), "png", File(dir, name))
    }

    private companion object {
        /** The title bar, both top bar rows and a tooltip below either row, in screen points. */
        const val TOP_BAR_CAPTURE_HEIGHT = 150
    }
}
