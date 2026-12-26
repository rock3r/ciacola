package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.studio.StudioMode
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Studio keeps one warm-up while it switches decks: what the author did to its notice belongs to one deck. */
@OptIn(ExperimentalTestApi::class)
class PresentationWarmUpDeckSwitchTest {
    private class OpenDeck(val document: DeckDocument, val session: Int) {
        val storyboard: Storyboard = buildDocumentStoryboard(RenderSession.forStill(document), DocumentRenderConfig())
    }

    private fun openDeck(id: String, session: Int) = OpenDeck(
        DeckDocument(id = id, title = id, slides = listOf("one", "two").map { SlideSpec(id = "$id-$it", title = it) }),
        session,
    )

    private var deck by mutableStateOf(openDeck("first", session = 0))
    private var revision by mutableIntStateOf(0)
    private lateinit var controller: PresentationWarmUpController

    private fun ComposeUiTest.showWarmUp() {
        setContent {
            val current = deck
            controller = rememberPresentationWarmUp(
                animatic = key(current.session) { rememberAnimatic(storyboard = { current.storyboard }) },
                enabled = true,
                presenting = false,
                contentVersion = revision,
                sceneKey = { sceneIndex -> current.document.slides[sceneIndex].id },
                mode = { StudioMode.Edit },
                hasSelection = { false },
                gestureActive = { false },
                warmStoryboard = { current.storyboard },
                deckSession = current.session,
            ).controller
        }
        settle()
        assertTrue(controller.canRun, "the first deck warms up")
    }

    private fun ComposeUiTest.settle() {
        waitForIdle()
        mainClock.advanceTimeBy(5_000)
        waitForIdle()
    }

    @Test
    fun `a notice closed in one deck comes back with the next deck`() = runComposeUiTest {
        showWarmUp()
        controller.dismiss()

        deck = openDeck("second", session = 1)
        settle()

        assertFalse(controller.dismissed, "the notice stays closed in the next deck")
        assertTrue(controller.canRun, "the next deck does not warm up")
    }

    @Test
    fun `a closed notice stays closed when the same deck is edited`() = runComposeUiTest {
        showWarmUp()
        controller.dismiss()

        revision++
        settle()

        assertTrue(controller.dismissed)
        assertFalse(controller.canRun)
    }

    @Test
    fun `a paused warm-up stays paused in the next deck`() = runComposeUiTest {
        showWarmUp()
        controller.togglePause()

        deck = openDeck("second", session = 1)
        settle()

        assertTrue(controller.userPaused)
        assertFalse(controller.canRun)
    }
}
