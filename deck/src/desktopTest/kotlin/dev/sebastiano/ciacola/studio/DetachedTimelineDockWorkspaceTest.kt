package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.review.ReviewStageCoordinator
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import dev.sebastiano.ciacola.loadFoundationTestDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Docking the detached timeline back shows the timeline, not the Issues tab it left behind (#203).
 * Edit always has the timeline in one window or the other.
 */
@OptIn(ExperimentalTestApi::class)
class DetachedTimelineDockWorkspaceTest {

    private fun detachedWithIssuesOpen(): Pair<StudioWorkspaceController, DocumentTimelineWindow> {
        val store = DeckDocumentStore(loadFoundationTestDocument(), initialLoad = DeckLoadState.Loaded)
        val timelineController = DocumentTimelineController(store)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = timelineController,
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
        val window = DocumentTimelineWindow(controller = timelineController, initialDocked = false, initialDetachedVisible = true)
        workspace.timelineWindow = window
        workspace.issuesDockOpen = true
        return workspace to window
    }

    @Test
    fun `F6 docks the timeline and selects the Timeline tab`() {
        val (workspace, window) = detachedWithIssuesOpen()
        workspace.toggleDetachedTimeline()
        assertTrue(window.dockedInStoryWindow && window.timelineExpanded && !window.detachedWindowVisible)
        assertFalse(workspace.issuesDockOpen, "the dock shows the timeline, not Issues")
    }

    @Test
    fun `the close button of the window docks the timeline in Edit, and only closes it in Review`() {
        val (edit, window) = detachedWithIssuesOpen()
        window.visible = false
        assertTrue(window.dockedInStoryWindow && window.timelineExpanded && !window.detachedWindowVisible)
        assertTrue(edit.isStudioOnStage, "the stage can still be edited")

        val (review, reviewWindow) = detachedWithIssuesOpen()
        review.switchMode(StudioMode.Review)
        reviewWindow.visible = false
        assertFalse(reviewWindow.dockedInStoryWindow || reviewWindow.detachedWindowVisible)
    }

    @Test
    fun `the Dock button and the menu dock through the same workspace action`() {
        val (workspace, window) = detachedWithIssuesOpen()
        window.requestDockInMainWindow()
        assertTrue(window.dockedInStoryWindow && window.timelineExpanded && !window.detachedWindowVisible)
        assertFalse(workspace.issuesDockOpen, "the dock shows the timeline, not Issues")
    }

    @Test
    fun `an unusable deck closes the window in Edit and leaves the timeline docked`() = runComposeUiTest {
        val (workspace, window) = detachedWithIssuesOpen()
        setContent {
            LaunchedEffect(workspace) { workspace.followDeckUsability() }
            Box(Modifier)
        }
        waitForIdle()
        assertTrue(window.detachedWindowVisible && !window.dockedInStoryWindow, "a usable deck keeps the window")

        for ((name, unusable) in listOf("broken" to brokenStore(), "empty" to emptyStore())) {
            runOnIdle { workspace.store = unusable }
            waitForIdle()
            assertFalse(window.detachedWindowVisible, "the $name deck closes the window")
            runOnIdle { workspace.store = createLoadedTestDeckStore() }
            waitForIdle()
            assertEquals(StudioMode.Edit, workspace.mode)
            assertTrue(workspace.isElementPickingEnabled, "after the $name deck, the stage can be edited")
            assertTrue(window.dockedInStoryWindow && !window.detachedWindowVisible, "the window does not open by itself")
            runOnIdle { workspace.toggleDetachedTimeline() }
            waitForIdle()
            assertTrue(window.detachedWindowVisible && !window.dockedInStoryWindow, "it can be detached again")
        }
    }

    @Test
    fun `an unusable deck closes the window in Review and docks nothing`() = runComposeUiTest {
        val (workspace, window) = detachedWithIssuesOpen()
        setContent {
            LaunchedEffect(workspace) { workspace.followDeckUsability() }
            Box(Modifier)
        }
        runOnIdle { workspace.switchMode(StudioMode.Review) }
        waitForIdle()
        assertTrue(window.detachedWindowVisible, "Review keeps the window")
        runOnIdle { workspace.store = brokenStore() }
        waitForIdle()
        assertFalse(window.dockedInStoryWindow || window.detachedWindowVisible)
    }

    @Test
    fun `Insights Settings from Present goes to Edit with its timeline`() {
        val (workspace, window) = presenting()
        var themeWindow = false
        workspace.designSidecarVisibleProvider = { themeWindow }
        workspace.setDesignSidecarVisible = { themeWindow = it }
        workspace.toggleDesignSystemEditor()
        assertTrue(themeWindow, "Present opens Deck Theme as a side window")

        workspace.openInsightsSettings()
        assertEquals(StudioMode.Edit, workspace.mode)
        assertTrue(workspace.insightsSettingsOpen)
        assertTrue(workspace.isElementPickingEnabled, "the stage can be edited when the dialog closes")
        assertTrue(window.dockedInStoryWindow && !window.detachedWindowVisible)
        assertFalse(themeWindow, "the Deck Theme side window does not become a second dialog")
    }

    @Test
    fun `detaching the timeline from Present does not dock it`() {
        val (workspace, window) = presenting()
        workspace.toggleDetachedTimeline()
        assertEquals(StudioMode.Edit, workspace.mode)
        assertTrue(window.detachedWindowVisible && !window.dockedInStoryWindow)
    }

    /** A show that started from Edit with the timeline detached. Present has the timeline in no window. */
    private fun presenting(): Pair<StudioWorkspaceController, DocumentTimelineWindow> {
        val (workspace, window) = detachedWithIssuesOpen()
        workspace.onEnterCleanShowMode = {
            closeStudioAuthoringChrome(window, workspace.elementController, ReviewStageCoordinator())
        }
        workspace.switchMode(StudioMode.Present)
        assertFalse(window.authoringActive, "Present shows no timeline")
        return workspace to window
    }

    private fun emptyStore(): DeckDocumentStore =
        createLoadedTestDeckStore(loadFoundationTestDocument().copy(slides = emptyList()))

    private fun brokenStore(): DeckDocumentStore = DeckDocumentStore().apply {
        markLoadInvalid(assertIs<DeckDecodeResult.Failure>(DeckDocumentCodec.decode("""{ "format": 1, "slides": [""")).errors)
    }
}
