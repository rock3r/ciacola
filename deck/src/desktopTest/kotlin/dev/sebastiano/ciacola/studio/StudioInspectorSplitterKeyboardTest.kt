package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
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
}
