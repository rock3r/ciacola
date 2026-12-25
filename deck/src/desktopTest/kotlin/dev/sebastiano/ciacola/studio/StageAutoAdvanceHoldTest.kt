package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.AdvanceDirection
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.presenter.DisplayRoutingAdapter
import dev.sebastiano.ciacola.presenter.DisplayScreenInfo
import dev.sebastiano.ciacola.presenter.PresenterWindow
import dev.sebastiano.ciacola.presenter.StageCurtain
import dev.sebastiano.ciacola.presenter.rememberPresenterWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * A timed step must not move the deck while the speaker has blanked the screen, which would lift the
 * blackout, or while they write a note, which would close the editor.
 */
@OptIn(ExperimentalTestApi::class)
class StageAutoAdvanceHoldTest {
    private val noScreens = object : DisplayRoutingAdapter {
        override fun screens(): List<DisplayScreenInfo> = emptyList()
        override fun presentStoryOn(screen: DisplayScreenInfo): Boolean = false
        override fun swapAudienceAndPresenter(): Boolean = false
    }

    private lateinit var animatic: Animatic
    private lateinit var window: PresenterWindow

    /** Presents a deck and moves it forward to its second step, which advances by itself after 5 s. */
    private fun ComposeUiTest.presentUpToTheTimedStep() {
        val doc = DeckDocument(
            id = "blackout-timer",
            slides = listOf(
                SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec(autoAdvanceMs = 5_000), BeatSpec())),
            ),
        )
        val deck = Storyboard.build(title = "Blackout") { scene(frames = listOf(0, 1, 2)) {} }
        val workspace = testWorkspace(doc)
        lateinit var scope: CoroutineScope
        setContent {
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { deck })
            window = rememberPresenterWindow(
                animatic = animatic,
                displayRouter = noScreens,
                documentProvider = { doc },
                onSaveSpeakerNote = { _, _, _ -> true },
            )
            val session = remember { RenderSession.forPresent(documentProvider = { doc }) }
            StageAutoAdvanceEffect(
                animatic = animatic,
                session = session,
                presenter = { window.controller },
                workspace = workspace,
                isScrubbing = false,
            )
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(320.dp, 180.dp)) { window.decorator.decorate { Easel(animatic) } }
            }
        }
        waitForIdle()
        runOnIdle { scope.launch { animatic.advance(AdvanceDirection.Forward) } }
        waitMs(1_000)
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex)
    }

    private fun ComposeUiTest.waitMs(ms: Long) {
        mainClock.advanceTimeBy(ms)
        waitForIdle()
    }

    /** The timer starts again from zero: the step stays for its whole 5 s, then the deck moves on. */
    private fun ComposeUiTest.assertTheWholeTimeRunsAgain() {
        waitForIdle()
        waitMs(3_000)
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "the step stays for its whole time")
        waitMs(4_000)
        assertEquals(Storyboard.Index(0, 2), animatic.currentIndex, "then the timed step runs")
    }

    @Test
    fun aTimedStepWaitsBehindTheBlackout() = runComposeUiTest {
        presentUpToTheTimedStep()
        runOnIdle { window.controller.toggleCurtain(StageCurtain.Blackout) }
        waitForIdle()
        waitMs(20_000)
        assertEquals(StageCurtain.Blackout, window.controller.curtain, "the blackout stays until the speaker lifts it")
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "the deck does not move behind the blackout")

        runOnIdle { window.controller.clearCurtain() }
        assertTheWholeTimeRunsAgain()
    }

    @Test
    fun aTimedStepWaitsWhileTheSpeakerWritesANote() = runComposeUiTest {
        presentUpToTheTimedStep()
        runOnIdle { assertTrue(window.controller.beginEditingNotes()) }
        waitForIdle()
        waitMs(20_000)
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "the deck does not move under the note")
        assertTrue(window.controller.isEditingNotes)

        runOnIdle { window.controller.commitEditingNotes("Say hello") }
        assertTheWholeTimeRunsAgain()
    }
}
