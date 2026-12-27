package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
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

/** While editing Hebrew on the stage, ← and → move the caret to the side they name. */
@OptIn(ExperimentalTestApi::class)
class InPlaceRightToLeftKeysTest {

    private fun textAfter(start: String, key: Key): String? {
        var result: String? = null
        runComposeUiTest {
            val doc = DeckDocument(
                id = "right-to-left-keys",
                title = "Right-to-left keys",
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
                                text = TextPayload(value = RichTextValue.Plain(start)),
                            ),
                        ),
                    ),
                ),
            )
            val controller = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
                .apply { selectLocation("s1", 0) }
            val stageFocus = FocusRequester()
            setKeymapContent {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(960.dp, 540.dp)) {
                        DocumentStageDirectEditOverlay(
                            controller = controller,
                            stageScale = 0.5f,
                            onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } },
                        ) {
                            Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag("test-stage-root"))
                        }
                    }
                }
            }
            waitForIdle()
            runOnIdle { controller.selectNode("s1:headline") }
            waitForIdle()
            onNodeWithTag("test-stage-root").requestFocus()
            onNodeWithTag("test-stage-root").performKeyInput { pressKey(Key.Enter) }
            waitForIdle()
            // The caret starts at the end of the text.
            onNodeWithTag(FIELD).assertIsFocused()
            onNodeWithTag(FIELD).performKeyInput { pressKey(key) }
            waitForIdle()
            onNodeWithTag(FIELD).performTextInput("-")
            waitForIdle()
            result = controller.store.document.slides.first().nodes.first().text?.value?.plainText
        }
        return result
    }

    @Test
    fun theArrowsFollowTheDirectionOfHebrew() {
        assertEquals("שלו-ם", textAfter("שלום", Key.DirectionRight), "the end of Hebrew is on the left, so → goes back one letter")
        assertEquals("שלום-", textAfter("שלום", Key.DirectionLeft), "nothing is to the left of the end")
    }

    @Test
    fun theArrowsAreUnchangedInLatinText() {
        assertEquals("ab-c", textAfter("abc", Key.DirectionLeft))
        assertEquals("abc-", textAfter("abc", Key.DirectionRight))
    }

    private companion object {
        const val FIELD = "ciacola-doc-inline-text-field"
    }
}
