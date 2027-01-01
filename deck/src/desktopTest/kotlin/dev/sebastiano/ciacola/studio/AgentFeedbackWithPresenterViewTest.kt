package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/**
 * An open Presenter View alone does not hide agent feedback. While Studio is in Edit or Review mode,
 * Ask Agent and the review comment composer open as usual. Only a stage in front of an audience
 * (Present mode or fullscreen presenting) keeps them closed.
 */
class AgentFeedbackWithPresenterViewTest {

    private class Fixture {
        val store = DeckDocumentStore(loadFoundationTestDocument(), initialLoad = DeckLoadState.Loaded)
        val element = DocumentElementInspectorController(store)
        val lint = DocumentDeckLintController(store)
        var presenterOpen = false
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = element,
            themeController = DocumentThemeInspectorController(store),
            lintController = lint,
        ).apply { isPresenterVisibleProvider = { presenterOpen } }
        val review = ReviewStageCoordinator()
        val slide = store.document.slides.first { it.nodes.isNotEmpty() }
        val nodeId = slide.nodes.first().id

        init {
            // The same wiring as the app. Unconfined: the composer opens before the call returns.
            wireReviewAndWorkspaceCallbacks(
                reviewStageCoordinator = review,
                stageInspectionRegistry = StageInspectionRegistry(),
                studioWorkspace = workspace,
                reviewWindowHolderProvider = { null },
                appScope = CoroutineScope(Dispatchers.Unconfined),
                isAnyTextInputActive = { false },
                documentRevision = { 0L },
                closeAuthoringChrome = {},
                restoreStageFocus = {},
            )
            element.selectLocation(slide.id, 0)
        }

        fun composerOpens(open: () -> Boolean): Boolean {
            val opened = open()
            val shown = review.pendingSelection != null
            review.dismissActivePopups()
            assertNull(review.pendingSelection)
            return opened && shown
        }
    }

    private val fixtures = mutableListOf<Fixture>()

    private fun fixture(): Fixture = Fixture().also { fixtures += it }

    @AfterTest
    fun closeLint() {
        fixtures.forEach { it.lint.close() }
    }

    @Test
    fun askAgentOpensInEditModeWhileThePresenterViewIsOpen() {
        val f = fixture()
        f.presenterOpen = true
        assertTrue(f.workspace.isAudiencePresenting, "an open Presenter View still pauses background work")
        assertFalse(f.workspace.isStageShownToAudience)
        assertFalse(f.review.isAudiencePresentingProvider(), "review agent feedback is not gated by the Presenter View")

        f.element.selectNode(f.nodeId)
        assertTrue(f.composerOpens { f.workspace.askAgentAbout() }, "Ask Agent about the selection")
        assertTrue(f.composerOpens { f.workspace.reviewAgentRequester.askAbout(null) }, "Ask Agent about the slide")
    }

    @Test
    fun theReviewComposerOpensInReviewModeWhileThePresenterViewIsOpen() {
        val f = fixture()
        f.presenterOpen = true
        f.element.selectNode(f.nodeId)
        f.workspace.switchMode(StudioMode.Review)

        val pin = assertNotNull(f.workspace.onPinReviewComment)
        assertTrue(f.composerOpens { pin() }, "C / ⌘M pins a review comment")
        assertTrue(f.composerOpens { f.workspace.askAgentAbout() }, "Ask Agent in Review mode")
    }

    @Test
    fun presentModeAndFullscreenKeepAgentFeedbackHidden() {
        val f = fixture()
        f.presenterOpen = true
        f.element.selectNode(f.nodeId)

        f.workspace.switchMode(StudioMode.Present)
        assertTrue(f.workspace.isStageShownToAudience)
        assertTrue(f.review.isAudiencePresentingProvider())
        assertFalse(f.workspace.askAgentAbout(), "no Ask Agent in Present mode")
        assertFalse(assertNotNull(f.workspace.onPinReviewComment).invoke(), "no review pin in Present mode")
        assertNull(f.review.pendingSelection)

        // Present mode without the Presenter View is hidden too.
        f.presenterOpen = false
        assertFalse(f.workspace.askAgentAbout())
        assertNull(f.review.pendingSelection)

        // Fullscreen presenting from Edit mode, with or without the Presenter View.
        f.workspace.switchMode(StudioMode.Edit)
        f.workspace.syncFullscreenPresenting(true)
        for (open in listOf(false, true)) {
            f.presenterOpen = open
            assertTrue(f.workspace.isStageShownToAudience)
            assertFalse(f.workspace.askAgentAbout(), "no Ask Agent while fullscreen (Presenter View open: $open)")
            assertNull(f.review.pendingSelection)
        }

        // Back to Edit, windowed: Ask Agent works again.
        f.workspace.syncFullscreenPresenting(false)
        f.element.selectNode(f.nodeId)
        assertTrue(f.composerOpens { f.workspace.askAgentAbout() })
    }

    @Test
    fun holdingCtrlOutlinesNothingDuringAShow() {
        val f = fixture()
        f.workspace.switchMode(StudioMode.Review)
        assertTrue(f.review.holdToInspectAllowedProvider())

        f.workspace.switchMode(StudioMode.Present)
        assertFalse(f.review.holdToInspectAllowedProvider(), "the audience must not see the outline")

        // A full screen show that started from Review, or without Studio.
        f.workspace.switchMode(StudioMode.Review)
        f.workspace.syncFullscreenPresenting(true)
        assertFalse(f.review.holdToInspectAllowedProvider())
        f.workspace.syncFullscreenPresenting(false)
        assertTrue(f.review.holdToInspectAllowedProvider())
    }
}
