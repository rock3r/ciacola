package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.saveEditShortcut
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Studio's commands go through the keymap (#329): a focused text field no longer hides every
 * shortcut, only the ones it needs (`⌘Z` / `Ctrl+Z` undoes the typing, not the document).
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class StudioKeymapDispatchTest {
    private class Scene(
        val workspace: StudioWorkspaceController,
        val store: DeckDocumentStore,
        val fieldUndoKeys: () -> Int,
        val fieldSubmits: () -> Int,
    )

    /** A stage and an inspector-like text field under the Story window's keys (Linux keymap). */
    private fun ComposeUiTest.showStudio(): Scene {
        val store = createLoadedTestDeckStore()
        store.edit("Rename title") { doc -> doc.copy(title = "Edited Title") }
        assertTrue(store.canUndo)
        val specimens = AllDocumentDecks.foundation.specimens
        val tracker = AuthoringTextInputFocusTracker()
        lateinit var workspace: StudioWorkspaceController
        var fieldUndoKeys = 0
        var fieldSubmits = 0
        setContent {
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = DocumentTimelineController(store = store, specimens = specimens),
                    elementController = DocumentElementInspectorController(store = store, specimens = specimens),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                    isTextInputActiveProvider = { tracker.hasFocusedTextInput },
                    keymap = StudioKeymap(isMac = false),
                )
            }
            var text by remember { mutableStateOf("x = 12") }
            CompositionLocalProvider(LocalAuthoringTextInputTracker provides tracker) {
                Column(Modifier.size(800.dp, 500.dp).studioKeyTestHost(workspace)) {
                    Box(Modifier.size(600.dp, 300.dp).focusable().testTag("stage"))
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier
                            // Like the inspector's text and code fields, it saves with Ctrl+Enter.
                            .saveEditShortcut { fieldSubmits++ }
                            .trackAuthoringTextInputFocus()
                            .onPreviewKeyEvent { ev ->
                                if (ev.type == KeyEventType.KeyDown && ev.key == Key.Z) fieldUndoKeys++
                                false
                            }
                            .testTag("field"),
                    )
                }
            }
        }
        waitForIdle()
        return Scene(workspace, store, { fieldUndoKeys }, { fieldSubmits })
    }

    private fun ComposeUiTest.focus(tag: String) {
        onNodeWithTag(tag).requestFocus()
        waitForIdle()
    }

    @Test
    fun f5StartsPresentingWhileAnInspectorTextFieldHasFocus() = runComposeUiTest {
        val scene = showStudio()
        focus("field")
        assertTrue(scene.workspace.isTextEditingActive, "the field holds the keyboard")

        onNodeWithTag("field").performKeyInput { pressKey(Key.F5) }
        waitForIdle()
        assertEquals(StudioMode.Present, scene.workspace.mode, "a clicker's F5 starts presenting from a focused field")
    }

    @Test
    fun undoInAFocusedTextFieldReachesTheFieldNotTheDocument() = runComposeUiTest {
        val scene = showStudio()
        focus("field")

        onNodeWithTag("field").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Z) } }
        waitForIdle()
        assertEquals("Edited Title", scene.store.document.title, "Ctrl+Z in a field must not undo the document")
        assertEquals(1, scene.fieldUndoKeys(), "the field receives its own Ctrl+Z")
    }

    @Test
    fun undoWithTheStageFocusedUndoesTheDocument() = runComposeUiTest {
        val scene = showStudio()
        focus("stage")

        onNodeWithTag("stage").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Z) } }
        waitForIdle()
        assertEquals(false, scene.store.document.title == "Edited Title", "Ctrl+Z on the stage undoes the document")
        assertEquals(0, scene.fieldUndoKeys())
    }

    @Test
    fun heldClickerNextTogglesPresentingFromTheStage() = runComposeUiTest {
        val scene = showStudio()
        focus("stage")

        onNodeWithTag("stage").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }
        waitForIdle()
        assertEquals(StudioMode.Present, scene.workspace.mode, "Ctrl+Enter, a held clicker button, starts presenting")

        onNodeWithTag("stage").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }
        waitForIdle()
        assertEquals(StudioMode.Edit, scene.workspace.mode, "holding the button again stops presenting")
    }

    @Test
    fun aFocusedEditorsSaveBindingWinsOverTheClickerAction() = runComposeUiTest {
        val scene = showStudio()
        val modeBefore = scene.workspace.mode
        focus("field")

        onNodeWithTag("field").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Enter) } }
        waitForIdle()
        assertEquals(1, scene.fieldSubmits(), "the focused editor's own binding saves")
        assertEquals(modeBefore, scene.workspace.mode, "the nearer binding wins over the window's presenting binding")
    }

    @Test
    fun aHeldClickerStartButtonTogglesOncePerPress() = runComposeUiTest {
        val scene = showStudio()
        focus("stage")

        // Key repeat: several key-downs before the key goes up.
        val stage = onNodeWithTag("stage")
        repeat(3) { stage.performKeyPress(KeyEvent(Key.F5, KeyEventType.KeyDown)) }
        stage.performKeyPress(KeyEvent(Key.F5, KeyEventType.KeyUp))
        waitForIdle()
        assertEquals(StudioMode.Present, scene.workspace.mode, "one press, however long, starts presenting once")

        stage.performKeyPress(KeyEvent(Key.F5, KeyEventType.KeyDown))
        stage.performKeyPress(KeyEvent(Key.F5, KeyEventType.KeyUp))
        waitForIdle()
        assertEquals(StudioMode.Edit, scene.workspace.mode, "the next press stops presenting")
    }
}
