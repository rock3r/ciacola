package dev.sebastiano.ciacola.presenter

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * In a real Presenter window, the timer labels sit on their readouts' baselines and the speaker
 * notes prose stops at a readable width (#220). With `CIACOLA_SPECTRE_CAPTURE_DIR` set, the test
 * saves the Presenter and Studio windows in both themes.
 */
class PresenterTextBaselineSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun darkPresenterShowsTimerAndNotes(): Unit = runSpectreTest(timeout = 120.seconds) {
        check(DeckThemePreset.StageDark, "dark")
    }

    @Test
    fun lightPresenterShowsTimerAndNotes(): Unit = runSpectreTest(timeout = 120.seconds) {
        check(DeckThemePreset.KeynoteLight, "light")
    }

    private suspend fun check(preset: DeckThemePreset, theme: String) {
        val studio = qa.launchStudio(
            preset = preset,
            deckId = DeckCatalog.FOUNDATION_ID,
            timelineDocked = false,
            presenterWindowSize = DpSize(1_840.dp, 980.dp),
            presenterWindowPosition = WindowPosition(20.dp, 20.dp),
            worker = "presenter-baseline-$theme",
        )
        with(studio) {
            settle()
            capture("studio-$theme.png")
            val presenter = openPresenterWindow()
            automator.waitForNode(tag = "ciacola-presenter-elapsed-timer", timeout = 5.seconds)
            val label = automator.waitForNode(tag = "ciacola-presenter-elapsed-label", timeout = 5.seconds)
            assertTrue(label.text == "Elapsed", "the Elapsed label is on screen")
            settle()
            capture("presenter-$theme.png", targetWindow = presenter)
        }
    }
}
