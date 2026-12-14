package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `Tab` in a multi-line field with a named next control (#513), as in the Ask Agent popup.
 *
 * In Studio that popup is a native window, and Jewel gives it the composition locals of the window
 * under it: `LocalFocusManager` there moves focus in that other window. This test stands in a focus
 * manager that only records its calls, so `Tab` must move focus without it.
 */
@OptIn(ExperimentalTestApi::class)
class MultiLineTextFieldTabKeysTest {

    @Test
    fun tabFocusesTheFirstControlOfTheNamedGroupWithoutTheInheritedFocusManager() = runComposeUiTest {
        val otherWindowFocus = RecordingFocusManager()
        val actions = FocusRequester()
        setKeymapContent {
            CompositionLocalProvider(LocalFocusManager provides otherWindowFocus) {
                val state = rememberTextFieldState()
                Column {
                    BasicTextField(
                        state = state,
                        lineLimits = TextFieldLineLimits.MultiLine(),
                        modifier = Modifier.size(200.dp, 60.dp)
                            .multiLineTextFieldTabKeys(state, next = actions)
                            .testTag("note"),
                    )
                    Row(Modifier.focusRequester(actions).focusGroup()) {
                        Box(Modifier.size(20.dp).focusable().testTag("first"))
                        Box(Modifier.size(20.dp).focusable().testTag("second"))
                    }
                }
            }
        }
        val note = onNodeWithTag("note")
        note.performTextInput("hello")
        note.performKeyInput { pressKey(Key.Tab) }
        waitForIdle()

        onNodeWithTag("first").assertIsFocused()
        assertEquals(emptyList(), otherWindowFocus.moves, "Tab must not move focus in the window under the popup")
        val text = note.fetchSemanticsNode().config[SemanticsProperties.EditableText].let(AnnotatedString::text)
        assertEquals("hello", text, "Tab does not type into the field")
    }

    private class RecordingFocusManager : FocusManager {
        val moves = mutableListOf<FocusDirection>()

        override fun clearFocus(force: Boolean) = Unit

        override fun moveFocus(focusDirection: FocusDirection): Boolean {
            moves += focusDirection
            return true
        }
    }
}
