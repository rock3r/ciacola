package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.presentedStageIndex
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import dev.sebastiano.ciacola.inspector.lint.LintSeverity
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The playhead is parked at the start of the transition between two slides, as a click on it in the timeline
 * does. The stage shows the first slide, so the inspector and the Issues panel navigate from that slide.
 */
@OptIn(ExperimentalTestApi::class)
class ParkedPlayheadNavigationTest {
    private fun slide(id: String) = SlideSpec(
        id = id,
        title = "Title $id",
        transition = TransitionSpec(type = TransitionType.Dissolve, durationMs = 600),
        beats = listOf(BeatSpec(), BeatSpec()),
        nodes = listOf(
            NodeSpec(
                id = "$id-text",
                frame = FrameSpec(100.0, 100.0, 1600.0, 300.0),
                text = TextPayload(value = RichTextValue.Plain("Text of $id")),
            ),
        ),
    )

    private val deck = DeckDocument(
        id = "parked",
        title = "Parked",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(slide("s1"), slide("s2")),
    )
    private val store = createLoadedTestDeckStore(deck)
    private val workspace = StudioWorkspaceController(
        store = store,
        timelineController = DocumentTimelineController(store = store),
        elementController = DocumentElementInspectorController(store = store),
        themeController = DocumentThemeInspectorController(store = store),
        lintController = DocumentDeckLintController(store = store),
    )
    private val lastStepOfFirst = Storyboard.Index(0, 1)
    private val firstStepOfSecond = Storyboard.Index(1, 0)
    private lateinit var animatic: Animatic
    private lateinit var scope: CoroutineScope

    private fun issueOn(slideIndex: Int, beatIndex: Int) = DocumentLintIssue(
        id = "issue-$slideIndex-$beatIndex",
        code = "TestIssue",
        severity = LintSeverity.Warning,
        source = DocumentLintSource.Layout,
        slideIndex = slideIndex,
        slideId = deck.slides[slideIndex].id,
        beatIndex = beatIndex,
        title = "Test issue",
        detail = "Test issue",
    )

    private fun ComposeUiTest.showStage() {
        val storyboard = buildFoundationTestStoryboard(document = deck, store = store)
        setContent {
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { storyboard })
            StudioSelectionSyncEffect(workspace, activeSlideId = "s1", activeBeatIndex = 1, animatic = animatic)
            Box(Modifier.size(480.dp, 270.dp)) { Easel(animatic) }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.parkAt(stateIndex: Int) {
        lateinit var seek: Job
        runOnIdle { seek = scope.launch { animatic.seekToSegment(stateIndex, 0f) } }
        waitUntil(timeoutMillis = 5_000) {
            mainClock.advanceTimeByFrame()
            seek.isCompleted
        }
        waitForIdle()
    }

    private fun ComposeUiTest.parkAtTheStartOfTheTransition() {
        parkAt(animatic.stateDescriptors.first { it.sceneIndex == 0 && it.isBoundaryEnd }.stateIndex)
        assertEquals(lastStepOfFirst, animatic.presentedStageIndex(), "the stage shows the first slide")
        assertEquals(firstStepOfSecond, animatic.targetIndex, "the playhead heads for the second slide")
    }

    private fun ComposeUiTest.land() {
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
    }

    private fun clickIssue(issue: DocumentLintIssue) = selectLintIssueOnStage(issue, animatic, workspace, store.document, scope)

    @Test
    fun aStepPickedInTheInspectorStaysOnTheSlideOnStage() = runComposeUiTest {
        showStage()
        parkAtTheStartOfTheTransition()

        runOnIdle { assertNotNull(workspace.elementController.onNavigateToBeat).invoke(0) }
        land()

        assertEquals(Storyboard.Index(0, 0), animatic.presentedStageIndex())
    }

    @Test
    fun aClickOnAnIssueOfTheNextSlideShowsThatSlide() = runComposeUiTest {
        showStage()
        parkAtTheStartOfTheTransition()

        runOnIdle { clickIssue(issueOn(slideIndex = 1, beatIndex = 0)) }
        land()

        assertEquals(firstStepOfSecond, animatic.presentedStageIndex())
    }

    @Test
    fun aClickOnAnotherIssueWhileTheStageMovesGoesToTheLastOneClicked() = runComposeUiTest {
        showStage()
        assertEquals(Storyboard.Index(0, 0), animatic.presentedStageIndex())
        mainClock.autoAdvance = false
        runOnIdle { clickIssue(issueOn(slideIndex = 1, beatIndex = 0)) }
        var frames = 0
        while (animatic.targetIndex != firstStepOfSecond && frames++ < 20) mainClock.advanceTimeByFrame()
        assertEquals(firstStepOfSecond, animatic.targetIndex, "the jump is on its way")
        assertEquals(Storyboard.Index(0, 0), animatic.presentedStageIndex(), "the stage still shows the first slide")

        runOnIdle { clickIssue(issueOn(slideIndex = 0, beatIndex = 0)) }
        mainClock.autoAdvance = true
        land()

        assertEquals(Storyboard.Index(0, 0), animatic.presentedStageIndex())
    }

    @Test
    fun anIssueOfTheNextSlideOpensItsCommentOverThatSlide() = runComposeUiTest {
        val coordinator = ReviewStageCoordinator()
        showStage()
        parkAtTheStartOfTheTransition()

        runOnIdle {
            handleIssueSendToReview(
                issue = issueOn(slideIndex = 1, beatIndex = 0),
                editBeforeSending = true,
                workspace = workspace,
                animatic = animatic,
                reviewStore = null,
                reviewStageCoordinator = coordinator,
                specimens = DeckSpecimenRegistry.Empty,
                assetsRootDir = null,
                fontsDir = null,
                deckId = null,
                deckFilePath = null,
                scope = scope,
            )
        }
        waitUntil(timeoutMillis = 20_000) {
            mainClock.advanceTimeByFrame()
            coordinator.pendingSelection != null
        }
        land()

        assertEquals(1, coordinator.pendingSelection?.sceneIndex, "the comment is for the second slide")
        assertEquals(firstStepOfSecond, animatic.presentedStageIndex(), "the stage shows the same slide")
    }

    @Test
    fun aSlideBeforeItsFirstStepIsNotAPictureOfAnyStep() = runComposeUiTest {
        showStage()
        parkAt(animatic.stateDescriptors.first { it.sceneIndex == 1 && it.isBoundaryStart }.stateIndex)
        assertEquals(lastStepOfFirst, animatic.presentedIndex, "the animatic still names the slide before")

        assertFalse(animatic.showsFinishedStep(lastStepOfFirst), "the first slide is not on stage")
        assertFalse(animatic.showsFinishedStep(firstStepOfSecond), "the first step has not played")

        parkAtTheStartOfTheTransition()
        assertTrue(animatic.showsFinishedStep(lastStepOfFirst), "a finished step is on stage")
    }
}
