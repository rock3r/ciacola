package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/** A number typed but not saved yet, when the user goes on with an arrow key, a label drag or a reset. */
@OptIn(ExperimentalTestApi::class)
class InspectorNumberFieldTypedEditTest {
    private var value by mutableDoubleStateOf(10.0)
    private val changes = mutableListOf<Pair<Double, Boolean>>()
    private var unit by mutableStateOf("")

    /** Shows a field at 10 and types [text] in it, without saving. */
    private fun ComposeUiTest.type(text: String) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                InspectorNumberField(
                    label = "Size",
                    value = value,
                    onValueChange = { next, inGesture ->
                        changes += next to inGesture
                        value = next
                    },
                    onReset = { value = 0.0 },
                    tag = "size",
                    suffix = unit,
                    modifier = Modifier.width(240.dp),
                )
            }
        }
        val input = onNodeWithTag("ciacola-scrub-input-size", useUnmergedTree = true)
        input.performClick()
        waitForIdle()
        input.performTextReplacement(text)
        waitForIdle()
        assertEquals(10.0, value, "nothing is saved while typing")
    }

    @Test
    fun anArrowStepsFromTheTypedValueInOneChange() = runComposeUiTest {
        type("50")
        val input = onNodeWithTag("ciacola-scrub-input-size", useUnmergedTree = true)
        input.performKeyInput { pressKey(Key.DirectionUp) }
        waitForIdle()
        assertEquals(listOf(51.0 to false), changes)
        input.assertTextEquals("51")
    }

    @Test
    fun aPastedNumberCanHaveTheUnitOfTheFieldAndSpaces() = runComposeUiTest {
        type("")
        val input = onNodeWithTag("ciacola-scrub-input-size", useUnmergedTree = true)
        fun shownAfterPasting(text: String, unit: String): String {
            this@InspectorNumberFieldTypedEditTest.unit = unit
            input.performTextReplacement("7")
            input.performTextInputSelection(TextRange(0, 1))
            input.performTextInput(text)
            waitForIdle()
            return input.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        }
        for (text in listOf("120 px", "120px", " 120 ", "120 PX\n")) assertEquals("120", shownAfterPasting(text, unit = "px"), "'$text' in px")
        assertEquals("50", shownAfterPasting("50 %", unit = "%"))
        assertEquals("120", shownAfterPasting("120 px", unit = ""), "a field that shows no unit takes slide units")
        for (text in listOf("2 s", "50%", "px", " ", "12 0", "about 12 px")) assertEquals("7", shownAfterPasting(text, unit = "ms"), "'$text' in ms")
    }

    @Test
    fun aLabelDragStartsFromTheTypedValue() = runComposeUiTest {
        type("50")
        onNodeWithTag("ciacola-scrub-label-size", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            moveTo(center + Offset(30.dp.toPx(), 0f))
            advanceEventTime(50)
            release()
        }
        waitForIdle()
        assertEquals(50.0 to false, changes.first(), "the drag saves what was typed first")
        assertEquals(80.0, value, "and then moves on from it")
    }

    @Test
    fun aResetDropsTheTypedValue() = runComposeUiTest {
        type("50")
        onNodeWithTag("ciacola-scrub-box-size", useUnmergedTree = true).performMouseInput { rightClick(center) }
        waitForIdle()
        assertEquals(0.0, value)
        assertEquals(emptyList(), changes, "the typed value is not saved over the reset")
    }
}
