package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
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
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A held Enter that commits the inline text editor must not reopen it from the stage: the editor's
 * commit and the stage's Enter-to-edit share one press latch on the window's shortcut host (#329).
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
class InlineEditorHeldEnterTest {
    private val doc = DeckDocument(
        id = "held-enter-doc",
        title = "Held Enter Doc",
        themes = mapOf("dark" to DeckThemeSpec()),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "s1:headline",
                        frame = FrameSpec(x = 120.0, y = 120.0, w = 420.0, h = 80.0),
                        text = TextPayload(value = RichTextValue.Plain("Initial")),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun aHeldEnterThatCommitsAMouseOpenedEditDoesNotReopenIt() = runComposeUiTest {
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        val stageFocusRequester = FocusRequester()

        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(
                        controller = controller,
                        stageScale = 0.5f,
                        onRestoreStageFocus = { runCatching { stageFocusRequester.requestFocus() } },
                    ) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .focusRequester(stageFocusRequester)
                                .focusable()
                                .testTag("test-stage"),
                        )
                    }
                }
            }
        }
        waitForIdle()

        // Opened with the mouse: no key press is latched yet.
        runOnIdle { controller.selectNode("s1:headline") }
        onNodeWithTag("test-stage").requestFocus()
        waitForIdle()
        runOnIdle { controller.startInlineTextEdit("s1:headline") }
        waitForIdle()
        onNodeWithTag("ciacola-doc-inline-text-field").assertIsFocused()

        // Enter goes down and commits; the editor closes and the stage takes the keyboard back.
        onNodeWithTag("ciacola-doc-inline-text-field").performKeyPress(enterDown())
        waitForIdle()
        assertNull(controller.inlineEditingNodeId, "Enter commits the edit")
        onNodeWithTag("test-stage").assertIsFocused()

        // The same Enter, still held, repeats on the stage: it must not reopen the editor.
        repeat(3) {
            onNodeWithTag("test-stage").performKeyPress(enterDown())
            waitForIdle()
        }
        assertNull(controller.inlineEditingNodeId, "The held Enter's repeats must not reopen the editor")

        // Once released, a new Enter edits the selected text again.
        onNodeWithTag("test-stage").performKeyPress(enterUp())
        waitForIdle()
        onNodeWithTag("test-stage").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("s1:headline", controller.inlineEditingNodeId, "A new Enter press edits the text again")
    }

    private fun enterDown(): KeyEvent = KeyEvent(Key.Enter, KeyEventType.KeyDown)

    private fun enterUp(): KeyEvent = KeyEvent(Key.Enter, KeyEventType.KeyUp)
}
