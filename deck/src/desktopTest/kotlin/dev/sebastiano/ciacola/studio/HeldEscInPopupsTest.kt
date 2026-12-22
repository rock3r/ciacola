package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.sync.DocumentInvalidJsonBanner
import dev.sebastiano.ciacola.inspector.sync.InvalidJsonBannerTestTags
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.review.ReviewStoreLeakRule
import dev.sebastiano.ciacola.review.rememberReviewStageCoordinator
import dev.sebastiano.ciacola.review.rememberSlideReviewWindow
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.decorateInTheme
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Rule

/** One held Esc closes a popup and stops there: its repeats never act on the window under the popup (#513). */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class HeldEscInPopupsTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    @Composable
    private fun rememberWorkspace(): StudioWorkspaceController = remember {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
    }

    private fun ComposeUiTest.isShown(tag: String) =
        onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** One physical Esc press, held: each event goes to [popup] while it is open, then to [below]. */
    private fun ComposeUiTest.holdEsc(popup: String, below: String) {
        assertTrue(isShown(popup), "precondition: $popup is open")
        for (type in List(4) { KeyEventType.KeyDown } + KeyEventType.KeyUp) {
            onNodeWithTag(if (isShown(popup)) popup else below, useUnmergedTree = true)
                .performKeyPress(KeyEvent(Key.Escape, type))
            waitForIdle()
        }
        assertFalse(isShown(popup), "Esc closes $popup")
    }

    private data class ReviewSetup(
        val workspace: StudioWorkspaceController,
        val coordinator: ReviewStageCoordinator,
        val animatic: Animatic,
    )

    private lateinit var scope: CoroutineScope

    private fun jumpTo(animatic: Animatic, index: Storyboard.Index) {
        scope.launch { animatic.jumpTo(index) }
    }

    private fun newReviewStore(): ReviewCommentStore {
        val dir = Files.createTempDirectory("ciacola-held-esc")
        return reviewStores.track(ReviewCommentStore(storyboardDir = dir.resolve(".storyboard"), workspaceRoot = dir))
    }

    private fun ComposeUiTest.showReviewMode(
        store: ReviewCommentStore = newReviewStore(),
    ): ReviewSetup {
        lateinit var workspace: StudioWorkspaceController
        lateinit var coordinator: ReviewStageCoordinator
        lateinit var animatic: Animatic
        setContent {
            scope = rememberCoroutineScope()
            workspace = rememberWorkspace()
            coordinator = rememberReviewStageCoordinator()
            val deck = remember { buildFoundationTestStoryboard(stageDecorator = coordinator.stageDecorator) }
            animatic = rememberAnimatic(storyboard = { deck })
            val window = rememberSlideReviewWindow(animatic = animatic, store = store, stageCoordinator = coordinator)
            Box(Modifier.size(960.dp, 540.dp).studioKeyTestHost(workspace)) {
                window.decorator.decorateInTheme(isDark = true) { Easel(animatic) }
            }
        }
        waitForIdle()
        runOnIdle {
            workspace.setReviewInspectMode = { coordinator.inspectModeEnabled = it }
            workspace.switchMode(StudioMode.Review)
            coordinator.inspectModeEnabled = true
            coordinator.stageFocusRequester.requestFocus()
        }
        waitForIdle()
        return ReviewSetup(workspace, coordinator, animatic)
    }

    private fun ComposeUiTest.openComposer(coordinator: ReviewStageCoordinator) {
        onNodeWithTag(REVIEW_STAGE, useUnmergedTree = true).performMouseInput { click(Offset(300f, 240f)) }
        mainClock.advanceTimeBy(250)
        waitForIdle()
        assertNotNull(coordinator.pendingSelection, "precondition: the composer is open")
    }

    private fun ComposeUiTest.openPinPopup(coordinator: ReviewStageCoordinator) {
        openComposer(coordinator)
        onNodeWithTag("ciacola-review-note-input").performTextInput("Check the contrast")
        waitForIdle()
        onNodeWithTag("ciacola-review-queue-button").performClick()
        waitUntil(timeoutMillis = 5_000) { coordinator.pendingSelection == null && isShown("ciacola-review-pin-1") }
        onNodeWithTag("ciacola-review-pin-1").performClick()
        mainClock.advanceTimeBy(250)
        waitForIdle()
        assertTrue(isShown(PIN_POPUP), "precondition: the pin's popup is open")
    }

    @Test
    fun aHeldEscThatClosesTheCommentComposerStaysInReview() = runComposeUiTest {
        val (workspace, coordinator) = showReviewMode()
        openComposer(coordinator)

        holdEsc(popup = "ciacola-review-note-input", below = REVIEW_STAGE)

        assertNull(coordinator.pendingSelection)
        assertEquals(StudioMode.Review, workspace.mode, "the held key does not leave Review")
    }

    @Test
    fun aHeldEscThatClosesAPinsPopupStaysInReview() = runComposeUiTest {
        val (workspace, coordinator) = showReviewMode()
        openPinPopup(coordinator)

        holdEsc(popup = PIN_POPUP, below = REVIEW_STAGE)

        assertNull(coordinator.selectedPinCommentId)
        assertEquals(StudioMode.Review, workspace.mode, "the held key does not leave Review")
    }

    @Test
    fun onceAPinsCommentIsGoneTheNextEscLeavesReview() = runComposeUiTest {
        val store = newReviewStore()
        val (workspace, coordinator) = showReviewMode(store)
        openPinPopup(coordinator)
        // As when an agent resolves the comment while its popup is open.
        runOnIdle { store.deleteComment(store.comments.single().id) }
        waitUntil(timeoutMillis = 5_000) { !isShown(PIN_POPUP) }
        waitForIdle()

        onNodeWithTag(REVIEW_STAGE, useUnmergedTree = true).performKeyPress(KeyEvent(Key.Escape, KeyEventType.KeyDown))
        waitForIdle()
        assertEquals(StudioMode.Edit, workspace.mode, "one Esc leaves Review, as with no popup")
    }

    @Test
    fun aPinsPopupStaysClosedAfterLeavingItsBuildStep() = runComposeUiTest {
        val (_, coordinator, animatic) = showReviewMode()
        openPinPopup(coordinator)
        val steps = animatic.storyboard.indices

        runOnIdle { jumpTo(animatic, steps[1]) }
        waitUntil(timeoutMillis = 5_000) { !isShown(PIN_POPUP) }
        runOnIdle { jumpTo(animatic, steps[0]) }
        waitUntil(timeoutMillis = 5_000) { isShown("ciacola-review-pin-1") }
        mainClock.advanceTimeBy(250)
        waitForIdle()

        assertFalse(isShown(PIN_POPUP), "coming back does not open the popup again")
    }

    @Test
    fun aHeldEscThatClosesTheInvalidJsonDetailsKeepsTheSelection() = runComposeUiTest {
        lateinit var workspace: StudioWorkspaceController
        setContent {
            workspace = rememberWorkspace()
            // A docked timeline makes Studio "open", so Esc clears the stage selection.
            workspace.timelineWindow = rememberDocumentTimelineWindow(controller = workspace.timelineController, initialDocked = true)
            CiacolaJewelTheme(isDark = true) {
                Column(Modifier.size(960.dp, 540.dp).studioKeyTestHost(workspace)) {
                    DocumentInvalidJsonBanner(
                        filePath = "/decks/talk.deck.json",
                        errors = listOf(
                            DocumentIssue(
                                severity = IssueSeverity.LoadError,
                                code = "MALFORMED_JSON",
                                address = "<root>",
                                message = "Unexpected JSON token",
                            ),
                        ),
                        isBusy = false,
                        onReload = {},
                        onOverwrite = {},
                        onOpenRecovery = {},
                        initiallyShowDetails = true,
                    )
                    Box(Modifier.size(600.dp, 300.dp).focusable().testTag("stage"))
                }
            }
        }
        waitForIdle()
        onNodeWithTag("stage").requestFocus()
        val element = workspace.store.document.slides.first().nodes.first().id
        runOnIdle { workspace.elementController.selectNode(element) }
        waitForIdle()

        holdEsc(popup = InvalidJsonBannerTestTags.DETAILS_POPUP, below = "stage")

        assertEquals(element, workspace.elementController.selectedNodeId, "the held key does not clear the selection")
        onNodeWithTag("stage").performKeyPress(KeyEvent(Key.Escape, KeyEventType.KeyDown))
        waitForIdle()
        assertNull(workspace.elementController.selectedNodeId, "the next press does")
    }

    private companion object {
        const val REVIEW_STAGE = "ciacola-review-stage"
        const val PIN_POPUP = "ciacola-review-pin-popup"
    }
}
