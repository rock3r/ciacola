package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The focus modifiers that moved from `composed {}` to `Modifier.Node` (#234) keep their
 * behaviour: the authoring text-input count, focus callbacks, and the focus ring.
 */
@OptIn(ExperimentalTestApi::class)
class FocusTrackingNodesTest {

    @Test
    fun aTrackedFieldHoldsTheTextInputCountOnlyWhileFocused() = runComposeUiTest {
        val tracker = AuthoringTextInputFocusTracker()
        val field = FocusRequester()
        val other = FocusRequester()
        var shown by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalAuthoringTextInputTracker provides tracker) {
                Column {
                    if (shown) {
                        Box(Modifier.size(10.dp).trackAuthoringTextInputFocus().focusRequester(field).focusable())
                    }
                    Box(Modifier.size(10.dp).focusRequester(other).focusable())
                }
            }
        }
        waitForIdle()
        assertFalse(tracker.hasFocusedTextInput)

        runOnIdle { field.requestFocus() }
        waitForIdle()
        assertTrue(tracker.hasFocusedTextInput, "focus in the field holds the count")

        runOnIdle { other.requestFocus() }
        waitForIdle()
        assertFalse(tracker.hasFocusedTextInput, "focus elsewhere releases it")

        runOnIdle { field.requestFocus() }
        waitForIdle()
        assertTrue(tracker.hasFocusedTextInput)
        runOnIdle { shown = false }
        waitForIdle()
        assertFalse(tracker.hasFocusedTextInput, "a field removed while focused releases its count")
    }

    @Test
    fun aWindowsOwnTrackerCountsItsFieldsInTheSharedOneButNotTheOtherWayRound() {
        val shared = AuthoringTextInputFocusTracker()
        val window = AuthoringTextInputFocusTracker(parent = shared)

        shared.onFocusAcquired()
        assertFalse(window.hasFocusedTextInput, "a field elsewhere is not this window's")
        shared.onFocusReleased()

        window.onFocusAcquired()
        assertTrue(window.hasFocusedTextInput)
        assertTrue(shared.hasFocusedTextInput, "the menu and the other windows still see this window's field")
        window.onFocusReleased()
        assertFalse(shared.hasFocusedTextInput)
    }

    @Test
    fun aTrackedFieldWithoutATrackerDoesNothing() = runComposeUiTest {
        val field = FocusRequester()
        setContent { Box(Modifier.size(10.dp).trackAuthoringTextInputFocus().focusRequester(field).focusable()) }
        runOnIdle { field.requestFocus() }
        waitForIdle()
    }

    @Test
    fun theFocusRingReportsFocusChangesAndDrawsOnlyWhileFocused() = runComposeUiTest {
        val events = mutableListOf<Boolean>()
        val target = FocusRequester()
        val other = FocusRequester()
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Column {
                    Box(
                        Modifier
                            .size(40.dp)
                            .background(Color.Black)
                            .testTag("ring")
                            .activatableFocusRing(ringColor = Color.Red, onFocusedChanged = { events += it })
                            .focusRequester(target)
                            .focusable(),
                    )
                    Box(Modifier.size(10.dp).focusRequester(other).focusable())
                }
            }
        }
        waitForIdle()
        assertEquals(emptyList(), events, "no callback before focus changes")
        assertEquals(Color.Black, onNodeWithTag("ring").captureToImage().toPixelMap()[20, 1])

        runOnIdle { target.requestFocus() }
        waitForIdle()
        assertEquals(listOf(true), events)
        val focused = onNodeWithTag("ring").captureToImage().toPixelMap()
        assertEquals(Color.Red, focused[20, 1], "the 2dp ring is drawn at the top edge")
        assertEquals(Color.Black, focused[20, 20], "and not inside")

        runOnIdle { other.requestFocus() }
        waitForIdle()
        assertEquals(listOf(true, false), events)
        assertEquals(Color.Black, onNodeWithTag("ring").captureToImage().toPixelMap()[20, 1])
    }
}
