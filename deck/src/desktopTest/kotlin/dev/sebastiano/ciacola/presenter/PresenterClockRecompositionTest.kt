package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.studio.shortcutTestHost
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Presenter clock ticks every 250 ms. Only the clock leaves may recompose on a tick; the
 * dashboard root, the top bar and the live previews must stay still.
 */
@OptIn(ExperimentalTestApi::class)
class PresenterClockRecompositionTest {

    private val doc = DeckDocument(
        id = "presenter-clock",
        title = "Clock Test Deck",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "One",
                beats = listOf(BeatSpec(notes = "Notes")),
                nodes = listOf(NodeSpec(id = "n1", text = TextPayload(value = RichTextValue.Plain("Slide 1")))),
            ),
            SlideSpec(
                id = "s2",
                title = "Two",
                beats = listOf(BeatSpec(notes = "")),
                nodes = listOf(NodeSpec(id = "n2", text = TextPayload(value = RichTextValue.Plain("Slide 2")))),
            ),
        ),
    )

    private object StaticDisplays : DisplayRoutingAdapter {
        private val none = emptyList<DisplayScreenInfo>()
        override fun screens(): List<DisplayScreenInfo> = none
        override fun presentStoryOn(screen: DisplayScreenInfo): Boolean = false
        override fun swapAudienceAndPresenter(): Boolean = false
    }

    @Test
    fun clockTicksRecomposeOnlyTheClockLeaves() = runComposeUiTest {
        val storyboard = buildDocumentStoryboard(session = RenderSession.forStill(doc), config = DocumentRenderConfig())
        var fakeNowMs = 1_000_000L
        val counts = HashMap<String, Int>()
        lateinit var controller: PresenterController

        mainClock.autoAdvance = false
        setContent {
            val animatic = rememberAnimatic(storyboard = { storyboard })
            controller = remember(animatic) {
                PresenterController(
                    initialAnimatic = animatic,
                    documentProvider = { doc },
                    previewStoryboardProvider = { storyboard },
                    nextPreviewStoryboardProvider = { storyboard },
                    displayRouter = StaticDisplays,
                    timerClockMillis = { fakeNowMs },
                    wallClockProvider = { "10:%02d".format((fakeNowMs / 60_000L) % 60L) },
                )
            }
            CompositionLocalProvider(
                LocalPresenterCompositionProbe provides { site -> counts[site] = (counts[site] ?: 0) + 1 },
            ) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(1_100.dp, 720.dp)) {
                        PresenterDashboard(controller = controller, modifier = Modifier.shortcutTestHost())
                    }
                }
            }
        }
        mainClock.advanceTimeBy(1_000L)
        runOnIdle { controller.timer.togglePlayPause() }
        mainClock.advanceTimeBy(1_000L)

        val before = HashMap(counts)
        // 3 seconds of ticks, 250 ms apart, with the talk timer running.
        repeat(12) {
            fakeNowMs += 250L
            mainClock.advanceTimeBy(250L)
        }
        // Cross a minute boundary so the wall clock text changes too.
        fakeNowMs += 60_000L
        mainClock.advanceTimeBy(250L)
        waitForIdle()

        fun delta(site: String) = (counts[site] ?: 0) - (before[site] ?: 0)
        assertEquals(0, delta(PresenterCompositionSites.DASHBOARD), "Dashboard root recomposed on clock ticks: $counts")
        assertEquals(0, delta(PresenterCompositionSites.TOP_BAR), "Top bar recomposed on clock ticks: $counts")
        assertEquals(0, delta(PresenterCompositionSites.PREVIEW_COLUMN), "Preview column recomposed on clock ticks: $counts")
        // 13 ticks, but the elapsed text changes only when the whole second changes (3 s, then +60 s).
        val elapsed = delta(PresenterCompositionSites.ELAPSED)
        assertTrue(elapsed in 1..4, "Elapsed text must recompose once per changed second, not per tick: $elapsed")
        assertEquals(1, delta(PresenterCompositionSites.WALL_CLOCK), "Wall clock must recompose only when its text changes")
        onNodeWithTag("ciacola-presenter-elapsed-timer", useUnmergedTree = true).assertTextEquals("01:03")
    }
}
