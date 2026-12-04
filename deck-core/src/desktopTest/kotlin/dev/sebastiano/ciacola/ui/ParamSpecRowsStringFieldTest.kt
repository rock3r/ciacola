package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.ParamSpec
import kotlin.test.Test
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** A specimen's text parameter must not lose what the author is typing (#202). */
@OptIn(ExperimentalTestApi::class)
class ParamSpecRowsStringFieldTest {
    private val spec = ParamSpec.StringParam(name = "caption", label = "Caption", defaultValue = "Hello")

    private object NoopEditor : ParamRowEditor {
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
                    ParamSpecRows(listOf(spec), values, NoopEditor, tagPrefix = "test", resetKey = "node-1")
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
                    ParamSpecRows(listOf(spec), values, NoopEditor, tagPrefix = "test", resetKey = "node-1")
                }
            }
        }
        values = mapOf("caption" to JsonPrimitive("Changed elsewhere"))
        waitForIdle()

        onNodeWithTag("ciacola-test-caption").assertTextEquals("Changed elsewhere")
    }
}
