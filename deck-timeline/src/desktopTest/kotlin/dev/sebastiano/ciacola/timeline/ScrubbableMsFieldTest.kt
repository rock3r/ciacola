package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ScrubbableMsFieldTest {

    @Test
    fun sanitizerRejectsStrayCharactersInsteadOfSplicingThem() {
        assertEquals("12", sanitizeMsFieldEdit("12", "12a", allowNegative = false))
        assertEquals("12", sanitizeMsFieldEdit("12", "12.", allowNegative = false))
        assertEquals("12", sanitizeMsFieldEdit("12", "-12", allowNegative = false))
        assertEquals("-12", sanitizeMsFieldEdit("12", "-12", allowNegative = true))
        assertEquals("-", sanitizeMsFieldEdit("", "-", allowNegative = true))
        assertEquals("-1", sanitizeMsFieldEdit("-1", "--1", allowNegative = true))
        assertEquals("1234567", sanitizeMsFieldEdit("1234567", "12345678", allowNegative = false))
    }

    @Test
    fun parserFlagsOutOfRangeAndNonNumbersInsteadOfClamping() {
        assertEquals(MsFieldInput.Valid(175), parseMsFieldInput("175", 0..20_000))
        assertEquals(MsFieldInput.OutOfRange(175_777), parseMsFieldInput("175777", 0..20_000))
        assertEquals(MsFieldInput.OutOfRange(-5), parseMsFieldInput("-5", 0..20_000))
        assertEquals(MsFieldInput.Valid(-5), parseMsFieldInput("-5", -100..100))
        assertIs<MsFieldInput.Invalid>(parseMsFieldInput("", 0..20_000))
        assertIs<MsFieldInput.Invalid>(parseMsFieldInput("-", -100..100))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun clickingSelectsTheValueSoTypingReplacesItAndOutOfRangeIsNeverCommitted() = runComposeUiTest {
        var value by mutableIntStateOf(175)
        val commits = mutableListOf<Int>()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column {
                    ScrubbableMsField(
                        label = "Start",
                        value = value,
                        onValueChange = { next, _ ->
                            commits += next
                            value = next
                        },
                        tag = "start",
                        modifier = Modifier.width(200.dp),
                    )
                    ScrubbableMsField(label = "Other", value = 0, onValueChange = { _, _ -> }, tag = "other")
                }
            }
        }
        val input = onNodeWithTag("ciacola-scrub-input-start", useUnmergedTree = true)

        // Click + type replaces the value instead of appending to it.
        input.performClick()
        waitForIdle()
        input.assertIsFocused()
        input.performTextInput("777")
        input.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(777, value)

        // Out of range: Enter keeps focus, flags the field and commits nothing.
        input.performTextInput("999")
        input.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(777, value, "An out-of-range entry must not be clamped into the document")
        input.assertIsFocused()
        assertTrue(
            input.fetchSemanticsNode().config.contains(SemanticsProperties.Error),
            "An out-of-range entry must flag the field",
        )

        // Esc reverts the text and leaves the field without committing.
        input.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        input.assertIsNotFocused()
        assertEquals(777, value)
        assertEquals(listOf(777), commits)
    }
}
