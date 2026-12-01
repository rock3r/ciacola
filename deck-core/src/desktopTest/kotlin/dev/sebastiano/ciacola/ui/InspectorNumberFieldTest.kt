package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The one numeric field of the Design and Animate panes (#150). */
@OptIn(ExperimentalTestApi::class)
class InspectorNumberFieldTest {

    @Test
    fun sanitizerRejectsStrayCharactersInsteadOfSplicingThem() {
        assertEquals("12", sanitizeNumberEdit("12", "12a", allowNegative = false, decimals = 0))
        assertEquals("12", sanitizeNumberEdit("12", "12.", allowNegative = false, decimals = 0))
        assertEquals("12", sanitizeNumberEdit("12", "-12", allowNegative = false, decimals = 0))
        assertEquals("-12", sanitizeNumberEdit("12", "-12", allowNegative = true, decimals = 0))
        assertEquals("-", sanitizeNumberEdit("", "-", allowNegative = true, decimals = 0))
        assertEquals("-1", sanitizeNumberEdit("-1", "--1", allowNegative = true, decimals = 0))
        assertEquals("1234567", sanitizeNumberEdit("1234567", "12345678", allowNegative = false, decimals = 0))
        // Decimal fields take one point, and no more decimals than they show.
        assertEquals("0.", sanitizeNumberEdit("0", "0.", allowNegative = false, decimals = 2))
        assertEquals("0.25", sanitizeNumberEdit("0.2", "0.25", allowNegative = false, decimals = 2))
        assertEquals("0.25", sanitizeNumberEdit("0.25", "0.255", allowNegative = false, decimals = 2))
        assertEquals("0.2", sanitizeNumberEdit("0.2", "0.2.", allowNegative = false, decimals = 2))
    }

    @Test
    fun parserFlagsOutOfRangeAndNonNumbersInsteadOfClamping() {
        assertEquals(NumberFieldInput.Valid(175.0), parseNumberInput("175", 0.0..20_000.0))
        assertEquals(NumberFieldInput.OutOfRange(175_777.0), parseNumberInput("175777", 0.0..20_000.0))
        assertEquals(NumberFieldInput.OutOfRange(-5.0), parseNumberInput("-5", 0.0..20_000.0))
        assertEquals(NumberFieldInput.Valid(-5.0), parseNumberInput("-5", -100.0..100.0))
        assertEquals(NumberFieldInput.Valid(0.42), parseNumberInput("0.42", 0.0..1.0))
        assertIs<NumberFieldInput.Invalid>(parseNumberInput("", 0.0..20_000.0))
        assertIs<NumberFieldInput.Invalid>(parseNumberInput("-", -100.0..100.0))
    }

    @Test
    fun shiftIsTenTimesAndAltATenthOfAStep() {
        assertEquals(10.0, scrubMultiplier(shift = true, alt = false))
        assertEquals(0.1, scrubMultiplier(shift = false, alt = true))
        assertEquals(1.0, scrubMultiplier(shift = false, alt = false))
    }

    @Test
    fun clickingSelectsTheValueSoTypingReplacesItAndOutOfRangeIsNeverCommitted() = runComposeUiTest {
        var value by mutableIntStateOf(175)
        val commits = mutableListOf<Int>()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column {
                    InspectorNumberField(
                        label = "Start",
                        value = value,
                        onValueChange = { next, _ ->
                            commits += next
                            value = next
                        },
                        tag = "start",
                        suffix = "ms",
                        modifier = Modifier.width(200.dp),
                    )
                    InspectorNumberField(label = "Other", value = 0, onValueChange = { _, _ -> }, tag = "other")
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

    @Test
    fun arrowsStepADecimalFieldAndShiftStepsTenTimesAsFar() = runComposeUiTest {
        var value by mutableDoubleStateOf(0.2)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                InspectorNumberField(
                    label = "x1",
                    labelWidth = 18.dp,
                    value = value,
                    onValueChange = { next, _ -> value = next },
                    tag = "x1",
                    range = 0.0..1.0,
                    step = 0.01,
                    decimals = 2,
                    modifier = Modifier.width(120.dp),
                )
            }
        }
        val input = onNodeWithTag("ciacola-scrub-input-x1", useUnmergedTree = true)
        input.assertTextEquals("0.20")
        input.performClick()
        input.performKeyInput { pressKey(Key.DirectionUp) }
        waitForIdle()
        assertEquals(0.21, value, 1e-9)
        input.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.DirectionUp) } }
        waitForIdle()
        assertEquals(0.31, value, 1e-9)
        input.assertTextEquals("0.31")
    }

    @Test
    fun draggingTheUnfocusedFieldScrubsAsOneGestureAndAClickStillFocusesIt() = runComposeUiTest {
        var value by mutableIntStateOf(100)
        val events = mutableListOf<String>()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                InspectorNumberField(
                    label = "Delay",
                    value = value,
                    onValueChange = { next, inGesture ->
                        events += if (inGesture) "drag" else "set"
                        value = next
                    },
                    tag = "delay",
                    suffix = "ms",
                    onBeginGesture = { events += "begin" },
                    onCommitGesture = { events += "commit" },
                    modifier = Modifier.width(240.dp),
                )
            }
        }
        val body = onNodeWithTag("ciacola-scrub-input-delay", useUnmergedTree = true)
        body.performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            moveTo(center + Offset(40f, 0f))
            advanceEventTime(50)
            moveTo(center + Offset(80f, 0f))
            advanceEventTime(50)
            release()
        }
        waitForIdle()
        assertTrue(value > 100, "dragging the field body right raises the value, was $value")
        assertEquals("begin", events.first())
        assertEquals("commit", events.last())
        assertEquals(1, events.count { it == "begin" }, "one gesture per drag: $events")
        assertTrue(events.drop(1).dropLast(1).all { it == "drag" }, "every change inside the drag joins the gesture: $events")
        body.assertIsNotFocused()

        // A click without a drag focuses the field for typing, as before.
        body.performClick()
        waitForIdle()
        body.assertIsFocused()

        // The label scrubs too.
        val before = value
        onNodeWithTag("ciacola-scrub-label-delay", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            moveTo(center + Offset(-60f, 0f))
            advanceEventTime(50)
            release()
        }
        waitForIdle()
        assertTrue(value < before, "dragging the label left lowers the value")
    }

    @Test
    fun aFiveDigitValueFitsAndTheFieldNeverGoesBelowItsMinimumWidth() = runComposeUiTest {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                InspectorNumberField(value = 20_000, onValueChange = { _, _ -> }, tag = "period", suffix = "ms", modifier = Modifier.width(40.dp))
            }
        }
        val box = onNodeWithTag("ciacola-scrub-box-period", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(box.width / density.density >= 56f - 0.5f, "at least 56dp wide, was ${box.width / density.density}")
        onNodeWithTag("ciacola-scrub-input-period", useUnmergedTree = true).assertTextEquals("20000")
    }

    @Test
    fun aScrubUsesTheRangeTheCallerGivesNowNotTheFirstOne() = runComposeUiTest {
        var value by mutableIntStateOf(100)
        var max by mutableIntStateOf(20_000)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                InspectorNumberField(
                    label = "Pause",
                    value = value,
                    onValueChange = { next, _ -> value = next },
                    tag = "pause",
                    range = 0..max,
                    modifier = Modifier.width(240.dp),
                )
            }
        }
        // The bound shrinks after the first composition (a pause can never exceed its loop's period).
        runOnIdle { max = 150 }
        waitForIdle()
        onNodeWithTag("ciacola-scrub-label-pause", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            moveTo(center + Offset(200f, 0f))
            advanceEventTime(50)
            release()
        }
        waitForIdle()
        assertEquals(150, value, "the scrub stops at the current maximum")
    }
}
