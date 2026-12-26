package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.focusable
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `Enter` and `Space` run the highlighted item of a roving focus group once per press, as they do on
 * a button: many items are toggles, such as the timeline's Loop. The arrows repeat while held.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class RovingFocusHeldKeyTest {
    private val state = RovingFocusState()
    private var runs = 0

    private fun ComposeUiTest.showGroup() {
        setKeymapContent {
            Column {
                Box(
                    Modifier.size(10.dp).testTag(GROUP)
                        .rovingFocusGroup(state = state, count = 5, name = "Items", itemLabel = { "$it" }) { _, _ -> runs++ },
                )
                Box(Modifier.size(10.dp).testTag(OTHER).focusable())
            }
        }
        focus(GROUP)
    }

    private fun ComposeUiTest.focus(tag: String) {
        onNodeWithTag(tag).requestFocus()
        waitForIdle()
    }

    private fun ComposeUiTest.send(key: Key, type: KeyEventType, shift: Boolean = false) {
        onNodeWithTag(GROUP).performKeyPress(KeyEvent(key, type, isShiftPressed = shift))
        waitForIdle()
    }

    @Test
    fun aHeldActivationKeyRunsTheItemOncePerPress() = runComposeUiTest {
        showGroup()
        for (key in listOf(Key.Enter, Key.NumPadEnter, Key.Spacebar)) {
            runs = 0
            repeat(4) { send(key, KeyEventType.KeyDown) }
            send(key, KeyEventType.KeyUp)
            assertEquals(1, runs, "$key held runs the item once")
            repeat(2) {
                send(key, KeyEventType.KeyDown)
                send(key, KeyEventType.KeyUp)
            }
            assertEquals(3, runs, "two quick presses of $key run it twice")
        }
    }

    @Test
    fun releasingShiftDoesNotStartANewPress() = runComposeUiTest {
        showGroup()
        send(Key.Enter, KeyEventType.KeyDown, shift = true)
        send(Key.Enter, KeyEventType.KeyDown)
        assertEquals(1, runs)
    }

    @Test
    fun aHeldArrowStillMovesOneItemAfterAnother() = runComposeUiTest {
        showGroup()
        repeat(3) { send(Key.DirectionRight, KeyEventType.KeyDown) }
        assertEquals(3, state.current)
    }

    @Test
    fun aPressWorksAfterAKeyUpThatTheGroupNeverSaw() = runComposeUiTest {
        showGroup()
        send(Key.Enter, KeyEventType.KeyDown)
        focus(OTHER)
        focus(GROUP)
        send(Key.Enter, KeyEventType.KeyDown)
        assertEquals(2, runs, "the group lost the focus, so this is a new press")

        send(Key.DirectionRight, KeyEventType.KeyDown)
        send(Key.Enter, KeyEventType.KeyDown)
        assertEquals(3, runs, "another key came between, so this is a new press")
    }

    private companion object {
        const val GROUP = "group"
        const val OTHER = "other"
    }
}
