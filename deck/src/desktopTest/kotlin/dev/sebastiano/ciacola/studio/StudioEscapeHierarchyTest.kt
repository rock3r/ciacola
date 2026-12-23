package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import dev.bnorm.storyboard.text.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeysDown
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.LocalOverviewCardReorder
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.StageMarquees
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Esc ends at deselect in Edit, returns Present to Edit, and the Overview has its own button and chord (#161). */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class StudioEscapeHierarchyTest {
    private val deck = Storyboard.build(title = "Esc") {
        scene(frames = listOf("a", "b")) { Text("Scene 0") }
        scene(frames = listOf("c")) { Text("Scene 1") }
    }

    /** The slides that a drag in the Overview moved. */
    private val overviewMoves = mutableListOf<Pair<Int, Int>>()

    /**
     * The Story window's key chain: Studio's bindings around a focusable stage that wraps the Easel
     * overview, as the review stage does in production.
     */
    private fun ComposeUiTest.showStudio(): StudioWorkspaceController {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        lateinit var workspace: StudioWorkspaceController
        val stageFocus = FocusRequester()
        setContent {
            val timelineController = remember { DocumentTimelineController(store = store, specimens = specimens) }
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = timelineController,
                    elementController = DocumentElementInspectorController(store = store, specimens = specimens),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                    keymap = StudioKeymap(isMac = false),
                )
            }
            // Docked authoring makes Studio "open", so stage selection (and Esc-to-deselect) applies.
            workspace.timelineWindow = rememberDocumentTimelineWindow(controller = timelineController, initialDocked = true)
            val animatic = rememberAnimatic(storyboard = { deck })
            Box(Modifier.size(800.dp, 500.dp).studioKeyTestHost(workspace)) {
                Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag("stage")) {
                    CompositionLocalProvider(LocalOverviewCardReorder provides { from, to -> overviewMoves += from to to }) {
                        EaselOverview(animatic, visibility = workspace.overview) { Easel(animatic) }
                    }
                }
            }
        }
        runOnIdle {
            workspace.isStageFocusedProvider = { true }
            workspace.onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } }
            stageFocus.requestFocus()
        }
        waitForIdle()
        return workspace
    }

    private fun ComposeUiTest.overviewShown() = onAllNodesWithText("Scene 1").fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
    }

    @Test
    fun `in Edit, Esc stops at deselect and never opens the overview`() = runComposeUiTest {
        val workspace = showStudio()
        runOnIdle { workspace.elementController.selectNode("s1:eyebrow") }
        waitForIdle()
        assertEquals(setOf("s1:eyebrow"), workspace.elementController.selectedNodeIds.toSet())

        press(Key.Escape)
        assertTrue(workspace.elementController.selectedNodeIds.isEmpty(), "the first Esc clears the selection")
        assertEquals(false, workspace.overview.isVisible)

        repeat(2) { press(Key.Escape) }
        assertEquals(false, workspace.overview.isVisible, "further Esc presses stop at deselect")
        assertEquals(false, overviewShown())
        assertEquals(StudioMode.Edit, workspace.mode)

    }

    @Test
    fun `in Review, Esc leaves for Edit as Present does, and never opens the overview`() = runComposeUiTest {
        val workspace = showStudio()
        runOnIdle { workspace.switchMode(StudioMode.Review) }
        waitForIdle()
        press(Key.Escape)
        assertEquals(StudioMode.Edit, workspace.mode, "Esc leaves Review")
        assertEquals(false, workspace.overview.isVisible)
        press(Key.Escape)
        assertEquals(StudioMode.Edit, workspace.mode, "and Edit stops there")
        assertEquals(false, workspace.overview.isVisible)
    }

    @Test
    fun `Esc takes the steps in order - focused dock, then gesture, then the whole selection`() = runComposeUiTest {
        val workspace = showStudio()
        val element = workspace.elementController
        runOnIdle {
            element.selectNode("s1:eyebrow")
            element.selectNode("s1:prose", additive = true)
            element.beginMultiDrag("s1:eyebrow")
            element.updateMultiDrag(12.0, 8.0)
            workspace.issuesDockOpen = true
            workspace.issuesDockHasFocus = true
        }
        waitForIdle()
        assertEquals(setOf("s1:eyebrow", "s1:prose"), element.selectedNodeIds.toSet())

        press(Key.Escape)
        assertEquals(false, workspace.issuesDockOpen, "1: the focused Issues dock closes first")
        assertTrue(element.dragPreviewNodeId != null, "the drag waits for the next press")
        assertEquals(2, element.selectedNodeIds.size)

        press(Key.Escape)
        assertEquals(null, element.dragPreviewNodeId, "2: the drag is cancelled")
        assertEquals(2, element.selectedNodeIds.size, "the selection waits for the next press")

        press(Key.Escape)
        assertTrue(element.selectedNodeIds.isEmpty(), "3: one press clears both selected elements")

        press(Key.Escape)
        assertEquals(StudioMode.Edit, workspace.mode, "4: Edit stops there")
        assertEquals(false, workspace.overview.isVisible)
    }

    @Test
    fun `Esc cancels a marquee before it clears the selection`() = runComposeUiTest {
        val workspace = showStudio()
        val element = workspace.elementController
        val marquee = runOnIdle {
            element.selectNode("s1:eyebrow")
            StageMarquees.begin()
        }
        try {
            waitForIdle()
            press(Key.Escape)
            assertTrue(marquee.cancelled, "the first Esc cancels the marquee")
            assertEquals(setOf("s1:eyebrow"), element.selectedNodeIds.toSet(), "and keeps the selection")

            press(Key.Escape)
            assertTrue(element.selectedNodeIds.isEmpty(), "the next Esc clears it")
        } finally {
            StageMarquees.end(marquee)
        }
    }

    @Test
    fun `Esc closes the Issues dock only while it has focus`() = runComposeUiTest {
        val workspace = showStudio()
        runOnIdle {
            workspace.issuesDockOpen = true
            workspace.elementController.selectNode("s1:eyebrow")
        }
        waitForIdle()
        press(Key.Escape)
        assertEquals(true, workspace.issuesDockOpen, "Esc on the stage leaves an unfocused dock open")
        assertTrue(workspace.elementController.selectedNodeIds.isEmpty(), "and clears the selection instead")

        runOnIdle { workspace.issuesDockHasFocus = true }
        press(Key.Escape)
        assertEquals(false, workspace.issuesDockOpen, "Esc closes the focused dock")
    }

    @Test
    fun `the overview opens with its chord and closes with Esc`() = runComposeUiTest {
        val workspace = showStudio()
        onRoot().performKeyInput { withKeysDown(listOf(Key.CtrlLeft, Key.ShiftLeft)) { pressKey(Key.O) } }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertEquals(true, workspace.overview.isVisible)
        assertTrue(overviewShown())

        press(Key.Escape)
        assertEquals(false, workspace.overview.isVisible, "Esc closes the overview")
        assertEquals(StudioMode.Edit, workspace.mode)
    }

    @Test
    fun `Esc cancels the drag of an overview card before it closes the overview`() = runComposeUiTest {
        val workspace = showStudio()
        runOnIdle { workspace.overview.open() }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        onNodeWithTag("easel-overview-grid-toggle", useUnmergedTree = true).performClick()
        waitForIdle()
        val first = onNodeWithTag("easel-overview-grid-card-0", useUnmergedTree = true).getBoundsInRoot()
        val second = onNodeWithTag("easel-overview-grid-card-1", useUnmergedTree = true).getBoundsInRoot()
        onNodeWithTag("easel-overview-grid-card-0", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            moveBy(Offset((second.left - first.left).toPx(), 0f))
        }
        waitForIdle()

        press(Key.Escape)
        assertEquals(true, workspace.overview.isVisible, "Esc cancels the drag and leaves the overview open")
        onNodeWithTag("easel-overview-grid", useUnmergedTree = true).performMouseInput { release() }
        waitForIdle()
        assertEquals(emptyList(), overviewMoves, "the release moves nothing")

        press(Key.Escape)
        assertEquals(false, workspace.overview.isVisible, "the next Esc closes the overview")
    }

    @Test
    fun `both Jump to Slide keys open the overview's own field`() = runComposeUiTest {
        val workspace = showStudio()
        runOnIdle { workspace.overview.open() }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        for (key in listOf(Key.K, Key.G)) {
            onRoot().performKeyInput { withKeysDown(listOf(Key.CtrlLeft)) { pressKey(key) } }
            waitForIdle()
            assertEquals(true, workspace.overview.isQuickJumpOpen, "Ctrl+$key opens the Jump to Slide field")

            press(Key.Escape)
            assertEquals(false, workspace.overview.isQuickJumpOpen, "Esc closes the field")
            assertEquals(true, workspace.overview.isVisible, "and leaves the overview open")
        }
    }

    @Test
    fun `with a selection, one Esc closes the overview before anything else`() = runComposeUiTest {
        val workspace = showStudio()
        runOnIdle { workspace.elementController.selectNode("s1:eyebrow") }
        waitForIdle()
        onRoot().performKeyInput { withKeysDown(listOf(Key.CtrlLeft, Key.ShiftLeft)) { pressKey(Key.O) } }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertEquals(true, workspace.overview.isVisible)

        press(Key.Escape)
        assertEquals(false, workspace.overview.isVisible, "the first Esc closes the overview")
        assertEquals(setOf("s1:eyebrow"), workspace.elementController.selectedNodeIds.toSet(), "the hidden selection survives")
    }

    @Test
    fun `in Present, Esc returns to Edit even full screen, and only a full screen outside Present opens the overview`() =
        runComposeUiTest {
            val workspace = showStudio()
            runOnIdle { workspace.switchMode(StudioMode.Present) }
            press(Key.Escape)
            assertEquals(StudioMode.Edit, workspace.mode, "Esc returns to Edit as the Present tooltip says")
            assertEquals(false, workspace.overview.isVisible)

            // Present always goes full screen, and a clicker's Esc must still stop the show.
            runOnIdle {
                workspace.switchMode(StudioMode.Present)
                workspace.syncFullscreenPresenting(true)
            }
            press(Key.Escape)
            assertEquals(StudioMode.Edit, workspace.mode, "Esc leaves full screen Present too")
            assertEquals(false, workspace.overview.isVisible, "leaving Present does not open the overview")

            runOnIdle { workspace.syncFullscreenPresenting(true) }
            press(Key.Escape)
            assertEquals(true, workspace.overview.isVisible, "a full screen outside Present keeps Esc for the overview")
            assertEquals(StudioMode.Edit, workspace.mode)
        }

    @Test
    fun `a held Esc toggles the overview once per press in a full screen outside Present`() = runComposeUiTest {
        val workspace = showStudio()
        runOnIdle {
            workspace.elementController.selectNode(null)
            workspace.syncFullscreenPresenting(true)
        }
        waitForIdle()
        // Auto-repeat runs every few tens of milliseconds; a pause lets the Overview's animation finish.
        fun escape(type: KeyEventType, thenMillis: Long = 100) {
            onRoot().performKeyPress(KeyEvent(Key.Escape, type))
            mainClock.advanceTimeBy(thenMillis)
            waitForIdle()
        }
        fun settle() {
            mainClock.advanceTimeBy(1_000)
            waitForIdle()
        }

        escape(KeyEventType.KeyDown)
        settle()
        assertEquals(true, workspace.overview.isVisible, "the key-down opens the overview")
        repeat(3) {
            escape(KeyEventType.KeyDown)
            assertEquals(true, workspace.overview.isVisible, "auto-repeat of the same press must not close it")
        }
        escape(KeyEventType.KeyUp)
        settle()

        escape(KeyEventType.KeyDown)
        assertEquals(false, workspace.overview.isVisible, "a new press closes it")
        repeat(3) {
            escape(KeyEventType.KeyDown)
            assertEquals(false, workspace.overview.isVisible, "auto-repeat of the closing press must not reopen it")
        }
        escape(KeyEventType.KeyUp)
        settle()
        assertEquals(false, workspace.overview.isVisible)
        assertEquals(StudioMode.Edit, workspace.mode)

        // After the release, the next press opens it again.
        escape(KeyEventType.KeyDown)
        assertEquals(true, workspace.overview.isVisible, "a later press opens it again")
        escape(KeyEventType.KeyUp)
    }

    @Test
    fun `a held Esc takes one step of the chain per press`() = runComposeUiTest {
        val workspace = showStudio()
        runOnIdle {
            workspace.switchMode(StudioMode.Present)
            workspace.issuesDockOpen = true
            workspace.issuesDockHasFocus = true
        }
        waitForIdle()
        fun escape(type: KeyEventType) {
            onRoot().performKeyPress(KeyEvent(Key.Escape, type))
            mainClock.advanceTimeBy(1_000)
            waitForIdle()
        }

        escape(KeyEventType.KeyDown)
        assertEquals(false, workspace.issuesDockOpen, "the press closes the focused dock")
        repeat(3) {
            escape(KeyEventType.KeyDown)
            assertEquals(StudioMode.Present, workspace.mode, "its repeats must not go on to leave Present")
        }
        escape(KeyEventType.KeyUp)

        escape(KeyEventType.KeyDown)
        assertEquals(StudioMode.Edit, workspace.mode, "the next press takes the next step")
    }

    @Test
    fun `the App Bar overview button opens the overview and names its chord`() = runComposeUiTest {
        var opened = 0
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_200.dp, 60.dp)) {
                    StudioAppBar(
                        model = StudioAppBarModel(
                            breadcrumb = "Slide 1 of 5",
                            mode = StudioMode.Edit,
                            canUndo = false,
                            canRedo = false,
                            saveState = StudioSaveState.Saved,
                            themeOpen = false,
                            issuesOpen = false,
                            timelineOpen = false,
                            presenterOpen = false,
                            errorCount = 0,
                            warningCount = 0,
                        ),
                        actions = StudioAppBarActions({}, {}, {}, {}, {}, {}, {}, onToggleOverview = { opened++ }),
                        deckSwitcher = { Text("Deck") },
                    )
                }
            }
        }
        waitForIdle()
        val button = onNodeWithTag("ciacola-app-bar-overview")
        assertEquals("Show Overview", button.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
        button.performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        val shortcut = onNodeWithTag("ciacola-tooltip-shortcut", useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.Text].joinToString { it.text }
        assertEquals(StudioKeymap.Default.shortcutText(dev.sebastiano.ciacola.ui.shortcut.StudioActions.Overview), shortcut)
        button.performClick()
        waitForIdle()
        assertEquals(1, opened)
    }
}
