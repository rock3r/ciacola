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
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.performTextReplacement
import dev.sebastiano.ciacola.document.DeckDocumentStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * In the Story window, a held Enter that commits the inline text editor must not reopen it from the
 * stage, even when the commit was ⌘⏎ / Ctrl+Enter and the modifier is released first. The editor is drawn inside the stage, under the window's shortcut root, so the host latches
 * the commit press for the stage's Enter-to-edit binding until it is released (#329).
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
class StudioInlineEditHeldEnterTest {
    /** Studio's stage with a selected text element, as the Story window wires it, focused. */
    private fun ComposeUiTest.mountStage(): Triple<DeckDocumentStore, DocumentElementInspectorController, String> {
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
        return Triple(store, elementController, textNode.id)
    }

    @Test
    fun aHeldEnterThatCommitsTheInlineEditDoesNotReopenItFromTheStage() = runComposeUiTest {
        val (_, elementController, textNodeId) = mountStage()

        // Enter on the stage opens the editor; a fresh Enter in the editor commits it.
        onNodeWithTag("stage").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(textNodeId, elementController.inlineEditingNodeId, "Enter on the stage edits the selected text")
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
        assertEquals(textNodeId, elementController.inlineEditingNodeId, "A new Enter press edits the text again")
    }

    @Test
    fun aModifiedCommitWhoseModifierIsReleasedFirstDoesNotReopenTheEditor() = runComposeUiTest {
        val (store, elementController, textNodeId) = mountStage()
        onNodeWithTag("stage").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(textNodeId, elementController.inlineEditingNodeId, "Enter on the stage edits the selected text")
        val field = onNodeWithTag("ciacola-doc-inline-text-field")
        field.assertIsFocused()
        field.performTextReplacement("Edited")
        waitForIdle()

        // ⌘⏎ / Ctrl+Enter commits; the modifier is released first while Enter stays held.
        field.performKeyInput {
            keyDown(PrimaryModifierKey)
            keyDown(Key.Enter)
        }
        waitForIdle()
        assertNull(elementController.inlineEditingNodeId, "⌘⏎ / Ctrl+Enter commits the edit")
        onNodeWithTag("stage").assertIsFocused()
        onNodeWithTag("stage").performKeyInput { keyUp(PrimaryModifierKey) }
        waitForIdle()

        // The still-held Enter now repeats as a plain Enter: it must not reopen the editor.
        repeat(3) {
            onNodeWithTag("stage").performKeyPress(KeyEvent(Key.Enter, KeyEventType.KeyDown))
            waitForIdle()
            assertNull(elementController.inlineEditingNodeId, "The held Enter's repeats must not reopen the editor")
        }
        val text = store.document.slides.flatMap { it.nodes }.first { it.id == textNodeId }.text?.value?.plainText
        assertEquals("Edited", text, "No second action: the committed text gets no new line")

        // Once released, a new Enter edits the text again.
        onNodeWithTag("stage").performKeyInput { keyUp(Key.Enter) }
        waitForIdle()
        onNodeWithTag("stage").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(textNodeId, elementController.inlineEditingNodeId, "A new Enter press edits the text again")
    }
}
