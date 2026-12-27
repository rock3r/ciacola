package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ParamSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** A specimen's text parameter must not lose what the author is typing (#202). */
@OptIn(ExperimentalTestApi::class)
class ParamSpecRowsStringFieldTest {
    private val spec = ParamSpec.StringParam(name = "caption", label = "Caption", defaultValue = "Hello")

    private open class NoopEditor : ParamRowEditor {
        override fun isModified(name: String) = false
        override fun setFloat(spec: ParamSpec.FloatParam, value: Float, inGesture: Boolean) = Unit
        override fun setInt(spec: ParamSpec.IntParam, value: Int, inGesture: Boolean) = Unit
        override fun setBoolean(spec: ParamSpec.BooleanParam, value: Boolean) = Unit
        override fun setChoice(spec: ParamSpec.ChoiceParam, value: String) = Unit
        override fun setString(spec: ParamSpec.StringParam, value: String) = Unit
        override fun reset(name: String) = Unit
        override fun beginGesture(label: String) = Unit
        override fun commitGesture() = Unit
    }

    @Test
    fun outsideValueChangeDoesNotOverwriteTextBeingTyped() = runComposeUiTest {
        var values by mutableStateOf<Map<String, JsonElement>>(mapOf("caption" to JsonPrimitive("Hello")))
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.width(320.dp)) {
                    ParamSpecRows(listOf(spec), values, NoopEditor(), tagPrefix = "test", resetKey = "node-1")
                }
            }
        }
        val field = onNodeWithTag("ciacola-test-caption")
        field.performClick()
        field.performTextInput(" world")
        field.assertTextEquals("Hello world")

        // Another edit (undo, hot reload, a live update) changes the stored value while the field has focus.
        values = mapOf("caption" to JsonPrimitive("Changed elsewhere"))
        waitForIdle()

        field.assertTextEquals("Hello world")
    }

    @Test
    fun outsideValueChangeShowsWhenTheFieldIsNotFocused() = runComposeUiTest {
        var values by mutableStateOf<Map<String, JsonElement>>(mapOf("caption" to JsonPrimitive("Hello")))
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.width(320.dp)) {
                    ParamSpecRows(listOf(spec), values, NoopEditor(), tagPrefix = "test", resetKey = "node-1")
                }
            }
        }
        values = mapOf("caption" to JsonPrimitive("Changed elsewhere"))
        waitForIdle()

        onNodeWithTag("ciacola-test-caption").assertTextEquals("Changed elsewhere")
    }

    @Test
    fun outsideValueChangeShowsInAFocusedFieldWithNothingTyped() = runComposeUiTest {
        var values by mutableStateOf<Map<String, JsonElement>>(mapOf("caption" to JsonPrimitive("Hello")))
        val saved = mutableListOf<String>()
        val editor = SavingEditor(saved)
        var key by mutableStateOf("node-1")
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.width(320.dp)) {
                    ParamSpecRows(listOf(spec), values, editor, tagPrefix = "test", resetKey = key)
                }
            }
        }
        val field = onNodeWithTag("ciacola-test-caption")
        field.performClick()

        // An undo of an earlier edit changes the stored value: nothing typed here stands in its way.
        values = mapOf("caption" to JsonPrimitive("Undone"))
        waitForIdle()
        field.assertTextEquals("Undone")

        // Leaving the field must not write the old value back.
        key = "node-2"
        waitForIdle()
        assertEquals(emptyList(), saved)
    }

    @Test
    fun typedTextIsSavedOnceToItsOwnEditorWhenTheSelectionMoves() = runComposeUiTest {
        val values = mapOf<String, JsonElement>("caption" to JsonPrimitive("Hello"))
        val first = mutableListOf<String>()
        val second = mutableListOf<String>()
        val editors = mapOf("node-1" to SavingEditor(first), "node-2" to SavingEditor(second))
        var key by mutableStateOf("node-1")
        setContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.width(320.dp)) {
                    ParamSpecRows(listOf(spec), values, editors.getValue(key), tagPrefix = "test", resetKey = key)
                }
            }
        }
        val field = onNodeWithTag("ciacola-test-caption")
        field.performClick()
        field.performTextInput(" world")
        key = "node-2"
        waitForIdle()

        assertEquals(listOf("Hello world"), first)
        assertEquals(emptyList(), second)
        onNodeWithTag("ciacola-test-caption").assertTextEquals("Hello")
    }

    @Test
    fun enterSavesTheTypedTextOnceAndKeepsTheFocus() = runComposeUiTest {
        var values by mutableStateOf<Map<String, JsonElement>>(mapOf("caption" to JsonPrimitive("Hello")))
        val saved = mutableListOf<String>()
        var key by mutableStateOf("node-1")
        setKeymapContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.width(320.dp)) {
                    ParamSpecRows(listOf(spec), values, SavingEditor(saved), tagPrefix = "test", resetKey = key)
                }
            }
        }
        val field = onNodeWithTag("ciacola-test-caption")
        field.performClick()
        field.performTextInput(" world")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(listOf("Hello world"), saved)
        field.assertIsFocused()

        values = mapOf("caption" to JsonPrimitive("Hello world"))
        key = "node-2"
        waitForIdle()
        assertEquals(listOf("Hello world"), saved, "Leaving the field saves nothing more")
    }

    /** Records each text it is asked to save in [saved]. */
    private class SavingEditor(private val saved: MutableList<String>) : NoopEditor() {
        override fun setString(spec: ParamSpec.StringParam, value: String) {
            saved += value
        }
    }
}
