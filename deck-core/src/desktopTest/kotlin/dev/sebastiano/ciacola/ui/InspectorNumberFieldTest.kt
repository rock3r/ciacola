package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.test.rightClick
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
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
        setKeymapContent {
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
    fun numPadEnterCommitsLikeEnter() = runComposeUiTest {
        var value by mutableIntStateOf(175)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                InspectorNumberField(
                    label = "Start",
                    value = value,
                    onValueChange = { next, _ -> value = next },
                    tag = "start",
                    modifier = Modifier.width(200.dp),
                )
            }
        }
        val input = onNodeWithTag("ciacola-scrub-input-start", useUnmergedTree = true)
        input.performClick()
        waitForIdle()
        input.performTextInput("321")
        input.performKeyInput { pressKey(Key.NumPadEnter) }
        waitForIdle()
        assertEquals(321, value)
    }

    @Test
    fun arrowsStepADecimalFieldAndShiftStepsTenTimesAsFar() = runComposeUiTest {
        var value by mutableDoubleStateOf(0.2)
        setKeymapContent {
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
    fun aDecimalEntryIsSavedExactlyAsTyped() = runComposeUiTest {
        var value by mutableDoubleStateOf(0.2)
        val changes = mutableListOf<Double>()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                InspectorNumberField(
                    label = "Damping",
                    value = value,
                    onValueChange = { next, _ ->
                        changes += next
                        value = next
                    },
                    tag = "damping",
                    range = 0.0..1.0,
                    step = 0.05,
                    decimals = 2,
                    modifier = Modifier.width(200.dp),
                )
            }
        }
        val input = onNodeWithTag("ciacola-scrub-input-damping", useUnmergedTree = true)
        input.performClick()
        input.performTextReplacement("0.35")
        input.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(listOf(0.35), changes, "not 0.35000000000000003")

        // Typing the same number again is no change, so it adds no undo step.
        input.performTextReplacement("0.3")
        input.performTextReplacement("0.35")
        input.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(listOf(0.35), changes)
    }

    @Test
    fun draggingTheLabelScrubsAsOneGesture() = runComposeUiTest {
        var value by mutableIntStateOf(100)
        val events = mutableListOf<String>()
        setKeymapContent {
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
        onNodeWithTag("ciacola-scrub-label-delay", useUnmergedTree = true).performMouseInput {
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
        assertTrue(value > 100, "dragging the label right raises the value, was $value")
        assertEquals("begin", events.first())
        assertEquals("commit", events.last())
        assertEquals(1, events.count { it == "begin" }, "one gesture per drag: $events")
        assertTrue(events.drop(1).dropLast(1).all { it == "drag" }, "every change inside the drag joins the gesture: $events")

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
    fun draggingInsideTheFieldSelectsTextAndNeverScrubs() = runComposeUiTest {
        var value by mutableIntStateOf(12345)
        val events = mutableListOf<String>()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                InspectorNumberField(
                    label = "Delay",
                    value = value,
                    onValueChange = { next, _ ->
                        events += "change"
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
        val input = onNodeWithTag("ciacola-scrub-input-delay", useUnmergedTree = true)
        fun dragAcrossTheDigits() = input.performMouseInput {
            moveTo(centerRight - Offset(4f, 0f))
            press()
            advanceEventTime(50)
            moveTo(centerRight - Offset(30f, 0f))
            advanceEventTime(50)
            moveTo(centerRight - Offset(60f, 0f))
            advanceEventTime(50)
            release()
        }
        // Unfocused: the drag focuses the field, as a click does, and changes nothing.
        dragAcrossTheDigits()
        waitForIdle()
        assertEquals(12345, value, "a drag inside the field never changes the value")
        assertTrue(events.isEmpty(), "and opens no gesture: $events")
        input.assertIsFocused()

        // Focused, with the caret at the end: the drag selects text.
        input.performKeyInput { pressKey(Key.MoveEnd) }
        waitForIdle()
        assertTrue(input.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange].collapsed)
        dragAcrossTheDigits()
        waitForIdle()
        assertEquals(12345, value, "a drag inside the focused field never changes the value")
        assertTrue(events.isEmpty(), "and opens no gesture: $events")
        val selection = input.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
        assertTrue(!selection.collapsed, "the drag selected text, was $selection")
    }

    @Test
    fun aLinkedHostLabelScrubsTheFieldInOneGesture() = runComposeUiTest {
        var value by mutableIntStateOf(400)
        val events = mutableListOf<String>()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                val link = rememberNumberScrubLink()
                InspectorRow("Period", labelModifier = Modifier.numberScrubLabel(link).testTag("host-label"), modifier = Modifier.width(300.dp)) {
                    InspectorNumberField(
                        label = "",
                        accessibleName = "Period",
                        value = value,
                        onValueChange = { next, inGesture ->
                            events += if (inGesture) "drag" else "set"
                            value = next
                        },
                        tag = "period",
                        step = 50,
                        onBeginGesture = { events += "begin" },
                        onCommitGesture = { events += "commit" },
                        scrubLink = link,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        onNodeWithTag("host-label", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            moveTo(center + Offset(40f, 0f))
            advanceEventTime(50)
            release()
        }
        waitForIdle()
        assertTrue(value > 400, "dragging the row label raises the value, was $value")
        assertEquals(listOf("begin"), events.take(1))
        assertEquals("commit", events.last())
        assertEquals(1, events.count { it == "begin" }, "one gesture per drag: $events")
    }

    private fun ComposeUiTest.dragRight(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).performMouseInput {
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
    }

    /** One field, scrubbed from its own label or from a linked host label, whose enabled state flips. */
    private fun ComposeUiTest.toggledField(startEnabled: Boolean, linked: Boolean): Pair<() -> Int, (Boolean) -> Unit> {
        var value by mutableIntStateOf(100)
        var enabled by mutableStateOf(startEnabled)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                if (linked) {
                    val link = rememberNumberScrubLink()
                    InspectorRow("Period", labelModifier = Modifier.numberScrubLabel(link).testTag("host-label"), modifier = Modifier.width(300.dp)) {
                        InspectorNumberField(
                            accessibleName = "Value",
                            value = value,
                            onValueChange = { next, _ -> value = next },
                            tag = "period",
                            enabled = enabled,
                            scrubLink = link,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    InspectorNumberField(
                        label = "Delay",
                        value = value,
                        onValueChange = { next, _ -> value = next },
                        tag = "delay",
                        enabled = enabled,
                        modifier = Modifier.width(240.dp),
                    )
                }
            }
        }
        waitForIdle()
        return { value } to { next -> enabled = next }
    }

    private fun ComposeUiTest.assertScrubsOnceEnabled(linked: Boolean) {
        val label = if (linked) "host-label" else "ciacola-scrub-label-delay"
        val (value, setEnabled) = toggledField(startEnabled = false, linked = linked)
        dragRight(label)
        assertEquals(100, value(), "a disabled field does not scrub")
        runOnIdle { setEnabled(true) }
        waitForIdle()
        dragRight(label)
        assertTrue(value() > 100, "the field scrubs once enabled, was ${value()}")
    }

    private fun ComposeUiTest.assertStopsScrubbingOnceDisabled(linked: Boolean) {
        val label = if (linked) "host-label" else "ciacola-scrub-label-delay"
        val (value, setEnabled) = toggledField(startEnabled = true, linked = linked)
        runOnIdle { setEnabled(false) }
        waitForIdle()
        dragRight(label)
        assertEquals(100, value(), "a field disabled after it was composed no longer scrubs")
    }

    @Test
    fun aLabelScrubsTheFieldOnceItIsEnabled() = runComposeUiTest { assertScrubsOnceEnabled(linked = false) }

    @Test
    fun aLabelStopsScrubbingTheFieldOnceItIsDisabled() = runComposeUiTest { assertStopsScrubbingOnceDisabled(linked = false) }

    @Test
    fun aLinkedHostLabelScrubsTheFieldOnceItIsEnabled() = runComposeUiTest { assertScrubsOnceEnabled(linked = true) }

    @Test
    fun aLinkedHostLabelStopsScrubbingTheFieldOnceItIsDisabled() = runComposeUiTest { assertStopsScrubbingOnceDisabled(linked = true) }

    @Test
    fun aFiveDigitValueFitsAndTheFieldNeverGoesBelowItsMinimumWidth() = runComposeUiTest {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                InspectorNumberField(accessibleName = "Period", value = 20_000, onValueChange = { _, _ -> }, tag = "period", suffix = "ms", modifier = Modifier.width(40.dp))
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
        setKeymapContent {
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

    @Test
    fun leavingWithoutTypingNeverCommitsTheRoundedDisplay() = runComposeUiTest {
        var commits = 0
        val other = FocusRequester()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Column {
                    InspectorNumberField(
                        label = "X",
                        value = 100.14,
                        onValueChange = { _, _ -> commits++ },
                        tag = "x",
                        range = -1e6..1e6,
                        decimals = 1,
                        modifier = Modifier.width(200.dp),
                    )
                    Box(Modifier.size(20.dp).focusRequester(other).focusable())
                }
            }
        }
        val input = onNodeWithTag("ciacola-scrub-input-x", useUnmergedTree = true)
        input.performClick()
        waitForIdle()
        runOnIdle { other.requestFocus() }
        waitForIdle()
        input.performClick()
        input.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(0, commits, "Tabbing through a field or pressing Enter must not round 100.14 to 100.1")
    }

    @Test
    fun aTypedEntryCommitsOnceWhenTheFieldLeavesTheCompositionWhileFocused() = runComposeUiTest {
        var shown by mutableStateOf(true)
        val commits = mutableListOf<Int>()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                if (shown) {
                    InspectorNumberField(
                        label = "Duration",
                        value = 683,
                        onValueChange = { v, _ -> commits += v },
                        tag = "d",
                        modifier = Modifier.width(200.dp),
                    )
                }
            }
        }
        val input = onNodeWithTag("ciacola-scrub-input-d", useUnmergedTree = true)
        input.performClick()
        waitForIdle()
        input.performTextInput("350")
        waitForIdle()
        runOnIdle { shown = false }
        waitForIdle()
        assertEquals(listOf(350), commits)
    }

    @Test
    fun aTypedEntryGoesToTheTargetItWasTypedForWhenTheTargetChangesBeforeFocusLeaves() = runComposeUiTest {
        var target by mutableStateOf("a")
        val values = mutableMapOf("a" to 683, "b" to 200)
        val other = FocusRequester()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Column {
                    val current = target
                    InspectorNumberField(
                        label = "Duration",
                        value = values.getValue(current),
                        onValueChange = { v, _ -> values[current] = v },
                        tag = "d",
                        modifier = Modifier.width(200.dp),
                    )
                    Box(Modifier.size(20.dp).focusRequester(other).focusable())
                }
            }
        }
        val input = onNodeWithTag("ciacola-scrub-input-d", useUnmergedTree = true)
        input.performClick()
        waitForIdle()
        input.performTextInput("350")
        waitForIdle()
        runOnIdle { target = "b" }
        waitForIdle()
        assertEquals(mapOf("a" to 350, "b" to 200), values.toMap(), "the switch commits the edit to its own target")
        input.assertTextEquals("200")
        runOnIdle { other.requestFocus() }
        waitForIdle()
        assertEquals(mapOf("a" to 350, "b" to 200), values.toMap())
    }

    @Test
    fun aTypedEntryGoesToItsOwnTargetWhenTheEditTargetChangesToOneWithTheSameValue() = runComposeUiTest {
        var target by mutableStateOf("a")
        val values = mutableMapOf("a" to 200, "b" to 200)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                val current = target
                InspectorNumberField(
                    label = "Duration",
                    value = values.getValue(current),
                    onValueChange = { v, _ -> values[current] = v },
                    tag = "d",
                    editTarget = current,
                    modifier = Modifier.width(200.dp),
                )
            }
        }
        val input = onNodeWithTag("ciacola-scrub-input-d", useUnmergedTree = true)
        input.performClick()
        waitForIdle()
        input.performTextInput("350")
        waitForIdle()
        runOnIdle { target = "b" }
        waitForIdle()
        assertEquals(mapOf("a" to 350, "b" to 200), values.toMap(), "the switch commits the edit to its own target")
        input.assertTextEquals("200")
        input.performTextReplacement("420")
        input.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(mapOf("a" to 350, "b" to 420), values.toMap(), "a later edit goes to the target now shown")
    }

    @Test
    fun aTypedEntryLeavingTheCompositionIsCheckedAgainstTheLatestRange() = runComposeUiTest {
        var shown by mutableStateOf(true)
        var max by mutableIntStateOf(500)
        val commits = mutableListOf<Int>()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                if (shown) {
                    InspectorNumberField(
                        label = "Pause",
                        value = 100,
                        range = 0..max,
                        onValueChange = { v, _ -> commits += v },
                        tag = "p",
                        modifier = Modifier.width(200.dp),
                    )
                }
            }
        }
        // The period grows, so the pause may now be longer than the first range allowed.
        runOnIdle { max = 2_000 }
        waitForIdle()
        val input = onNodeWithTag("ciacola-scrub-input-p", useUnmergedTree = true)
        input.performClick()
        waitForIdle()
        input.performTextInput("1500")
        waitForIdle()
        runOnIdle { shown = false }
        waitForIdle()
        assertEquals(listOf(1_500), commits)
    }

    @Test
    fun anUndoWhileFocusedShowsTheNewValueAndLeavingDoesNotCommitTheOldEntryAgain() = runComposeUiTest {
        var value by mutableIntStateOf(100)
        val commits = mutableListOf<Int>()
        val other = FocusRequester()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Column {
                    InspectorNumberField(
                        accessibleName = "Value",
                        value = value,
                        onValueChange = { next, _ ->
                            commits += next
                            value = next
                        },
                        tag = "x",
                        modifier = Modifier.width(200.dp),
                    )
                    Box(Modifier.size(20.dp).focusRequester(other).focusable())
                }
            }
        }
        val input = onNodeWithTag("ciacola-scrub-input-x", useUnmergedTree = true)
        input.performClick()
        input.performTextInput("720")
        input.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        // An undo puts the old value back while the field still has focus.
        runOnIdle { value = 100 }
        waitForIdle()
        input.assertTextEquals("100")
        runOnIdle { other.requestFocus() }
        waitForIdle()
        assertEquals(listOf(720), commits, "leaving must not commit the entry the undo took back")
        assertEquals(100, value)
    }

    @Test
    fun aCommaIsTypedAsADecimalPointAndTrailingZerosCanBeTrimmed() = runComposeUiTest {
        var value by mutableDoubleStateOf(100.0)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                InspectorNumberField(
                    accessibleName = "Value",
                    value = value,
                    onValueChange = { next, _ -> value = next },
                    tag = "x",
                    range = -1e6..1e6,
                    decimals = 1,
                    trimTrailingZeros = true,
                    modifier = Modifier.width(200.dp),
                )
            }
        }
        val input = onNodeWithTag("ciacola-scrub-input-x", useUnmergedTree = true)
        input.assertTextEquals("100")
        input.performClick()
        input.performTextInput("12,5")
        input.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(12.5, value, 1e-9)
        input.assertTextEquals("12.5")
    }

    @Test
    fun withOnNudgeDragsAndArrowsReportAChangeFromTheStartNotAValue() = runComposeUiTest {
        val nudges = mutableListOf<Pair<Double, Boolean>>()
        val values = mutableListOf<Double>()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                InspectorNumberField(
                    label = "Y",
                    value = 0.0,
                    mixed = true,
                    onValueChange = { next, _ -> values += next },
                    onNudge = { delta, inGesture -> nudges += delta to inGesture },
                    tag = "y",
                    range = -1e6..1e6,
                    modifier = Modifier.width(240.dp),
                )
            }
        }
        onNodeWithTag("ciacola-scrub-label-y", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            moveTo(center + Offset(80f, 0f))
            advanceEventTime(50)
            release()
        }
        waitForIdle()
        assertTrue(nudges.isNotEmpty() && nudges.all { it.second }, "a drag nudges inside its gesture: $nudges")
        assertTrue(nudges.last().first > 0.0, "dragging right nudges up from the start: $nudges")
        val input = onNodeWithTag("ciacola-scrub-input-y", useUnmergedTree = true)
        input.performClick()
        input.performKeyInput { pressKey(Key.DirectionDown) }
        waitForIdle()
        assertEquals(-1.0 to false, nudges.last())
        assertTrue(values.isEmpty(), "relative edits never go through onValueChange: $values")
    }

    @Test
    fun tabCommitsTheTypedValueAndMovesToTheNextFieldAndShiftTabComesBack() = runComposeUiTest {
        var first by mutableIntStateOf(100)
        var second by mutableIntStateOf(200)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Column {
                    InspectorNumberField(label = "A", value = first, onValueChange = { v, _ -> first = v }, tag = "a", modifier = Modifier.width(200.dp))
                    InspectorNumberField(label = "B", value = second, onValueChange = { v, _ -> second = v }, tag = "b", modifier = Modifier.width(200.dp))
                }
            }
        }
        val a = onNodeWithTag("ciacola-scrub-input-a", useUnmergedTree = true)
        val b = onNodeWithTag("ciacola-scrub-input-b", useUnmergedTree = true)
        a.performClick()
        waitForIdle()
        a.performTextInput("150")
        a.performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        assertEquals(150, first, "leaving with Tab commits the typed value")
        b.assertIsFocused()
        // Focus arriving from the keyboard selects the value too, so typing replaces it.
        b.performTextInput("250")
        b.performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
        waitForIdle()
        assertEquals(250, second)
        a.assertIsFocused()
        a.assertTextEquals("150")
    }

    @Test
    fun strayKeystrokesAreIgnoredAndAltStepsATenth() = runComposeUiTest {
        var value by mutableDoubleStateOf(1.0)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                InspectorNumberField(
                    label = "S",
                    value = value,
                    onValueChange = { next, _ -> value = next },
                    tag = "s",
                    range = 0.0..10.0,
                    decimals = 1,
                    modifier = Modifier.width(200.dp),
                )
            }
        }
        val input = onNodeWithTag("ciacola-scrub-input-s", useUnmergedTree = true)
        input.assertTextEquals("1.0")
        input.performClick()
        waitForIdle()
        input.performTextInput("2")
        input.performTextInput("x")
        input.performTextInput(".")
        input.performTextInput(".")
        input.performTextInput("5")
        input.performTextInput("5")
        input.assertTextEquals("2.5")
        input.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(2.5, value, 1e-9)
        input.performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.DirectionUp) } }
        waitForIdle()
        assertEquals(2.6, value, 1e-9)
        input.assertTextEquals("2.6")
    }

    @Test
    fun aRightClickResetsAndTheEmptyPlaceholderCanBeRenamed() = runComposeUiTest {
        var resets = 0
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                InspectorNumberField(
                    label = "Line height",
                    value = 0.0,
                    mixed = true,
                    placeholder = "Auto",
                    onValueChange = { _, _ -> },
                    onReset = { resets++ },
                    tag = "lh",
                    modifier = Modifier.width(240.dp),
                )
            }
        }
        onNodeWithTag("ciacola-scrub-placeholder-lh", useUnmergedTree = true).assertTextEquals("Auto")
        onNodeWithTag("ciacola-scrub-box-lh", useUnmergedTree = true).performMouseInput { rightClick(center) }
        waitForIdle()
        assertEquals(1, resets)
    }
}
