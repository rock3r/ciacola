package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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

    private fun ComposeUiTest.showReviewMode(): Pair<StudioWorkspaceController, ReviewStageCoordinator> {
        val dir = Files.createTempDirectory("ciacola-held-esc")
        val store = reviewStores.track(ReviewCommentStore(storyboardDir = dir.resolve(".storyboard"), workspaceRoot = dir))
        lateinit var workspace: StudioWorkspaceController
        lateinit var coordinator: ReviewStageCoordinator
        setContent {
            workspace = rememberWorkspace()
            coordinator = rememberReviewStageCoordinator()
            val deck = remember { buildFoundationTestStoryboard(stageDecorator = coordinator.stageDecorator) }
            val animatic = rememberAnimatic(storyboard = { deck })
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
        return workspace to coordinator
    }

    private fun ComposeUiTest.openComposer(coordinator: ReviewStageCoordinator) {
        onNodeWithTag(REVIEW_STAGE, useUnmergedTree = true).performMouseInput { click(Offset(300f, 240f)) }
        mainClock.advanceTimeBy(250)
        waitForIdle()
        assertNotNull(coordinator.pendingSelection, "precondition: the composer is open")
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
        openComposer(coordinator)
        onNodeWithTag("ciacola-review-note-input").performTextInput("Check the contrast")
        waitForIdle()
        onNodeWithTag("ciacola-review-queue-button").performClick()
        waitUntil(timeoutMillis = 5_000) { coordinator.pendingSelection == null && isShown("ciacola-review-pin-1") }
        onNodeWithTag("ciacola-review-pin-1").performClick()
        mainClock.advanceTimeBy(250)
        waitForIdle()

        holdEsc(popup = "ciacola-review-pin-popup", below = REVIEW_STAGE)

        assertNull(coordinator.selectedPinCommentId)
        assertEquals(StudioMode.Review, workspace.mode, "the held key does not leave Review")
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
    }
}
