package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.jewel.ui.component.TextField

@OptIn(ExperimentalTestApi::class)
class StudioInsightsModelFieldTest {

    @Test
    fun modelFieldBecomesAnEditableComboBoxOnlyWhenModelsAreListed() = runComposeUiTest {
        val state = TextFieldState("jev-1.14.0")
        var suggestions by mutableStateOf(emptyList<String>())
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(360.dp, 320.dp)) {
                    InsightsModelField(
                        state = state,
                        saved = state.text.toString(),
                        placeholder = "clef-flash",
                        suggestions = suggestions,
                        onCommit = {},
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-insights-model-field").assertExists()
        onNodeWithTag("Jewel.ComboBox.TextField", useUnmergedTree = true).assertDoesNotExist()

        suggestions = listOf("jev-1.12.0", "jev-1.14.0")
        waitForIdle()
        onNodeWithTag("Jewel.ComboBox.TextField", useUnmergedTree = true).assertExists()
        assertEquals("jev-1.14.0", state.text.toString())
    }

    @Test
    fun modelsThatArriveWhileTheUserTypesKeepTheKeyboardInTheField() = runComposeUiTest {
        val state = TextFieldState("")
        val other = TextFieldState("")
        val commits = mutableListOf<String>()
        var suggestions by mutableStateOf(emptyList<String>())
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Column(Modifier.size(360.dp, 320.dp)) {
                    InsightsModelField(
                        state = state,
                        saved = "",
                        placeholder = "clef-flash",
                        suggestions = suggestions,
                        onCommit = { commits += it },
                    )
                    TextField(state = other, modifier = Modifier.testTag("other-field"))
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-insights-model-field").performClick()
        waitForIdle()
        onNode(isFocused()).performTextInput("my-")
        waitForIdle()
        commits.clear()

        // The provider answers in the middle of the name.
        suggestions = listOf("jev-1.12.0", "jev-1.14.0")
        waitForIdle()
        onNode(isFocused()).assertExists("the field keeps the keyboard")
        onNode(isFocused()).performTextInput("model")
        waitForIdle()
        assertEquals("my-model", state.text.toString())
        assertEquals(emptyList(), commits, "half a name is not saved")

        // Leaving the field saves the name, and the suggestions are there.
        onNodeWithTag("other-field").performClick()
        waitForIdle()
        assertEquals("my-model", commits.last())
        onNodeWithTag("Jewel.ComboBox.TextField", useUnmergedTree = true).assertExists()
        assertEquals("my-model", state.text.toString())
    }

    @Test
    fun comboAcceptsFreeTextAndCommitsPickedSuggestions() = runComposeUiTest {
        val state = TextFieldState("")
        val commits = mutableListOf<String>()
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(360.dp, 320.dp)) {
                    InsightsModelField(
                        state = state,
                        saved = state.text.toString(),
                        placeholder = "clef-flash",
                        suggestions = listOf("jev-1.12.0", "jev-1.14.0"),
                        onCommit = { commits += it },
                    )
                }
            }
        }
        waitForIdle()

        val textField = onNodeWithTag("Jewel.ComboBox.TextField", useUnmergedTree = true)
        textField.requestFocus()
        textField.performTextReplacement("my-private-model")
        textField.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("my-private-model", state.text.toString())
        assertEquals("my-private-model", commits.last())

        // Arrow down opens the suggestion popup; clicking a suggestion fills and commits it.
        textField.performKeyInput { pressKey(Key.DirectionDown) }
        waitForIdle()
        onNodeWithTag("ciacola-insights-model-suggestion-jev-1.12.0", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("jev-1.12.0", state.text.toString())
        assertEquals("jev-1.12.0", commits.last())
        onNodeWithTag("ciacola-insights-model-suggestions", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun escPutsTheSavedNameBackInTheCombo() = runComposeUiTest {
        val state = TextFieldState("jev-1.12.0")
        setKeymapContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(360.dp, 320.dp)) {
                    InsightsModelField(
                        state = state,
                        saved = "jev-1.12.0",
                        placeholder = "clef-flash",
                        suggestions = listOf("jev-1.12.0", "jev-1.14.0"),
                        onCommit = {},
                    )
                }
            }
        }
        waitForIdle()

        val textField = onNodeWithTag("Jewel.ComboBox.TextField", useUnmergedTree = true)
        textField.requestFocus()
        textField.performTextReplacement("dropped")
        textField.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertEquals("jev-1.12.0", state.text.toString())
    }
}
