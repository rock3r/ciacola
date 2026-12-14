package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Esc during a label scrub, and the drag-to-value mapping of whole-number and decimal fields (#504).
 *
 * The Esc rule's step 3 cancels a drag in the inspector. The host rolls back the gesture; the field
 * must then stop editing for the rest of the drag, or each later move would land as its own undo step.
 */
@OptIn(ExperimentalTestApi::class)
class InspectorNumberFieldScrubCancelTest {

    @AfterTest
    fun noScrubLeftOver() {
        NumberFieldScrubs.cancel()
    }

    @Test
    fun aCountMovesAboutOneUnitPerEightDpAndShiftAndAltScaleIt() {
        val count = scrubUnitsPerDp(step = 1.0, unit = 1.0, range = 1.0..99.0)
        assertEquals(0.125, count, 1e-9)
        assertEquals(1.25, count * scrubMultiplier(shift = true, alt = false), 1e-9, "Shift: ten times faster")
        assertEquals(0.0125, count * scrubMultiplier(shift = false, alt = true), 1e-9, "Alt: ten times finer")
        // A wide count range (a seed) is capped at one unit per dp.
        assertEquals(1.0, scrubUnitsPerDp(step = 1.0, unit = 1.0, range = 0.0..9_999.0), 1e-9)
        // A whole-number field with a coarser step keeps a quarter step per dp.
        assertEquals(1.25, scrubUnitsPerDp(step = 5.0, unit = 1.0, range = 0.0..1_000.0), 1e-9)
    }

    @Test
    fun decimalFieldsKeepAQuarterStepPerDpWithTheirPrecisionAsAFloor() {
        assertEquals(0.0125, scrubUnitsPerDp(step = 0.05, unit = 0.01, range = 0.0..1.0), 1e-9)
        assertEquals(0.025, scrubUnitsPerDp(step = 0.1, unit = 0.01, range = 0.05..16.0), 1e-9)
        assertEquals(0.1, scrubUnitsPerDp(step = 0.1, unit = 0.1, range = -1e6..1e6), 1e-9)
    }

    @Test
    fun a20DpDragMovesADecimalFieldByAQuarterStepPerDp() = runComposeUiTest {
        var opacity by mutableDoubleStateOf(0.5)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                InspectorNumberField(
                    label = "Opacity",
                    value = opacity,
                    onValueChange = { v, _ -> opacity = v },
                    tag = "opacity",
                    step = 0.05,
                    range = 0.0..1.0,
                    decimals = 2,
                    modifier = Modifier.width(200.dp),
                )
            }
        }
        val dx = 20f * density.density
        onNodeWithTag("ciacola-scrub-label-opacity", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            moveTo(center + Offset(dx, 0f))
            advanceEventTime(50)
            release()
        }
        waitForIdle()
        assertEquals(0.75, opacity, 1e-9, "20dp × 0.0125 per dp moves 0.5 to 0.75")
    }

    @Test
    fun cancellingAScrubStopsItForTheRestOfTheDragAndCommitsNothing() = runComposeUiTest {
        var times by mutableIntStateOf(3)
        var begins = 0
        var commits = 0
        val changesAfterCancel = mutableListOf<Int>()
        var cancelled = false
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                InspectorNumberField(
                    label = "Times",
                    value = times,
                    onValueChange = { v, _ ->
                        if (cancelled) changesAfterCancel += v
                        times = v
                    },
                    tag = "times",
                    step = 1,
                    range = 1..99,
                    onBeginGesture = { begins++ },
                    onCommitGesture = { commits++ },
                    modifier = Modifier.width(200.dp),
                )
            }
        }
        val label = onNodeWithTag("ciacola-scrub-label-times", useUnmergedTree = true)
        val step = 20f * density.density
        label.performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            moveBy(Offset(step, 0f))
            advanceEventTime(50)
            moveBy(Offset(step, 0f))
            advanceEventTime(50)
        }
        waitForIdle()
        assertTrue(NumberFieldScrubs.isScrubbing, "the drag is a scrub")
        assertTrue(times > 3, "the drag moved the count, was $times")

        // What Esc does: stop the scrub, and the host rolls its gesture back to the value at the press.
        runOnIdle {
            assertTrue(NumberFieldScrubs.cancel())
            cancelled = true
            times = 3
        }
        assertFalse(NumberFieldScrubs.isScrubbing, "a cancelled scrub is no longer in progress")
        assertFalse(NumberFieldScrubs.cancel(), "there is nothing left to cancel")

        label.performMouseInput {
            repeat(4) {
                moveBy(Offset(step, 0f))
                advanceEventTime(50)
            }
            release()
        }
        waitForIdle()
        assertEquals(emptyList(), changesAfterCancel, "the rest of the drag changes nothing")
        assertEquals(3, times)
        assertEquals(1, begins)
        assertEquals(0, commits, "the release does not commit a cancelled gesture")

        // The next drag scrubs and commits as usual.
        label.performMouseInput {
            moveTo(center)
            press()
            advanceEventTime(50)
            moveBy(Offset(step * 2, 0f))
            advanceEventTime(50)
            release()
        }
        waitForIdle()
        assertEquals(2, begins)
        assertEquals(1, commits)
        assertTrue(times > 3, "a new drag scrubs again, was $times")
        assertFalse(NumberFieldScrubs.isScrubbing, "a released scrub is no longer in progress")
    }
}
