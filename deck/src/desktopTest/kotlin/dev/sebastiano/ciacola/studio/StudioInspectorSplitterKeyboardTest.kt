package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import org.jetbrains.jewel.foundation.shortcut.shortcut
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.focusable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.test.Test
import kotlin.test.assertEquals

/** The inspector splitter takes focus and resizes the inspector from the keyboard (#200). */
@OptIn(ExperimentalTestApi::class)
class StudioInspectorSplitterKeyboardTest {
    @Test
    fun arrowKeysOnTheFocusedSplitterResizeTheInspectorWithinItsLimits() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        lateinit var workspace: StudioWorkspaceController
        val persisted = mutableListOf<Float>()
        setContent {
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = DocumentTimelineController(store = store, specimens = specimens),
                    elementController = DocumentElementInspectorController(store = store, specimens = specimens),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                    keymap = StudioKeymap(isMac = false),
                ).also { it.onInspectorWidthPersisted = { w -> persisted += w } }
            }
            CiacolaJewelTheme(isDark = false) {
                Row(Modifier.size(900.dp, 400.dp).studioKeyTestHost(workspace)) {
                    StudioInspectorSplitter(workspace)
                }
            }
        }
        val splitter = onNodeWithTag("ciacola-studio-inspector-splitter")
        splitter.requestFocus()
        splitter.assertIsFocused()
        assertEquals(DEFAULT_STUDIO_INSPECTOR_WIDTH_DP, workspace.inspectorWidthDp)

        // The inspector sits on the right: moving the divider left widens it.
        splitter.performKeyInput { pressKey(Key.DirectionLeft) }
        assertEquals(DEFAULT_STUDIO_INSPECTOR_WIDTH_DP + INSPECTOR_SPLITTER_KEY_STEP_DP, workspace.inspectorWidthDp)
        splitter.performKeyInput { pressKey(Key.DirectionRight) }
        splitter.performKeyInput { pressKey(Key.DirectionRight) }
        assertEquals(DEFAULT_STUDIO_INSPECTOR_WIDTH_DP - INSPECTOR_SPLITTER_KEY_STEP_DP, workspace.inspectorWidthDp)
        assertEquals(workspace.inspectorWidthDp, persisted.last())

        repeat(40) { splitter.performKeyInput { pressKey(Key.DirectionRight) } }
        assertEquals(MIN_STUDIO_INSPECTOR_WIDTH_DP, workspace.inspectorWidthDp)
        repeat(40) { splitter.performKeyInput { pressKey(Key.DirectionLeft) } }
        assertEquals(MAX_STUDIO_INSPECTOR_WIDTH_DP, workspace.inspectorWidthDp)
    }

    private class Scene(val workspace: StudioWorkspaceController, val goBacks: () -> Int)

    /** The splitter beside a focusable stage, under a window-level Go Back binding like the Story window's. */
    private fun ComposeUiTest.showSplitterBesideStage(): Scene {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        lateinit var workspace: StudioWorkspaceController
        var goBacks = 0
        setContent {
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = DocumentTimelineController(store = store, specimens = specimens),
                    elementController = DocumentElementInspectorController(store = store, specimens = specimens),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                    keymap = StudioKeymap(isMac = false),
                )
            }
            CiacolaJewelTheme(isDark = false) {
                Row(
                    Modifier
                        .size(900.dp, 400.dp)
                        .shortcutTestHost(workspace.keymap)
                        .shortcut(StudioActions.GoBack) { goBacks++ },
                ) {
                    Box(Modifier.size(600.dp, 400.dp).focusable().testTag("stage"))
                    StudioInspectorSplitter(workspace)
                }
            }
        }
        return Scene(workspace, { goBacks })
    }

    @Test
    fun leftArrowWithFocusOnTheStageLeavesTheSplitterAlone() = runComposeUiTest {
        val scene = showSplitterBesideStage()
        onNodeWithTag("stage").requestFocus()
        onNodeWithTag("stage").performKeyInput { pressKey(Key.DirectionLeft) }

        assertEquals(DEFAULT_STUDIO_INSPECTOR_WIDTH_DP, scene.workspace.inspectorWidthDp)
        assertEquals(1, scene.goBacks(), "Left must reach the window's Go Back, not the splitter")
    }

    @Test
    fun leftArrowGoesBackInPresentEvenWithTheSplitterFocused() = runComposeUiTest {
        val scene = showSplitterBesideStage()
        val splitter = onNodeWithTag("ciacola-studio-inspector-splitter")
        splitter.requestFocus()
        runOnIdle { scene.workspace.switchMode(StudioMode.Present) }
        waitForIdle()

        splitter.performKeyInput { pressKey(Key.DirectionLeft) }

        assertEquals(DEFAULT_STUDIO_INSPECTOR_WIDTH_DP, scene.workspace.inspectorWidthDp)
        assertEquals(1, scene.goBacks(), "In Present, Left must always step back")
    }
}
