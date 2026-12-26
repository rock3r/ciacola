package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.presenter.DisplayRoutingAdapter
import dev.sebastiano.ciacola.presenter.DisplayScreenInfo
import dev.sebastiano.ciacola.presenter.PresenterWindow
import dev.sebastiano.ciacola.rememberMainPresenterWindow
import dev.sebastiano.ciacola.rememberStoryShortcutBindings
import dev.sebastiano.ciacola.review.rememberReviewStageCoordinator
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.shortcut.StudioShortcutRoot
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Show ▸ Present on Display and the Displays popup, which both call `PresenterController.presentOnDisplay`. */
@OptIn(ExperimentalTestApi::class)
class PresentOnDisplayTest {

    private class Router(var connected: List<DisplayScreenInfo>) : DisplayRoutingAdapter {
        val events = mutableListOf<String>()

        override fun screens(): List<DisplayScreenInfo> = connected
        override fun presentStoryOn(screen: DisplayScreenInfo): Boolean = events.add("slides:${screen.id}")
        override fun swapAudienceAndPresenter(): Boolean = false
        override fun placePresenterOn(screen: DisplayScreenInfo): Boolean = events.add("presenter:${screen.id}")
        override fun exitStoryFullscreen(): Boolean = events.add("exit")
    }

    private val laptop = DisplayScreenInfo("laptop", "Display 1", Rectangle(0, 0, 1512, 982), isPrimary = true, isBuiltIn = true)
    private val projector =
        DisplayScreenInfo("projector", "Display 2", Rectangle(1512, 0, 1920, 1080), isPrimary = false, isBuiltIn = false)

    private class Shown(val workspace: StudioWorkspaceController, val presenter: PresenterWindow)

    private fun ComposeUiTest.showStudio(router: Router): Shown {
        val store = createLoadedTestDeckStore()
        val timelineController = DocumentTimelineController(store = store)
        val elementController = DocumentElementInspectorController(store = store)
        val timelineWindow = DocumentTimelineWindow(controller = timelineController, initialDocked = true)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = timelineController,
            elementController = elementController,
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store),
        )
        workspace.timelineWindow = timelineWindow
        val storyboard = buildFoundationTestStoryboard()
        lateinit var presenter: PresenterWindow
        setContent {
            val animatic = rememberAnimatic(storyboard = { storyboard })
            presenter = rememberMainPresenterWindow(
                animatic = animatic,
                store = store,
                activeDeck = DeckEntry(id = "foundation", title = "Foundation"),
                currentPreset = DeckThemePreset.StageDark,
                studioWorkspace = workspace,
                elementController = elementController,
                reviewStageCoordinator = rememberReviewStageCoordinator(),
                keyboardController = remember { DocumentKeyboardCaptureController() },
                textInputTracker = remember { AuthoringTextInputFocusTracker() },
                timelineWindow = timelineWindow,
                presenterWindowProvider = { presenter },
                previewStoryboardProvider = null,
                nextPreviewStoryboardProvider = null,
                displayRouter = router,
            )
            // As in Main: the mode starts and stops the show.
            val presentMode = workspace.mode == StudioMode.Present
            LaunchedEffect(presenter, presentMode) {
                if (presentMode) {
                    presenter.controller.startPresenting { presenter.visible = it }
                } else {
                    presenter.controller.stopPresenting()
                }
            }
            val storyKeys = rememberStoryShortcutBindings(workspace, presenter, { animatic }, rememberCoroutineScope())
            for ((tag, keys) in listOf(STORY to storyKeys, PRESENTER to Modifier.presenterWindowCommandBindings(workspace))) {
                StudioShortcutRoot(rememberStudioShortcutHost(workspace.keymap), Modifier.size(100.dp, 40.dp)) {
                    Box(keys) { Box(Modifier.size(100.dp, 40.dp).testTag(tag).focusable()) }
                }
            }
        }
        waitForIdle()
        return Shown(workspace, presenter)
    }

    private fun ComposeUiTest.presentOn(shown: Shown, screen: DisplayScreenInfo): Boolean {
        val accepted = runOnIdle { shown.presenter.controller.presentOnDisplay(screen) }
        waitForIdle()
        return accepted
    }

    private fun ComposeUiTest.pressEscIn(tag: String) {
        onNodeWithTag(tag).requestFocus()
        waitForIdle()
        onNodeWithTag(tag).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
    }

    private fun escEndsAShowThatStartedFromEdit(window: String) = runComposeUiTest {
        val router = Router(listOf(laptop, projector))
        val shown = showStudio(router)

        // Not the screen that the planner picks by itself.
        assertTrue(presentOn(shown, laptop))
        assertEquals(StudioMode.Present, shown.workspace.mode)
        assertEquals(listOf("presenter:projector", "slides:laptop"), router.events)
        assertTrue(shown.presenter.visible)

        pressEscIn(window)
        assertEquals(StudioMode.Edit, shown.workspace.mode)
        assertFalse(shown.workspace.overview.isVisible)
        assertEquals(1, router.events.count { it == "exit" }, "${router.events}")
    }

    @Test
    fun escOnTheSlidesEndsAShowThatStartedOnAChosenScreen() = escEndsAShowThatStartedFromEdit(STORY)

    @Test
    fun escInThePresenterWindowEndsAShowThatStartedOnAChosenScreen() = escEndsAShowThatStartedFromEdit(PRESENTER)

    @Test
    fun whilePresentingItOnlyMovesTheSlidesAndEscStillEndsTheShow() = runComposeUiTest {
        val router = Router(listOf(laptop, projector))
        val shown = showStudio(router)
        runOnIdle { shown.workspace.switchMode(StudioMode.Present) }
        waitForIdle()
        assertEquals(listOf("presenter:laptop", "slides:projector"), router.events)
        router.events.clear()

        assertTrue(presentOn(shown, laptop))
        assertEquals(StudioMode.Present, shown.workspace.mode)
        assertEquals(listOf("slides:laptop"), router.events, "The show does not start again")

        pressEscIn(STORY)
        assertEquals(listOf("slides:laptop", "exit"), router.events)
    }

    @Test
    fun aScreenThatIsGoneStartsNothing() = runComposeUiTest {
        val router = Router(listOf(laptop))
        val shown = showStudio(router)

        assertFalse(presentOn(shown, projector))
        assertEquals(StudioMode.Edit, shown.workspace.mode)
        assertEquals(emptyList(), router.events)
    }

    @Test
    fun withOneScreenItStartsAsF5Does() = runComposeUiTest {
        val router = Router(listOf(laptop))
        val shown = showStudio(router)
        runOnIdle { shown.presenter.visible = true }

        assertTrue(presentOn(shown, laptop))
        assertEquals(StudioMode.Present, shown.workspace.mode)
        assertEquals(listOf("slides:laptop"), router.events)
        assertFalse(shown.presenter.visible, "The slides would cover the Presenter view")
    }

    @Test
    fun theChosenScreenIsUsedByTheNextShow() = runComposeUiTest {
        val router = Router(listOf(laptop, projector))
        val shown = showStudio(router)
        presentOn(shown, laptop)
        pressEscIn(STORY)
        router.events.clear()

        runOnIdle { shown.workspace.switchMode(StudioMode.Present) }
        waitForIdle()
        assertEquals(listOf("presenter:projector", "slides:laptop"), router.events)
    }

    private companion object {
        const val STORY = "present-on-display-story"
        const val PRESENTER = "present-on-display-presenter"
    }
}
