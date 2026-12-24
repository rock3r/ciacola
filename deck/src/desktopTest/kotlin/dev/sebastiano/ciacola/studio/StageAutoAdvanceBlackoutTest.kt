package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** A timed step must not move the deck, and so lift the blackout, while the speaker has blanked the screen. */
@OptIn(ExperimentalTestApi::class)
class StageAutoAdvanceBlackoutTest {
    private val noScreens = object : DisplayRoutingAdapter {
        override fun screens(): List<DisplayScreenInfo> = emptyList()
        override fun presentStoryOn(screen: DisplayScreenInfo): Boolean = false
        override fun swapAudienceAndPresenter(): Boolean = false
    }

    @Test
    fun aTimedStepWaitsBehindTheBlackout() = runComposeUiTest {
        val doc = DeckDocument(
            id = "blackout-timer",
            slides = listOf(
                SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec(autoAdvanceMs = 5_000), BeatSpec())),
            ),
        )
        val deck = Storyboard.build(title = "Blackout") { scene(frames = listOf(0, 1, 2)) {} }
        val workspace = testWorkspace(doc)
        lateinit var animatic: Animatic
        lateinit var window: PresenterWindow
        lateinit var scope: CoroutineScope
        setContent {
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { deck })
            window = rememberPresenterWindow(animatic = animatic, displayRouter = noScreens)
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
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex)

        runOnIdle { window.controller.toggleCurtain(StageCurtain.Blackout) }
        waitForIdle()
        mainClock.advanceTimeBy(20_000)
        waitForIdle()
        assertEquals(StageCurtain.Blackout, window.controller.curtain, "the blackout stays until the speaker lifts it")
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "the deck does not move behind the blackout")

        runOnIdle { window.controller.clearCurtain() }
        waitForIdle()
        mainClock.advanceTimeBy(3_000)
        waitForIdle()
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "the audience sees the step for its whole time")
        mainClock.advanceTimeBy(4_000)
        waitForIdle()
        assertEquals(Storyboard.Index(0, 2), animatic.currentIndex, "the timed step runs once the slide is visible")
    }
}
