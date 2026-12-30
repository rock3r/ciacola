package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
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
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import dev.sebastiano.ciacola.inspector.lint.LintSeverity
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.review.leaveDeck
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.job

/** An issue's comment opens after the stage moved to its slide. Another deck can be open by then. */
@OptIn(ExperimentalTestApi::class)
class IssueCommentDeckSwitchTest {
    private fun slide(id: String) = SlideSpec(
        id = id,
        title = "Title $id",
        beats = listOf(BeatSpec()),
        nodes = listOf(
            NodeSpec(
                id = "$id-text",
                frame = FrameSpec(100.0, 100.0, 1600.0, 300.0),
                text = TextPayload(value = RichTextValue.Plain("Text of $id")),
            ),
        ),
    )

    private val deck = DeckDocument(
        id = "issues",
        title = "Issues",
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
    private val coordinator = ReviewStageCoordinator()
    private val issue = DocumentLintIssue(
        id = "issue",
        code = "TestIssue",
        severity = LintSeverity.Warning,
        source = DocumentLintSource.Layout,
        slideIndex = 1,
        slideId = "s2",
        nodeId = "s2-text",
        title = "Test issue",
        detail = "Test issue",
    )

    /** Asks for a comment on the issue, runs [meanwhile] before the stage moves, and waits until all work ended. */
    private fun ComposeUiTest.askForAComment(meanwhile: () -> Unit) {
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope
        val storyboard = buildFoundationTestStoryboard(document = deck, store = store)
        setContent {
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { storyboard })
            Box(Modifier.size(480.dp, 270.dp)) { Easel(animatic) }
        }
        waitForIdle()
        lateinit var work: Job
        runOnIdle {
            work = Job(scope.coroutineContext.job)
            handleIssueSendToReview(
                issue = issue,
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
                scope = CoroutineScope(scope.coroutineContext + work),
            )
            meanwhile()
            work.complete()
        }
        waitUntil(timeoutMillis = 20_000) {
            mainClock.advanceTimeByFrame()
            work.isCompleted
        }
    }

    @Test
    fun theCommentOfAnIssueDoesNotOpenOnTheNextDeck() = runComposeUiTest {
        askForAComment(meanwhile = { coordinator.leaveDeck() })

        assertNull(coordinator.pendingSelection)
        assertNull(workspace.elementController.selectedNodeId, "nor does it select an element there")
    }

    @Test
    fun theCommentOfAnIssueOpensWhileTheDeckStaysOpen() = runComposeUiTest {
        askForAComment(meanwhile = {})

        assertEquals(1, coordinator.pendingSelection?.sceneIndex)
        assertEquals("s2-text", workspace.elementController.selectedNodeId)
    }
}
