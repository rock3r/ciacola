package dev.sebastiano.ciacola.timeline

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
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `studioActivatableFocus` and `studioTextInputFocus`, now `Modifier.Node`s (#234), register focus
 * with the timeline's focus state, draw the focus ring, and clear their mark when they leave.
 */
@OptIn(ExperimentalTestApi::class)
class StudioFocusRegistrationTest {

    @Test
    fun anActivatableControlMarksItsFocusDrawsTheRingAndClearsOnRemoval() = runComposeUiTest {
        val state = StudioA11yFocusState()
        val events = mutableListOf<Boolean>()
        val other = FocusRequester()
        var shown by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(LocalStudioA11yFocusState provides state, LocalDensity provides Density(1f)) {
                Column {
                    if (shown) {
                        Box(
                            Modifier
                                .size(40.dp)
                                .background(Color.Black)
                                .testTag("control")
                                .studioActivatableFocus(
                                    ringColor = Color.Red,
                                    makeFocusable = true,
                                    onFocusedChanged = { events += it },
                                ),
                        )
                    }
                    Box(Modifier.size(10.dp).focusRequester(other).focusable())
                }
            }
        }
        waitForIdle()
        assertFalse(state.activatableControlHasFocus)

        onNodeWithTag("control").requestFocus()
        waitForIdle()
        assertTrue(state.activatableControlHasFocus)
        assertEquals(listOf(true), events)
        assertEquals(Color.Red, onNodeWithTag("control").captureToImage().toPixelMap()[20, 1])

        runOnIdle { other.requestFocus() }
        waitForIdle()
        assertFalse(state.activatableControlHasFocus)
        assertEquals(listOf(true, false), events)
        assertEquals(Color.Black, onNodeWithTag("control").captureToImage().toPixelMap()[20, 1])

        onNodeWithTag("control").requestFocus()
        waitForIdle()
        assertTrue(state.activatableControlHasFocus)
        runOnIdle { shown = false }
        waitForIdle()
        assertFalse(state.activatableControlHasFocus, "a control removed while focused clears its mark")
    }

    @Test
    fun aTextInputMarksBothTheTimelineStateAndTheAuthoringTracker() = runComposeUiTest {
        val state = StudioA11yFocusState()
        val tracker = AuthoringTextInputFocusTracker()
        val field = FocusRequester()
        val other = FocusRequester()
        var shown by mutableStateOf(true)
        setContent {
            CompositionLocalProvider(
                LocalStudioA11yFocusState provides state,
                LocalAuthoringTextInputTracker provides tracker,
            ) {
                Column {
                    if (shown) {
                        Box(Modifier.size(10.dp).studioTextInputFocus().focusRequester(field).focusable())
                    }
                    Box(Modifier.size(10.dp).focusRequester(other).focusable())
                }
            }
        }
        waitForIdle()
        runOnIdle { field.requestFocus() }
        waitForIdle()
        assertTrue(state.textInputHasFocus)
        assertTrue(tracker.hasFocusedTextInput)

        runOnIdle { other.requestFocus() }
        waitForIdle()
        assertFalse(state.textInputHasFocus)
        assertFalse(tracker.hasFocusedTextInput)

        runOnIdle { field.requestFocus() }
        waitForIdle()
        runOnIdle { shown = false }
        waitForIdle()
        assertFalse(state.textInputHasFocus)
        assertFalse(tracker.hasFocusedTextInput)
    }
}
