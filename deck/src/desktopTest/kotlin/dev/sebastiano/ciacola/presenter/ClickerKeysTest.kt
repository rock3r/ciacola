package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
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
import dev.sebastiano.ciacola.studio.presenterWindowCommandBindings
import dev.sebastiano.ciacola.studio.shortcutTestHost
import dev.sebastiano.ciacola.studio.storyNavigationBindings
import dev.sebastiano.ciacola.studio.studioKeyTestHost
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.decorateInTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The keys a presentation clicker sends (#327): enter and leave Present, step build steps, blank the screen. */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalJewelApi::class)
class ClickerKeysTest {

    private object OneScreen : DisplayRoutingAdapter {
        override fun screens(): List<DisplayScreenInfo> =
            listOf(DisplayScreenInfo(id = "main", label = "Main", bounds = Rectangle(0, 0, 1920, 1080), isPrimary = true))
        override fun presentStoryOn(screen: DisplayScreenInfo): Boolean = false
        override fun swapAudienceAndPresenter(): Boolean = false
    }

    private fun ComposeUiTest.showStage(): Pair<Animatic, PresenterWindow> {
        val deck = buildFoundationTestStoryboard()
        lateinit var animatic: Animatic
        lateinit var presenterWindow: PresenterWindow
        setContent {
            CompositionLocalProvider(LocalQuickSlideJumpDrawsInline provides true) {
                animatic = rememberAnimatic(storyboard = { deck })
                val overview = rememberOverviewVisibility(initiallyVisible = false)
                presenterWindow = rememberPresenterWindow(
                    animatic = animatic,
                    isStudioOpenProvider = { false },
                    isInspectOpenProvider = { false },
                )
                CompositionLocalProvider(LocalOverviewOpen provides overview.isVisible) {
                    // The Story window's focus root, as production wires it: the keymap host, the
                    // presenter's stage keys and the slide navigation keys.
                    Box(
                        Modifier.size(960.dp, 540.dp)
                            .shortcutTestHost()
                            .then(presenterWindow.stageShortcutBindings)
                            .storyNavigationBindings(
                                animaticProvider = { animatic },
                                isTextInputActive = { false },
                                isStudioOpen = { false },
                                onBeforeNavigate = { presenterWindow.controller.clearCurtain() },
                            ),
                    ) {
                        presenterWindow.decorator.decorateInTheme(isDark = true) {
                            EaselOverview(animatic, visibility = overview) { Easel(animatic) }
                        }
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

        // Studio's stage keys (pin a comment, delete elements) are off while presenting, so they lift it too.
        for (key in listOf(Key.C, Key.Delete)) {
            press(Key.B)
            assertEquals(StageCurtain.Blackout, presenterWindow.controller.curtain)
            press(key)
            assertEquals(StageCurtain.None, presenterWindow.controller.curtain, "$key lifts the curtain")
        }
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
                    .shortcutTestHost()
                    .storyNavigationBindings(
                        animaticProvider = { animatic },
                        isTextInputActive = { false },
                        isStudioOpen = { true },
                    ),
            ) {
                // The stage holds focus during a talk; the bindings sit above it.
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

    private val savedNotes = mutableListOf<String?>()

    private fun ComposeUiTest.showPresenterWindow(
        workspace: StudioWorkspaceController? = null,
    ): Pair<Animatic, PresenterWindow> {
        val deck = buildFoundationTestStoryboard()
        lateinit var animatic: Animatic
        lateinit var presenterWindow: PresenterWindow
        setContent {
            animatic = rememberAnimatic(storyboard = { deck })
            presenterWindow = rememberPresenterWindow(
                animatic = animatic,
                isStudioOpenProvider = { false },
                isInspectOpenProvider = { false },
                documentProvider = workspace?.let { { it.store.document } },
                onSaveSpeakerNote = { _, _, note -> savedNotes.add(note) },
                displayRouter = OneScreen,
                commandBindings = workspace?.let { remember { Modifier.presenterWindowCommandBindings(it) } },
            )
            // The Presenter window's content root: its shortcut host, then the dashboard.
            Box(Modifier.size(1120.dp, 680.dp).shortcutTestHost()) { presenterWindow.Content() }
        }
        // The dashboard takes the keyboard by itself when it opens: it is not a Tab stop and has no
        // focus action of its own.
        waitForIdle()
        return animatic to presenterWindow
    }

    private fun ComposeUiTest.pressOn(tag: String, key: Key) {
        onNodeWithTag(tag).performKeyInput { pressKey(key) }
        waitForIdle()
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
    }

    @Test
    fun thePresenterWindowStepsBuildStepsBlanksAndResumesWithClickerKeys() = runComposeUiTest {
        val (animatic, presenterWindow) = showPresenterWindow()
        val controller = presenterWindow.controller
        val dashboard = "ciacola-presenter-dashboard"
        for (key in listOf(Key.PageDown, Key.Spacebar, Key.Enter, Key.DirectionRight)) {
            val before = animatic.currentIndex
            pressOn(dashboard, key)
            assertSingleSteps(listOf(before, animatic.currentIndex))
        }
        for (key in listOf(Key.PageUp, Key.Backspace, Key.DirectionLeft)) {
            val before = animatic.currentIndex
            pressOn(dashboard, key)
            assertSingleSteps(listOf(animatic.currentIndex, before))
        }

        pressOn(dashboard, Key.Period)
        assertEquals(StageCurtain.Blackout, controller.curtain)
        val held = animatic.currentIndex
        pressOn(dashboard, Key.X)
        assertEquals(StageCurtain.None, controller.curtain)
        assertEquals(held, animatic.currentIndex)
    }

    /** The Presenter window with Studio's commands bound in it, as the app wires them. */
    private fun ComposeUiTest.showPresenterWindowWithStudio(): Pair<StudioWorkspaceController, PresenterController> {
        val store = createLoadedTestDeckStore()
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = AllDocumentDecks.foundation.specimens),
            elementController = DocumentElementInspectorController(store = store),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = AllDocumentDecks.foundation.specimens),
        )
        val presenter = showPresenterWindow(workspace).second.controller
        workspace.isTextInputActiveProvider = { presenter.jumpDialogOpen || presenter.isEditingNotes }
        return workspace to presenter
    }

    @Test
    fun theStartAndStopKeysWorkInThePresenterWindow() = runComposeUiTest {
        val (workspace, presenter) = showPresenterWindowWithStudio()
        val dashboard = "ciacola-presenter-dashboard"

        pressOn(dashboard, Key.F5)
        assertEquals(StudioMode.Present, workspace.mode, "F5 starts presenting")
        pressOn(dashboard, Key.Period)
        assertEquals(StageCurtain.Blackout, presenter.curtain)
        pressOn(dashboard, Key.Escape)
        assertEquals(StageCurtain.None, presenter.curtain)
        assertEquals(StudioMode.Present, workspace.mode, "Esc lifts the curtain first")
        pressOn(dashboard, Key.Escape)
        assertEquals(StudioMode.Edit, workspace.mode, "the next Esc stops presenting")
    }

    @Test
    fun aHeldEscThatClosesTheDisplaysMenuKeepsPresenting() = runComposeUiTest {
        val (workspace, presenter) = showPresenterWindowWithStudio()
        val popup = "ciacola-presenter-displays-popup"
        runOnIdle {
            workspace.switchMode(StudioMode.Present)
            presenter.refreshDisplays()
        }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-displays-button", useUnmergedTree = true).performClick()
        waitForIdle()

        // One physical press, held: the key-down, the auto-repeats, then the key-up, each sent to
        // the menu while it is open and to the dashboard below once it has closed.
        fun menuIsOpen() = onAllNodesWithTag(popup).fetchSemanticsNodes().isNotEmpty()
        assertTrue(menuIsOpen(), "precondition: the Displays menu is open")
        for (type in List(4) { KeyEventType.KeyDown } + KeyEventType.KeyUp) {
            onNodeWithTag(if (menuIsOpen()) popup else "ciacola-presenter-dashboard").performKeyPress(KeyEvent(Key.Escape, type))
            waitForIdle()
        }
        assertFalse(menuIsOpen(), "Esc closes the Displays menu")
        assertEquals(StudioMode.Present, workspace.mode, "and the held key does not stop presenting")
    }

    @Test
    fun theStartKeyWorksWhileEditingNotesAndKeepsTheDraft() = runComposeUiTest {
        val (workspace, presenter) = showPresenterWindowWithStudio()
        val field = "ciacola-presenter-notes-input"
        pressOn("ciacola-presenter-dashboard", Key.N)
        val notes = onNodeWithTag(field)
        notes.performTextReplacement("Draft")

        pressOn(field, Key.F5)
        assertEquals(StudioMode.Present, workspace.mode, "F5 starts presenting from the notes field")
        val index = presenter.animatic.currentIndex
        for (key in listOf(Key.B, Key.W, Key.Period, Key.PageDown)) pressOn(field, key)
        assertEquals(StageCurtain.None, presenter.curtain, "keys that type do not blank the screen")
        assertEquals(index, presenter.animatic.currentIndex, "Page Down stays in the notes")

        notes.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F5) } }
        waitForIdle()
        assertEquals(StudioMode.Edit, workspace.mode, "Shift+F5 stops presenting from the notes field")
        notes.assertIsFocused()
        notes.assertTextEquals("Draft")
        assertEquals(emptyList(), savedNotes)

        val primary = if (StudioKeymap.Default.isMac) Key.MetaLeft else Key.CtrlLeft
        notes.performKeyInput { withKeyDown(primary) { pressKey(Key.Enter) } }
        waitForIdle()
        assertEquals(listOf<String?>("Draft"), savedNotes, "the save key saves the notes")
        assertEquals(StudioMode.Edit, workspace.mode, "and does not start presenting")
    }

    @Test
    fun aHeldEscThatCancelsTheNotesEditKeepsPresenting() = runComposeUiTest {
        val (workspace, presenter) = showPresenterWindowWithStudio()
        runOnIdle { workspace.switchMode(StudioMode.Present) }
        pressOn("ciacola-presenter-dashboard", Key.N)
        assertTrue(presenter.isEditingNotes, "precondition: N edits the notes")
        onNodeWithTag("ciacola-presenter-notes-input").assertIsFocused()

        for (type in List(4) { KeyEventType.KeyDown } + KeyEventType.KeyUp) {
            onRoot().performKeyPress(KeyEvent(Key.Escape, type))
            waitForIdle()
        }
        assertFalse(presenter.isEditingNotes, "Esc cancels the edit")
        assertEquals(StudioMode.Present, workspace.mode, "and the held key does not stop presenting")
    }

    @Test
    fun aFocusedPresenterButtonKeepsSpaceButArrowsStillStep() = runComposeUiTest {
        val (animatic, presenterWindow) = showPresenterWindow()
        val controller = presenterWindow.controller
        val whiteout = "ciacola-presenter-whiteout-button"
        onNodeWithTag(whiteout).requestFocus()
        waitForIdle()

        val before = animatic.currentIndex
        pressOn(whiteout, Key.Spacebar)
        assertEquals(StageCurtain.Whiteout, controller.curtain, "Space activates the focused button")
        assertEquals(before, animatic.currentIndex, "Space on a focused button does not step the deck")

        pressOn(whiteout, Key.DirectionRight)
        assertSingleSteps(listOf(before, animatic.currentIndex))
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
            Box(Modifier.size(800.dp, 500.dp).studioKeyTestHost(workspace)) {
                Box(Modifier.fillMaxSize().focusable().testTag("stage"))
            }
        }
        waitForIdle()
        onNodeWithTag("stage").requestFocus()
        waitForIdle()
        fun send(key: Key, shift: Boolean = false) {
            onNodeWithTag("stage").performKeyInput {
                if (shift) withKeyDown(Key.ShiftLeft) { pressKey(key) } else pressKey(key)
            }
            waitForIdle()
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
        assertEquals(StudioMode.Present, workspace.mode)
        // Esc reaches the end of the stage's Esc chain, which still stops presenting.
        send(Key.Escape)
        assertEquals(StudioMode.Edit, workspace.mode, "Esc still stops presenting")

        // The Timeline moved from F5 to F9.
        waitForIdle()
        val expanded = timelineWindow.timelineExpanded
        send(Key.F9)
        waitForIdle()
        assertEquals(!expanded, timelineWindow.timelineExpanded, "F9 toggles the Timeline tracks")
        assertFalse(workspace.mode == StudioMode.Present)
    }

    @Test
    fun theEscThatClosesTheQuickSlideJumpTakesOneStepPerPress() = runComposeUiTest {
        val deck = buildFoundationTestStoryboard()
        lateinit var presenterWindow: PresenterWindow
        val stageFocus = FocusRequester()
        var escapesReachingTheStage = 0
        setContent {
            CompositionLocalProvider(LocalQuickSlideJumpDrawsInline provides true) {
                val animatic = rememberAnimatic(storyboard = { deck })
                presenterWindow = rememberPresenterWindow(
                    animatic = animatic,
                    isStudioOpenProvider = { false },
                    isInspectOpenProvider = { false },
                    onRestoreStageFocus = { runCatching { stageFocus.requestFocus() }.isSuccess },
                )
                Box(
                    Modifier.size(960.dp, 540.dp)
                        .shortcutTestHost()
                        // Stands in for the rest of the Escape chain (outer, once per press, as Studio binds it).
                        .shortcut(StudioActions.Cancel, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
                            escapesReachingTheStage++
                        }
                        .then(presenterWindow.stageShortcutBindings),
                ) {
                    presenterWindow.decorator.decorateInTheme(isDark = true) {
                        Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag("stage"))
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { stageFocus.requestFocus() }
        waitForIdle()
        val controller = presenterWindow.controller
        fun escape(type: KeyEventType) {
            onRoot().performKeyPress(KeyEvent(Key.Escape, type))
            mainClock.advanceTimeBy(50)
            waitForIdle()
        }
        fun openJump() {
            runOnIdle { controller.openJumpDialog(JumpDialogHost.Story) }
            waitForIdle()
            onNodeWithTag("ciacola-presenter-jump-input").assertIsFocused()
        }

        // A held Esc closes the dialog once; its repeats stay held until release.
        openJump()
        escape(KeyEventType.KeyDown)
        assertFalse(controller.jumpDialogOpen, "the press closes the dialog")
        repeat(3) { escape(KeyEventType.KeyDown) }
        assertEquals(0, escapesReachingTheStage, "the closing press's repeats do not walk on through the chain")
        escape(KeyEventType.KeyUp)

        // A tap closes it, and an immediate second tap runs the next step of the chain.
        openJump()
        escape(KeyEventType.KeyDown)
        escape(KeyEventType.KeyUp)
        assertFalse(controller.jumpDialogOpen)
        escape(KeyEventType.KeyDown)
        escape(KeyEventType.KeyUp)
        assertEquals(1, escapesReachingTheStage, "the next press goes through at once")
    }

    @Test
    fun presentingKeysStayOutOfTheQuickSlideJump() = runComposeUiTest {
        val (animatic, presenterWindow) = showStage()
        runOnIdle { presenterWindow.controller.openJumpDialog(JumpDialogHost.Story) }
        waitForIdle()
        // Focus leaves the text field (a Tab to the dialog's buttons): the arrows still belong to the dialog.
        onNodeWithTag("ciacola-presenter-jump-cancel").requestFocus()
        waitForIdle()
        for (key in listOf(Key.DirectionDown, Key.DirectionRight, Key.DirectionUp, Key.DirectionLeft)) {
            onNodeWithTag("ciacola-presenter-jump-cancel").performKeyInput { pressKey(key) }
            waitForIdle()
        }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertEquals(Storyboard.Index(0, 0), animatic.currentIndex, "the presenting keys must not step slides from the dialog")
        assertTrue(presenterWindow.controller.jumpDialogOpen)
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
