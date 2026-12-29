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
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** A timed step must not move the deck while the Overview covers the stage. */
@OptIn(ExperimentalTestApi::class)
class StageAutoAdvanceOverviewTest {

    @Test
    fun aTimedStepWaitsBehindTheOverview() = runComposeUiTest {
        val doc = DeckDocument(
            id = "overview-timer",
            slides = listOf(
                SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec(autoAdvanceMs = 5_000), BeatSpec())),
            ),
        )
        val deck = Storyboard.build(title = "Overview timer") { scene(frames = listOf(0, 1, 2)) {} }
        val workspace = testWorkspace(doc)
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope
        setContent {
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { deck })
            val session = remember { RenderSession.forPresent(documentProvider = { doc }) }
            StageAutoAdvanceEffect(
                animatic = animatic,
                session = session,
                presenter = { null },
                workspace = workspace,
                isScrubbing = false,
            )
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1280.dp, 800.dp)) {
                    EaselOverview(animatic, visibility = workspace.overview) { Easel(animatic) }
                }
            }
        }
        waitForIdle()
        runOnIdle { scope.launch { animatic.advance(AdvanceDirection.Forward) } }
        waitMs(1_000)
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "the deck rests on the timed step")

        runOnIdle { workspace.overview.open() }
        waitForIdle()
        waitMs(20_000)
        assertEquals(Storyboard.Index(0, 1), animatic.targetIndex, "the deck does not move behind the Overview")

        // Closed without a choice, the step stays for its whole 5 s, and then the deck moves on.
        runOnIdle { workspace.overview.close() }
        waitForIdle()
        waitMs(3_000)
        assertEquals(Storyboard.Index(0, 1), animatic.targetIndex, "the step stays for its whole time")
        waitMs(4_000)
        assertEquals(Storyboard.Index(0, 2), animatic.currentIndex, "then the timed step runs")
    }

    private fun ComposeUiTest.waitMs(ms: Long) {
        mainClock.advanceTimeBy(ms)
        waitForIdle()
    }
}
