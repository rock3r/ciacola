@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.presenter.PresenterController
import dev.sebastiano.ciacola.presenter.StageCurtain
import dev.sebastiano.ciacola.presenter.presenterDashboardShortcutBindings
import dev.sebastiano.ciacola.presenter.presenterStageShortcutBindings
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.shortcut.ObservedShortcutNodes
import dev.sebastiano.ciacola.ui.shortcut.StudioShortcutRoot
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The Studio and Presenter key bindings that moved from `composed {}` to observed `Modifier.Node`s:
 * they read workspace and presenter state in their nodes, so a state change updates them without
 * recomposing the window, and a recomposition with equal inputs keeps every node.
 */
@OptIn(ExperimentalTestApi::class)
class KeyBindingNodesTest {

    private class Fixture(
        val workspace: StudioWorkspaceController,
        val element: DocumentElementInspectorController,
    )

    @Composable
    private fun rememberFixture(store: DeckDocumentStore): Fixture {
        val specimens = AllDocumentDecks.foundation.specimens
        val timelineController = remember { DocumentTimelineController(store = store, specimens = specimens) }
        val element = remember { DocumentElementInspectorController(store = store, specimens = specimens) }
        val workspace = remember {
            StudioWorkspaceController(
                store = store,
                elementController = element,
                themeController = DocumentThemeInspectorController(store = store),
                timelineController = timelineController,
                lintController = DocumentDeckLintController(store = store, specimens = specimens),
            ).apply { isStageFocusedProvider = { true } }
        }
        workspace.timelineWindow = rememberDocumentTimelineWindow(controller = timelineController, initialDocked = true)
        return remember(workspace) { Fixture(workspace, element) }
    }

    private fun ComposeUiTest.press(key: Key) {
        onNodeWithTag("host").performKeyInput { pressKey(key) }
        waitForIdle()
    }

    @Test
    fun studioBindingsFollowWorkspaceStateWithoutRecomposingTheWindow() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        lateinit var fixture: Fixture
        val steps = mutableListOf<Int>()
        val onStepSlide: (Int) -> Unit = { steps += it }
        var compositions = 0
        val focus = FocusRequester()
        setContent {
            fixture = rememberFixture(store)
            val workspace = fixture.workspace
            StudioShortcutRoot(rememberStudioShortcutHost(workspace.keymap), Modifier.size(900.dp, 600.dp)) {
                SideEffect { compositions++ }
                Box(
                    Modifier
                        .fillMaxSize()
                        .studioCommandBindings(workspace)
                        .studioStageBindings(workspace, onStepSlide = onStepSlide)
                        .focusRequester(focus)
                        .focusable()
                        .testTag("host"),
                )
            }
        }
        waitForIdle()
        runOnIdle { focus.requestFocus() }
        waitForIdle()
        val workspace = fixture.workspace
        val composedBefore = compositions

        // ⌘↓ / Ctrl+Down steps a slide in Edit mode only.
        onNodeWithTag("host").performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.DirectionDown) } }
        waitForIdle()
        assertEquals(listOf(1), steps)

        // F5 (the clicker) enters Present; the slide keys turn off without the window recomposing.
        press(Key.F5)
        assertEquals(StudioMode.Present, workspace.mode)
        onNodeWithTag("host").performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.DirectionDown) } }
        waitForIdle()
        assertEquals(listOf(1), steps, "presenting keeps its own navigation keys")

        // Esc, the end of the Escape chain, leaves Present for Edit.
        press(Key.Escape)
        assertEquals(StudioMode.Edit, workspace.mode)

        // A selection turns on the chain's selection step, which is nearer, so Esc clears it.
        val textNode = store.document.slides.first().nodes.first { it.text != null }
        runOnIdle { fixture.element.selectNode(textNode.id) }
        waitForIdle()
        assertTrue(fixture.element.selectedNodeIds.isNotEmpty())
        press(Key.Escape)
        assertTrue(fixture.element.selectedNodeIds.isEmpty(), "Esc clears the whole selection")
        assertEquals(StudioMode.Edit, workspace.mode)

        assertEquals(composedBefore, compositions, "no binding reads workspace state in the window's composition")
    }

    @Test
    fun studioBindingsKeepTheirNodesAcrossRecompositionsWithEqualInputs() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        var tick by mutableIntStateOf(0)
        val onStepSlide: (Int) -> Unit = {}
        lateinit var workspace: StudioWorkspaceController
        setContent {
            workspace = rememberFixture(store).workspace
            StudioShortcutRoot(rememberStudioShortcutHost(workspace.keymap), Modifier.size(900.dp, 600.dp)) {
                tick
                // Not remembered: each recomposition builds the chain again, with equal elements.
                Box(
                    Modifier
                        .fillMaxSize()
                        .studioCommandBindings(workspace)
                        .studioStageBindings(workspace, onStepSlide = onStepSlide)
                        .focusable(),
                )
            }
        }
        waitForIdle()
        val created = ObservedShortcutNodes.createdCount
        repeat(3) {
            runOnIdle { tick++ }
            waitForIdle()
        }
        assertEquals(created, ObservedShortcutNodes.createdCount, "equal inputs keep every binding node")

        assertEquals(Modifier.studioCommandBindings(workspace), Modifier.studioCommandBindings(workspace))
        assertEquals(
            Modifier.studioStageBindings(workspace, onStepSlide = onStepSlide),
            Modifier.studioStageBindings(workspace, onStepSlide = onStepSlide),
        )
        assertNotEquals(
            Modifier.studioStageBindings(workspace, allowStageAuthoringShortcuts = true),
            Modifier.studioStageBindings(workspace, allowStageAuthoringShortcuts = false),
        )
    }

    private class PresenterFixture(val controller: PresenterController, val scope: CoroutineScope)

    private fun ComposeUiTest.showPresenterKeys(
        studioOpen: () -> Boolean,
        dashboard: Boolean,
        dashboardFocused: () -> Boolean = { true },
        recompose: () -> Int = { 0 },
        onComposed: () -> Unit = {},
    ): PresenterFixture {
        val deck = buildFoundationTestStoryboard()
        lateinit var fixture: PresenterFixture
        val focus = FocusRequester()
        setContent {
            val animatic = rememberAnimatic(storyboard = { deck })
            val scope = rememberCoroutineScope()
            fixture = remember { PresenterFixture(PresenterController(animatic, isStudioOpenProvider = studioOpen), scope) }
            StudioShortcutRoot(rememberStudioShortcutHost(), Modifier.size(400.dp, 300.dp)) {
                recompose()
                SideEffect(onComposed)
                val bindings = if (dashboard) {
                    Modifier.presenterDashboardShortcutBindings(fixture.controller, fixture.scope, dashboardFocused())
                } else {
                    Modifier.presenterStageShortcutBindings(fixture.controller)
                }
                Box(Modifier.fillMaxSize().then(bindings).focusRequester(focus).focusable().testTag("host"))
            }
        }
        waitForIdle()
        runOnIdle { focus.requestFocus() }
        waitForIdle()
        return fixture
    }

    @Test
    fun presenterStageKeysFollowShowModeWithoutRecomposingTheWindow() = runComposeUiTest {
        var studioOpen by mutableStateOf(true)
        var compositions = 0
        val fixture = showPresenterKeys(studioOpen = { studioOpen }, dashboard = false, onComposed = { compositions++ })
        val controller = fixture.controller
        val composedBefore = compositions

        press(Key.B)
        assertEquals(StageCurtain.None, controller.curtain, "B does nothing while Studio is open")

        runOnIdle { studioOpen = false }
        waitForIdle()
        press(Key.B)
        assertEquals(StageCurtain.Blackout, controller.curtain, "show mode turns B on")

        // While the curtain is down, an unmodified key with no action of its own only lifts it.
        press(Key.X)
        assertEquals(StageCurtain.None, controller.curtain)

        press(Key.W)
        assertEquals(StageCurtain.Whiteout, controller.curtain)
        press(Key.Escape)
        assertEquals(StageCurtain.None, controller.curtain, "Esc lifts the curtain")

        assertEquals(composedBefore, compositions, "no binding reads presenter state in the window's composition")
    }

    @Test
    fun presenterDashboardKeysFollowTheirInputsAndState() = runComposeUiTest {
        var dashboardFocused by mutableStateOf(false)
        val fixture = showPresenterKeys(studioOpen = { false }, dashboard = true, dashboardFocused = { dashboardFocused })
        val controller = fixture.controller

        press(Key.B)
        assertEquals(StageCurtain.Blackout, controller.curtain)
        press(Key.B)
        assertEquals(StageCurtain.None, controller.curtain, "B toggles the curtain")

        val timerState = controller.timer.runState
        press(Key.T)
        assertNotEquals(timerState, controller.timer.runState, "T toggles the talk timer")

        // While the curtain is down, an unmodified key with no action of its own only lifts it,
        // and Esc lifts it too.
        press(Key.W)
        assertEquals(StageCurtain.Whiteout, controller.curtain)
        press(Key.X)
        assertEquals(StageCurtain.None, controller.curtain)
        press(Key.W)
        press(Key.Escape)
        assertEquals(StageCurtain.None, controller.curtain)

        // A new dashboardFocused reaches the nodes through update(), and keeps them.
        val created = ObservedShortcutNodes.createdCount
        runOnIdle { dashboardFocused = true }
        waitForIdle()
        assertEquals(created, ObservedShortcutNodes.createdCount)
    }

    @Test
    fun presenterBindingsKeepTheirNodesAcrossRecompositionsWithEqualInputs() = runComposeUiTest {
        var tick by mutableIntStateOf(0)
        val stage = showPresenterKeys(studioOpen = { false }, dashboard = false, recompose = { tick })
        val created = ObservedShortcutNodes.createdCount
        repeat(3) {
            runOnIdle { tick++ }
            waitForIdle()
        }
        assertEquals(created, ObservedShortcutNodes.createdCount)

        val controller = stage.controller
        assertEquals(
            Modifier.presenterStageShortcutBindings(controller),
            Modifier.presenterStageShortcutBindings(controller),
        )
        assertEquals(
            Modifier.presenterDashboardShortcutBindings(controller, stage.scope, dashboardFocused = true),
            Modifier.presenterDashboardShortcutBindings(controller, stage.scope, dashboardFocused = true),
        )
        assertNotEquals(
            Modifier.presenterDashboardShortcutBindings(controller, stage.scope, dashboardFocused = true),
            Modifier.presenterDashboardShortcutBindings(controller, stage.scope, dashboardFocused = false),
        )
    }
}
