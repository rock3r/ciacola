package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertTrue

/** The note on Present now opens above the button, so it never covers the button. */
@OptIn(ExperimentalTestApi::class)
class PresentNowTooltipPlacementTest {

    @Test
    fun theNoteOnPresentNowEndsAboveTheButton() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val controller = PresentationWarmUpController().apply {
            schedule(listOf(WarmUpUnit(0, 0, 0, 0, 1, listOf(0f, 1f), key = "unit")))
            // Paused, so the preview draws nothing and the notice stays in its warming state.
            togglePause()
        }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                val config = remember {
                    DocumentRenderConfig(themeName = "dark", specimens = AllDocumentDecks.foundation.specimens)
                }
                val session = remember { RenderSession.forPresent(store, freeClockMillis = { 0L }) }
                val warmUp = remember {
                    PresentationWarmUp(controller) { rememberDocumentStoryboard(session = session, config = config) }
                }
                Box(Modifier.size(900.dp, 600.dp)) {
                    PresentationWarmUpNoticeLayer(
                        warmUp = warmUp,
                        position = { WarmUpNoticePosition.Default },
                        onPositionChange = {},
                        onPositionCommit = {},
                        onPresentNow = {},
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-warmup-present-now").performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()

        val button = onNodeWithTag("ciacola-warmup-present-now").getBoundsInRoot()
        val note = onNodeWithTag("ciacola-warmup-present-now-tooltip", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(note.bottom <= button.top, "the note $note must end above Present now $button")
    }
}
