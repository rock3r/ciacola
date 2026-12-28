package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalSceneMode
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.OverviewVisibility
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.bnorm.storyboard.plus
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.element.DocumentStageDirectEditOverlay
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The live slide fades out while the Overview opens. The stage layers of Studio must keep it composed
 * until it is gone: to build it again in that time throws, and the window stops drawing.
 */
@OptIn(ExperimentalTestApi::class)
class OverviewOpensOverStageLayersTest {

    private val doc = DeckDocument(id = "kept", slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec()))))

    @Test
    fun theOverviewOpensAndClosesInEdit() = openAndClose(StudioMode.Edit)

    @Test
    fun theOverviewOpensAndClosesInReview() = openAndClose(StudioMode.Review)

    @Test
    fun theOverviewOpensAndClosesInPresent() = openAndClose(StudioMode.Present)

    private fun openAndClose(mode: StudioMode) = runComposeUiTest {
        val workspace = testWorkspace(doc)
        workspace.elementController.selectLocation("s1", 0)
        workspace.switchMode(mode)
        val review = ReviewStageCoordinator()
        val visibility = OverviewVisibility()
        val editOverlay = ContentDecorator { content ->
            DocumentStageDirectEditOverlay(
                controller = workspace.elementController,
                enabled = workspace.isElementPickingEnabled,
                ownsStageKeys = false,
            ) { content() }
        }
        val slides = mutableSetOf<Any>()
        // The same order as in the app.
        val deck = Storyboard.build(title = "Kept", decorator = review.stageDecorator + editOverlay) {
            scene(frames = listOf(0)) {
                if (LocalSceneMode.current == SceneMode.Story) {
                    DisposableEffect(Unit) {
                        val slide = Any()
                        slides += slide
                        onDispose { slides -= slide }
                    }
                }
            }
        }
        setContent {
            val animatic = rememberAnimatic(storyboard = { deck })
            val timelineWindow = rememberDocumentTimelineWindow(controller = workspace.timelineController, initialDocked = true)
            SideEffect { workspace.timelineWindow = timelineWindow }
            CompositionLocalProvider(LocalOverviewOpen provides visibility.isVisible) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(1280.dp, 800.dp)) {
                        timelineWindow.decorator.decorate {
                            EaselOverview(animatic, visibility = visibility) { Easel(animatic) }
                        }
                    }
                }
            }
        }
        waitForIdle()
        assertReviewLayers(1, "the review layer is on the live slide")

        runOnIdle { visibility.isVisible = true }
        waitForIdle()
        assertReviewLayers(0, "the review layer is not on a thumbnail")
        runOnIdle { visibility.isVisible = false }
        waitForIdle()
        assertReviewLayers(1, "the review layer is back on the live slide")
        assertEquals(1, slides.size, "one live slide")

        // Closed again before the slide has faded out.
        mainClock.autoAdvance = false
        visibility.isVisible = true
        mainClock.advanceTimeBy(48)
        visibility.isVisible = false
        mainClock.advanceTimeBy(1_000)
        mainClock.autoAdvance = true
        waitForIdle()
        assertEquals(1, slides.size, "one live slide after a quick close")
        assertReviewLayers(1, "the review layer stays on it")
    }

    private fun ComposeUiTest.assertReviewLayers(count: Int, message: String) =
        assertEquals(count, onAllNodesWithTag("ciacola-review-stage").fetchSemanticsNodes().size, message)
}
