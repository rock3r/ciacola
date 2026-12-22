package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.studioKeyTestHost
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The warm-up notice can be closed with its close button or with Esc while it has focus. A paused
 * notice shows no empty preview, and a small stage gets a small notice that stays on the stage.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class WarmUpNoticeCloseAndCompactTest {

    /** A controller with work left that never draws: paused, or held by the policy. */
    private fun warmingController(paused: Boolean) = PresentationWarmUpController().apply {
        schedule(listOf(WarmUpUnit(0, 0, 0, 0, 1, listOf(0f, 1f), key = "unit")))
        if (paused) togglePause() else heldByPolicy = true
    }

    private fun ComposeUiTest.showNotice(
        controller: PresentationWarmUpController,
        stageWidth: Dp = 900.dp,
        stageHeight: Dp = 600.dp,
        workspace: StudioWorkspaceController? = null,
        stageFocus: FocusRequester = FocusRequester(),
    ) {
        val store = createLoadedTestDeckStore()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                val config = remember {
                    DocumentRenderConfig(themeName = "dark", specimens = AllDocumentDecks.foundation.specimens)
                }
                val session = remember { RenderSession.forPresent(store, freeClockMillis = { 0L }) }
                val warmUp = remember {
                    PresentationWarmUp(controller) { rememberDocumentStoryboard(session = session, config = config) }
                }
                var stage by remember { mutableStateOf<Rect?>(null) }
                val host = workspace?.let { Modifier.studioKeyTestHost(it) } ?: Modifier
                Box(host.size(stageWidth, stageHeight + TIMELINE_HEIGHT)) {
                    Column {
                        Box(
                            Modifier.size(stageWidth, stageHeight)
                                .onGloballyPositioned { stage = it.boundsInWindow() }
                                .focusRequester(stageFocus)
                                .focusable(),
                        )
                        Box(Modifier.fillMaxWidth().height(TIMELINE_HEIGHT))
                    }
                    PresentationWarmUpNoticeLayer(
                        warmUp = warmUp,
                        position = { WarmUpNoticePosition.Default },
                        onPositionChange = {},
                        onPositionCommit = {},
                        onPresentNow = {},
                        modifier = Modifier.matchParentSize(),
                        stageBoundsInWindow = { stage },
                        onFocusChanged = { focused -> workspace?.warmUpNoticeHasFocus = focused },
                    )
                }
            }
        }
        waitForIdle()
    }

    @Test
    fun theCloseButtonClosesTheNoticeAndStopsTheWork() = runComposeUiTest {
        val controller = warmingController(paused = false)
        showNotice(controller)
        onNodeWithTag("ciacola-warmup-close").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-warmup-notice").assertDoesNotExist()
        assertTrue(controller.dismissed)
        controller.heldByPolicy = false
        assertFalse(controller.canRun, "a closed notice draws nothing more")
        controller.reset()
        assertFalse(controller.dismissed, "turning the warm-up off and on shows the notice again")
    }

    @Test
    fun aHeldEscClosesTheFocusedNoticeAndKeepsTheSelection() = runComposeUiTest {
        val controller = warmingController(paused = true)
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
            keymap = StudioKeymap(isMac = false),
        )
        workspace.dismissWarmUpNotice = { controller.dismiss() }
        val stageFocus = FocusRequester()
        workspace.onRestoreStageFocus = { stageFocus.requestFocus() }
        showNotice(controller, workspace = workspace, stageFocus = stageFocus)
        val selected = store.document.slides.first().nodes.first().id
        runOnIdle { workspace.elementController.selectNode(selected) }

        onNodeWithTag("ciacola-warmup-close").requestFocus()
        waitForIdle()
        assertTrue(workspace.warmUpNoticeHasFocus, "focus on the close button is focus in the notice")
        // One physical press, held: the key-down, the auto-repeats, then the key-up.
        for (type in List(4) { KeyEventType.KeyDown } + KeyEventType.KeyUp) {
            onRoot().performKeyPress(KeyEvent(Key.Escape, type))
            waitForIdle()
        }
        assertTrue(controller.dismissed, "Esc closes the focused notice")
        assertEquals(selected, workspace.elementController.selectedNodeId, "and the held key keeps the selection")
        assertFalse(workspace.warmUpNoticeHasFocus)
        onNodeWithTag("ciacola-warmup-notice").assertDoesNotExist()
    }

    @Test
    fun aPausedNoticeShowsNoEmptyPreview() = runComposeUiTest {
        val controller = warmingController(paused = true)
        showNotice(controller)
        onNodeWithTag("ciacola-warmup-status").assertExists()
        onNodeWithTag("ciacola-warmup-preview").assertDoesNotExist()

        controller.togglePause()
        controller.heldByPolicy = true // Resumed, but held, so the test never draws the deck.
        waitForIdle()
        onNodeWithTag("ciacola-warmup-preview").assertExists()
    }

    @Test
    fun aSmallStageGetsASmallNoticeThatStaysOnTheStage() = runComposeUiTest {
        // The stage of the Story window at its 640 × 420 minimum size.
        val controller = warmingController(paused = true)
        showNotice(controller, stageWidth = 380.dp, stageHeight = 230.dp)
        onNodeWithTag("ciacola-warmup-compact").assertExists()
        onNodeWithTag("ciacola-warmup-present-now").assertExists()
        onNodeWithTag("ciacola-warmup-pause").assertExists()
        onNodeWithTag("ciacola-warmup-close").assertExists()
        val notice = onNodeWithTag("ciacola-warmup-notice").getBoundsInRoot()
        assertTrue(notice.bottom <= 230.dp, "the notice stays on the stage, above the timeline ($notice)")
        val area = (notice.right - notice.left).value * (notice.bottom - notice.top).value
        assertTrue(area * 3 < 380f * 230f, "the notice covers less than a third of the stage ($notice)")
    }

    @Test
    fun aLargeStageKeepsTheFullNotice() = runComposeUiTest {
        val controller = warmingController(paused = true)
        showNotice(controller, stageWidth = 1000.dp, stageHeight = 600.dp)
        onNodeWithTag("ciacola-warmup-compact").assertDoesNotExist()
        onNodeWithTag("ciacola-warmup-present-now").assertExists()
        onNodeWithTag("ciacola-warmup-close").assertExists()
    }

    private companion object {
        val TIMELINE_HEIGHT = 120.dp
    }
}
