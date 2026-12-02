package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.rememberOverviewVisibility
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.showModeNavigationCapture
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.decorateInTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** The keys a presentation clicker sends (#327): enter and leave Present, step build steps, blank the screen. */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class ClickerKeysTest {

    private fun ComposeUiTest.showStage(): Pair<Animatic, PresenterWindow> {
        val deck = buildFoundationTestStoryboard()
        lateinit var animatic: Animatic
        lateinit var presenterWindow: PresenterWindow
        setContent {
            animatic = rememberAnimatic(storyboard = { deck })
            val overview = rememberOverviewVisibility(initiallyVisible = false)
            presenterWindow = rememberPresenterWindow(
                animatic = animatic,
                isStudioOpenProvider = { false },
                isInspectOpenProvider = { false },
            )
            Box(Modifier.size(960.dp, 540.dp)) {
                CompositionLocalProvider(LocalOverviewOpen provides overview.isVisible) {
                    presenterWindow.decorator.decorateInTheme(isDark = true) {
                        EaselOverview(animatic, visibility = overview) { Easel(animatic) }
                    }
                }
            }
        }
        waitForIdle()
        return animatic to presenterWindow
    }

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
    }

    @Test
    fun periodBlacksOutAndAnyUnmodifiedKeyResumesWithoutStepping() = runComposeUiTest {
        val (animatic, presenterWindow) = showStage()
        press(Key.Period)
        assertEquals(StageCurtain.Blackout, presenterWindow.controller.curtain)
        // A key with no meaning of its own only lifts the curtain: the deck stays where it was.
        press(Key.X)
        assertEquals(StageCurtain.None, presenterWindow.controller.curtain)
        assertEquals(Storyboard.Index(0, 0), animatic.currentIndex)

        press(Key.W)
        assertEquals(StageCurtain.Whiteout, presenterWindow.controller.curtain)
        press(Key.T)
        assertEquals(StageCurtain.None, presenterWindow.controller.curtain)
        assertEquals(Storyboard.Index(0, 0), animatic.currentIndex)
    }

    @Test
    fun pageDownAndPageUpStepOneBuildStepAtATimeAcrossASlideBoundary() = runComposeUiTest {
        val (animatic, _) = showStage()
        val forward = mutableListOf(animatic.currentIndex)
        while (forward.last().sceneIndex < 1) {
            press(Key.PageDown)
            forward += animatic.currentIndex
            assertTrue(forward.size < 40, "PageDown never reached the second slide: $forward")
        }
        assertSingleSteps(forward)
        assertTrue(forward.size > 2, "the first slide has build steps to step through: $forward")

        val backward = mutableListOf(animatic.currentIndex)
        repeat(forward.size - 1) {
            press(Key.PageUp)
            backward += animatic.currentIndex
        }
        assertEquals(forward.reversed(), backward, "PageUp retraces every build step PageDown took")
    }

    @Test
    fun pageDownStepsABuildStepEvenWithStudioOpen() = runComposeUiTest {
        val deck = buildFoundationTestStoryboard()
        lateinit var animatic: Animatic
        setContent {
            animatic = rememberAnimatic(storyboard = { deck })
            Box(
                Modifier
                    .size(960.dp, 540.dp)
                    .showModeNavigationCapture(
                        animaticProvider = { animatic },
                        isTextInputActive = { false },
                        isStudioOpen = { true },
                    ),
            ) {
                // The stage holds focus during a talk; the capture sits above it.
                Box(Modifier.fillMaxSize().focusable().testTag("stage")) {
                    CiacolaJewelTheme(isDark = true) { Easel(animatic) }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("stage").requestFocus()
        waitForIdle()
        val steps = mutableListOf(animatic.currentIndex)
        repeat(3) {
            press(Key.PageDown)
            steps += animatic.currentIndex
        }
        assertSingleSteps(steps)
        press(Key.PageUp)
        assertEquals(steps[steps.size - 2], animatic.currentIndex)
    }

    @Test
    fun thePresenterWindowStepsBuildStepsBlanksAndResumesWithClickerKeys() = runComposeUiTest {
        val (animatic, presenterWindow) = showStage()
        val controller = presenterWindow.controller
        val scope = CoroutineScope(Dispatchers.Unconfined)
        fun send(key: Key) {
            runOnIdle {
                if (!controller.handlePresenterPreviewKeyEvent(KeyEvent(key, KeyEventType.KeyDown))) {
                    controller.handlePresenterBubbleKeyEvent(KeyEvent(key, KeyEventType.KeyDown), scope)
                }
                controller.handlePresenterBubbleKeyEvent(KeyEvent(key, KeyEventType.KeyUp), scope)
            }
            mainClock.advanceTimeBy(1_000)
            waitForIdle()
        }
        for (key in listOf(Key.PageDown, Key.Spacebar, Key.Enter, Key.DirectionRight)) {
            val before = animatic.currentIndex
            send(key)
            assertSingleSteps(listOf(before, animatic.currentIndex))
        }
        for (key in listOf(Key.PageUp, Key.Backspace, Key.DirectionLeft)) {
            val before = animatic.currentIndex
            send(key)
            assertSingleSteps(listOf(animatic.currentIndex, before))
        }

        send(Key.Period)
        assertEquals(StageCurtain.Blackout, controller.curtain)
        val held = animatic.currentIndex
        send(Key.X)
        assertEquals(StageCurtain.None, controller.curtain)
        assertEquals(held, animatic.currentIndex)
    }

    @Test
    fun f5AndShiftF5EnterAndLeavePresentAndF9TogglesTheTimeline() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        lateinit var workspace: StudioWorkspaceController
        lateinit var timelineWindow: DocumentTimelineWindow
        setContent {
            val timelineController = remember {
                DocumentTimelineController(store = store, specimens = AllDocumentDecks.foundation.specimens)
            }
            timelineWindow = rememberDocumentTimelineWindow(controller = timelineController, initialDocked = true, initialExpanded = true)
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = timelineController,
                    elementController = DocumentElementInspectorController(store = store),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = AllDocumentDecks.foundation.specimens),
                )
            }
            workspace.timelineWindow = timelineWindow
        }
        waitForIdle()
        fun send(key: Key, shift: Boolean = false) = runOnIdle {
            workspace.handleStudioPreviewKey(KeyEvent(key, KeyEventType.KeyDown, isShiftPressed = shift))
            workspace.handleStudioPreviewKey(KeyEvent(key, KeyEventType.KeyUp, isShiftPressed = shift))
        }

        assertEquals(StudioMode.Edit, workspace.mode)
        send(Key.F5)
        assertEquals(StudioMode.Present, workspace.mode, "F5 starts presenting")
        send(Key.F5)
        assertEquals(StudioMode.Edit, workspace.mode, "F5 again stops, so a clicker's one start button toggles")
        send(Key.F5, shift = true)
        assertEquals(StudioMode.Present, workspace.mode, "Shift+F5 starts presenting from the current slide")
        send(Key.F5, shift = true)
        assertEquals(StudioMode.Edit, workspace.mode)
        send(Key.F5)
        // Esc reaches the end of the stage's Esc chain, which still stops presenting.
        runOnIdle { workspace.handleUnhandledEscape() }
        assertEquals(StudioMode.Edit, workspace.mode, "Esc still stops presenting")

        // The Timeline moved from F5 to F9.
        waitForIdle()
        val expanded = timelineWindow.timelineExpanded
        send(Key.F9)
        waitForIdle()
        assertEquals(!expanded, timelineWindow.timelineExpanded, "F9 toggles the Timeline tracks")
        assertFalse(workspace.mode == StudioMode.Present)
    }

    /** Each index is the next build step of the one before: the next frame, or the next slide's first. */
    private fun assertSingleSteps(indices: List<Storyboard.Index>) {
        for ((a, b) in indices.zipWithNext()) {
            val sameSlideNextStep = b.sceneIndex == a.sceneIndex && b.frameIndex == a.frameIndex + 1
            val nextSlideFirstStep = b.sceneIndex == a.sceneIndex + 1 && b.frameIndex == 0
            assertTrue(sameSlideNextStep || nextSlideFirstStep, "$a -> $b is not one build step (all: $indices)")
        }
    }
}
