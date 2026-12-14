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
import org.jetbrains.jewel.foundation.InternalJewelApi
import org.jetbrains.jewel.foundation.shortcut.toComposeKeyEvent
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
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.performTextReplacement
import java.awt.event.KeyEvent as AwtKeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * In the in-place text editor, Enter types a new line and never ends the session (#162). One press
 * types one new line: the editor's Enter and the stage's Enter-to-edit share one press latch on the
 * window's shortcut host (#329), so the Enter that opened the editor never types into it.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class, InternalJewelApi::class)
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
    fun enterTypesANewLineOncePerPressAndNeverEndsTheSession() = runComposeUiTest {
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

        // Opened with the mouse: no key press is latched yet. The caret starts at the end.
        runOnIdle { controller.selectNode("s1:headline") }
        onNodeWithTag("test-stage").requestFocus()
        waitForIdle()
        runOnIdle { controller.startInlineTextEdit("s1:headline") }
        waitForIdle()
        val field = onNodeWithTag("ciacola-doc-inline-text-field")
        field.assertIsFocused()

        // A real Enter (key-down, the typed new line, key-up) types one new line and keeps editing.
        field.performKeyPress(awtKey(AwtKeyEvent.KEY_PRESSED, AwtKeyEvent.VK_ENTER, '\n'))
        field.performKeyPress(awtKey(AwtKeyEvent.KEY_TYPED, AwtKeyEvent.VK_UNDEFINED, '\n'))
        waitForIdle()
        assertEquals("s1:headline", controller.inlineEditingNodeId, "Enter never ends the session")
        field.assertTextEquals("Initial\n")

        // The same Enter, still held, repeats: it types nothing more.
        repeat(3) {
            field.performKeyPress(enterDown())
            waitForIdle()
        }
        field.performKeyPress(awtKey(AwtKeyEvent.KEY_RELEASED, AwtKeyEvent.VK_ENTER, '\n'))
        waitForIdle()
        field.assertTextEquals("Initial\n")

        // A fresh press types the next new line; the stage shows it live.
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        field.assertTextEquals("Initial\n\n")
        assertEquals("Initial\n\n", store.document.slides.first().nodes.first().text?.value?.plainText)
        assertEquals("s1:headline", controller.inlineEditingNodeId)
    }

    @Test
    fun spacesTypeIntoTheInlineEditorUnderTheShortcutHost() = runComposeUiTest {
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)

        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(controller = controller, stageScale = 0.5f) {
                        Box(Modifier.fillMaxSize().focusable().testTag("test-stage"))
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { controller.startInlineTextEdit("s1:headline") }
        waitForIdle()
        val field = onNodeWithTag("ciacola-doc-inline-text-field")
        field.assertIsFocused()
        field.performTextReplacement("")
        waitForIdle()

        // What a real keyboard sends for each character: key-down, the typed character, key-up.
        for (char in "a b") {
            val keyCode = if (char == ' ') AwtKeyEvent.VK_SPACE else AwtKeyEvent.getExtendedKeyCodeForChar(char.code)
            field.performKeyPress(awtKey(AwtKeyEvent.KEY_PRESSED, keyCode, char))
            field.performKeyPress(awtKey(AwtKeyEvent.KEY_TYPED, AwtKeyEvent.VK_UNDEFINED, char))
            field.performKeyPress(awtKey(AwtKeyEvent.KEY_RELEASED, keyCode, char))
            waitForIdle()
        }
        field.assertTextEquals("a b")
    }

    private val awtSource = object : java.awt.Component() {}

    private fun awtKey(id: Int, keyCode: Int, char: Char): KeyEvent {
        val location = if (id == AwtKeyEvent.KEY_TYPED) AwtKeyEvent.KEY_LOCATION_UNKNOWN else AwtKeyEvent.KEY_LOCATION_STANDARD
        return AwtKeyEvent(awtSource, id, 0L, 0, keyCode, char, location).toComposeKeyEvent()
    }

    private fun enterDown(): KeyEvent = KeyEvent(Key.Enter, KeyEventType.KeyDown)

    private fun enterUp(): KeyEvent = KeyEvent(Key.Enter, KeyEventType.KeyUp)
}
