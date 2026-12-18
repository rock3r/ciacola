package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A fallback focus target takes the keyboard when code asks for it, and is never a Tab stop: Tab and
 * Shift+Tab go through it to the controls inside it, and past it to the controls around it.
 */
@OptIn(ExperimentalTestApi::class)
class FallbackFocusTargetTest {

    private class Probe {
        val target = FallbackFocusTarget()
        var focusManager: FocusManager? = null
        var fallbackFocused = false
        var everFocused = false
    }

    private fun androidx.compose.ui.test.ComposeUiTest.showTargets(): Probe {
        val probe = Probe()
        setContent {
            probe.focusManager = LocalFocusManager.current
            Column {
                Box(Modifier.size(20.dp).focusable().testTag("before"))
                Box(
                    Modifier
                        .onFocusChanged {
                            probe.fallbackFocused = it.isFocused
                            if (it.isFocused) probe.everFocused = true
                        }
                        .fallbackFocusTarget(probe.target),
                ) {
                    Column {
                        Box(Modifier.size(20.dp).focusable().testTag("inside-1"))
                        Box(Modifier.size(20.dp).focusable().testTag("inside-2"))
                    }
                }
            }
        }
        return probe
    }

    private fun androidx.compose.ui.test.ComposeUiTest.move(probe: Probe, direction: FocusDirection) {
        runOnIdle { checkNotNull(probe.focusManager).moveFocus(direction) }
        waitForIdle()
    }

    @Test
    fun theTargetTakesTheKeyboardWhenAskedInCode() = runComposeUiTest {
        val probe = showTargets()
        val taken = runOnIdle { probe.target.requestFocus() }
        waitForIdle()

        assertTrue(taken, "requestFocus() reports that the target took the keyboard")
        assertTrue(probe.fallbackFocused, "the target itself holds the keyboard")
    }

    @Test
    fun tabFromTheTargetGoesInsideAndShiftTabFromInsideGoesPastIt() = runComposeUiTest {
        val probe = showTargets()
        runOnIdle { probe.target.requestFocus() }
        waitForIdle()

        move(probe, FocusDirection.Next)
        onNodeWithTag("inside-1").assertIsFocused()

        move(probe, FocusDirection.Previous)
        onNodeWithTag("before").assertIsFocused()
        assertFalse(probe.fallbackFocused, "Shift+Tab does not stop on the target")
    }

    @Test
    fun tabAndShiftTabNeverStopOnTheTarget() = runComposeUiTest {
        val probe = showTargets()
        onNodeWithTag("before").requestFocus()
        waitForIdle()

        val forward = mutableListOf<String>()
        repeat(3) {
            move(probe, FocusDirection.Next)
            forward += listOf("before", "inside-1", "inside-2").single { tag ->
                runCatching { onNodeWithTag(tag).assertIsFocused() }.isSuccess
            }
        }
        val backward = mutableListOf<String>()
        repeat(3) {
            move(probe, FocusDirection.Previous)
            backward += listOf("before", "inside-1", "inside-2").single { tag ->
                runCatching { onNodeWithTag(tag).assertIsFocused() }.isSuccess
            }
        }

        assertEquals(listOf("inside-1", "inside-2", "before"), forward)
        assertEquals(listOf("inside-2", "inside-1", "before"), backward)
        assertFalse(probe.everFocused, "the target is never a Tab stop")
    }

    @Test
    fun anOuterTargetTakesTheKeyboardBackWhenAFocusedInnerTargetLeaves() = runComposeUiTest {
        val outer = FallbackFocusTarget()
        val inner = FallbackFocusTarget()
        var showInner by mutableStateOf(true)
        var outerFocused = false
        var keys = 0
        setContent {
            Box(
                Modifier
                    .size(100.dp)
                    .onFocusChanged { outerFocused = it.isFocused }
                    .onKeyEvent { if (it.type == KeyEventType.KeyDown) keys++; false }
                    .fallbackFocusTarget(outer),
            ) {
                if (showInner) Box(Modifier.size(50.dp).fallbackFocusTarget(inner))
            }
        }
        assertTrue(runOnIdle { inner.requestFocus() })
        waitForIdle()
        runOnIdle { showInner = false }
        waitForIdle()
        assertTrue(runOnIdle { outer.requestFocus() }, "the outer target takes the keyboard after the inner one left")
        waitForIdle()
        assertTrue(outerFocused, "the outer target holds the keyboard")
        onRoot().performKeyInput { pressKey(Key.A) }
        assertEquals(1, keys, "keys reach the outer target")
    }

    @Test
    fun theKeyboardLeavesAFocusedTargetThatLeavesTheComposition() = runComposeUiTest {
        val outer = FallbackFocusTarget()
        val inner = FallbackFocusTarget()
        var showInner by mutableStateOf(true)
        var outerHasFocus = false
        setContent {
            Box(Modifier.size(100.dp).onFocusChanged { outerHasFocus = it.hasFocus }.fallbackFocusTarget(outer)) {
                Column {
                    Box(Modifier.size(10.dp).focusable())
                    if (showInner) {
                        Column(Modifier.size(50.dp).fallbackFocusTarget(inner)) {
                            Box(Modifier.size(10.dp).focusable())
                        }
                    }
                }
            }
        }
        assertTrue(runOnIdle { inner.requestFocus() })
        waitForIdle()
        assertTrue(outerHasFocus)
        runOnIdle { showInner = false }
        waitForIdle()
        assertFalse(outerHasFocus, "no node holds the keyboard once the focused target has left")
    }
}
