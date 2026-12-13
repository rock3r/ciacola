package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The accessible name, the scrub speed and the width of [InspectorNumberField] (#504). */
@OptIn(ExperimentalTestApi::class)
class InspectorNumberFieldNameAndScrubTest {

    private fun hasName(name: String) = SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(name))

    @Test
    fun aLabelledFieldIsNamedByItsLabel() = runComposeUiTest {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                InspectorNumberField(label = "Times", value = 3, onValueChange = { _, _ -> }, tag = "times", modifier = Modifier.width(200.dp))
            }
        }
        onNodeWithTag("ciacola-scrub-input-times", useUnmergedTree = true).assert(hasName("Times"))
    }

    @Test
    fun tableCellsWithoutALabelAreNamedByColumnAndRow() = runComposeUiTest {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Row {
                    InspectorNumberField(label = "", accessibleName = "Delay, Exit", value = 0, onValueChange = { _, _ -> }, tag = "exit-delay", suffix = "ms")
                    InspectorNumberField(label = "", accessibleName = "Duration, Exit", value = 300, onValueChange = { _, _ -> }, tag = "exit-duration", suffix = "ms")
                }
            }
        }
        onNodeWithTag("ciacola-scrub-input-exit-delay", useUnmergedTree = true).assert(hasName("Delay, Exit"))
        onNodeWithTag("ciacola-scrub-input-exit-duration", useUnmergedTree = true).assert(hasName("Duration, Exit"))
    }

    @Test
    fun aFieldWithNoLabelAndNoNameIsRejected() = runComposeUiTest {
        assertFailsWith<IllegalArgumentException> {
            setKeymapContent {
                CiacolaJewelTheme(isDark = true) {
                    InspectorNumberField(label = "", value = 0, onValueChange = { _, _ -> }, tag = "nameless")
                }
            }
            waitForIdle()
        }
    }

    @Test
    fun aSmallCountScrubsAboutOneUnitPerEightDpAndAMillisecondFieldAsBefore() {
        assertEquals(0.125, scrubUnitsPerDp(step = 1.0, unit = 1.0, range = 1.0..99.0), 1e-9)
        assertEquals(0.125, scrubUnitsPerDp(step = 1.0, unit = 1.0, range = 2.0..40.0), 1e-9)
        // A millisecond field with a step of 10 keeps its 2.5 ms per dp.
        assertEquals(2.5, scrubUnitsPerDp(step = 10.0, unit = 1.0, range = 0.0..20_000.0), 1e-9)
        assertEquals(2.5, scrubUnitsPerDp(step = 10.0, unit = 1.0, range = 0.0..1_000.0), 1e-9)
        // A wide whole-number range is never faster than one unit per dp; decimal fields are unchanged.
        assertEquals(0.9, scrubUnitsPerDp(step = 1.0, unit = 1.0, range = -360.0..360.0), 1e-9)
        assertEquals(1.0, scrubUnitsPerDp(step = 1.0, unit = 1.0, range = 0.0..20_000.0), 1e-9)
        assertEquals(0.01, scrubUnitsPerDp(step = 0.01, unit = 0.01, range = 0.0..1.0), 1e-9)
    }

    /** Drags the label of the field [tag] right by [dx] px in one move and returns the value after it. */
    private fun ComposeUiTest.dragLabel(tag: String, dx: Float) {
        onNodeWithTag("ciacola-scrub-label-$tag", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            moveTo(center + Offset(dx, 0f))
            advanceEventTime(50)
            release()
        }
        waitForIdle()
    }

    @Test
    fun a60DpDragMovesTimesBySevenOrSoAndAMillisecondFieldBy150() = runComposeUiTest {
        var times by mutableIntStateOf(3)
        var delay by mutableIntStateOf(100)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                androidx.compose.foundation.layout.Column {
                    InspectorNumberField(
                        label = "Times",
                        value = times,
                        onValueChange = { v, _ -> times = v },
                        tag = "times",
                        step = 1,
                        range = 1..99,
                        modifier = Modifier.width(200.dp),
                    )
                    InspectorNumberField(
                        label = "Delay",
                        value = delay,
                        onValueChange = { v, _ -> delay = v },
                        tag = "delay",
                        suffix = "ms",
                        modifier = Modifier.width(200.dp),
                    )
                }
            }
        }
        val dx = 60f * density.density
        dragLabel("times", dx)
        assertTrue(times in 9..11, "60dp moves a 1..99 count by about 60 / 8 units (3 -> 10), was $times")
        dragLabel("delay", dx)
        assertEquals(250, delay, "60dp moves a millisecond field by 2.5 ms per dp")
    }

    @Test
    fun theWidthSampleHasTheWidestValueUpToFiveDigits() {
        assertEquals("00", numberFieldWidthSample(1.0..99.0, decimals = 0))
        assertEquals("00000", numberFieldWidthSample(0.0..20_000.0, decimals = 0))
        assertEquals("00000", numberFieldWidthSample(0.0..600_000.0, decimals = 0))
        assertEquals("-000", numberFieldWidthSample(-360.0..360.0, decimals = 0))
        assertEquals("-0.00", numberFieldWidthSample(-0.6..1.6, decimals = 2))
        assertEquals("0000.0", numberFieldWidthSample(0.0..1e6, decimals = 1))
    }

    @Test
    fun aDurationCellAndAPhaseColumnHaveRoomForFiveDigitsAndTheUnit() = runComposeUiTest {
        var natural = 0.dp
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                natural = numberFieldNaturalWidth(0.0..20_000.0, decimals = 0, suffix = "ms")
                InspectorNumberField(
                    label = "Duration",
                    labelWidth = InspectorFieldGridDefaults.WordLabelWidth,
                    leading = null,
                    value = 28_350,
                    onValueChange = { _, _ -> },
                    tag = "duration",
                    suffix = "ms",
                    range = 0..60_000,
                    modifier = Modifier.width(
                        InspectorFieldGridDefaults.cellWidth(InspectorFieldGridDefaults.WordLabelWidth, InspectorFieldGridDefaults.TimeFieldWidth),
                    ),
                )
            }
        }
        waitForIdle()
        assertTrue(
            natural <= InspectorFieldGridDefaults.TimeFieldWidth,
            "TimeFieldWidth (${InspectorFieldGridDefaults.TimeFieldWidth}) fits `28350 ms`, which needs $natural",
        )
        val box = onNodeWithTag("ciacola-scrub-box-duration", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val boxDp = Dp(box.width / density.density)
        assertTrue(boxDp >= natural - 0.5.dp, "the Duration box ($boxDp) has room for `28350 ms` ($natural)")
    }
}
