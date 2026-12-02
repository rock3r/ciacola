package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentStageDirectEditOverlay
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * In the Story window, a held Enter that commits the inline text editor must not reopen it from the
 * stage. The editor is drawn inside the stage, under the window's shortcut root, so the host latches
 * the commit press for the stage's Enter-to-edit binding until it is released (#329).
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
class StudioInlineEditHeldEnterTest {
    @Test
    fun aHeldEnterThatCommitsTheInlineEditDoesNotReopenItFromTheStage() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        lateinit var elementController: DocumentElementInspectorController
        lateinit var workspace: StudioWorkspaceController
        val stageFocus = FocusRequester()

        setContent {
            val timelineController = remember { DocumentTimelineController(store = store, specimens = specimens) }
            val timelineWindow = rememberDocumentTimelineWindow(controller = timelineController, initialDocked = true)
            elementController = remember { DocumentElementInspectorController(store = store, specimens = specimens) }
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    elementController = elementController,
                    themeController = DocumentThemeInspectorController(store = store),
                    timelineController = timelineController,
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                ).apply {
                    isStageFocusedProvider = { true }
                    this.timelineWindow = timelineWindow
                }
            }
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(900.dp, 600.dp).studioKeyTestHost(workspace, allowStageAuthoringShortcuts = true)) {
                    // As in the Story window: the stage binds the authoring keys, not the overlay.
                    DocumentStageDirectEditOverlay(
                        controller = elementController,
                        stageScale = 0.5f,
                        onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } },
                        ownsStageKeys = false,
                    ) {
                        Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag("stage"))
                    }
                }
            }
        }
        waitForIdle()
        val textNode = store.document.slides.first().nodes.first { it.text != null }
        runOnIdle { elementController.selectNode(textNode.id) }
        onNodeWithTag("stage").requestFocus()
        waitForIdle()

        // Enter on the stage opens the editor; a fresh Enter in the editor commits it.
        onNodeWithTag("stage").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(textNode.id, elementController.inlineEditingNodeId, "Enter on the stage edits the selected text")
        onNodeWithTag("ciacola-doc-inline-text-field").assertIsFocused()
        onNodeWithTag("ciacola-doc-inline-text-field").performKeyPress(KeyEvent(Key.Enter, KeyEventType.KeyDown))
        waitForIdle()
        assertNull(elementController.inlineEditingNodeId, "Enter commits the edit")
        onNodeWithTag("stage").assertIsFocused()

        // That Enter, still held, repeats on the stage: it must not reopen the editor.
        repeat(3) {
            onNodeWithTag("stage").performKeyPress(KeyEvent(Key.Enter, KeyEventType.KeyDown))
            waitForIdle()
            assertNull(elementController.inlineEditingNodeId, "The held Enter's repeats must not reopen the editor")
        }

        // Once released, a new Enter edits the text again.
        onNodeWithTag("stage").performKeyPress(KeyEvent(Key.Enter, KeyEventType.KeyUp))
        waitForIdle()
        onNodeWithTag("stage").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(textNode.id, elementController.inlineEditingNodeId, "A new Enter press edits the text again")
    }
}
