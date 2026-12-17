package dev.sebastiano.ciacola.review

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Review panel's toolbar is one Tab stop (#240): the arrow keys, `Home` and `End` move the
 * highlight between its controls and skip a disabled one, and `Enter` or `Space` runs the
 * highlighted control.
 */
@OptIn(ExperimentalTestApi::class)
class ReviewToolbarTabStopTest {

    private val toolbar = "ciacola-review-toolbar"

    private class Calls {
        var send by mutableIntStateOf(0)
        var copy by mutableIntStateOf(0)
        var clear by mutableIntStateOf(0)
        var settings by mutableIntStateOf(0)
    }

    private fun ComposeUiTest.showToolbar(canSend: Boolean = true, appliedCount: () -> Int = { 2 }): Calls {
        val calls = Calls()
        setContent {
            var settingsShown by mutableStateOf(false)
            Box(Modifier.then(rememberStudioShortcutHost().resolverRootModifier)) {
                CiacolaJewelTheme(isDark = true) {
                    Column(Modifier.size(460.dp, 200.dp)) {
                        Box(Modifier.size(10.dp).focusable().testTag("before"))
                        ReviewToolbar(
                            hasComments = true,
                            queuedCount = 1,
                            appliedCount = appliedCount(),
                            canSend = canSend,
                            hasQueuedItems = true,
                            agentSettingsShown = settingsShown,
                            agentStatus = "configured",
                            onSendQueued = { calls.send++ },
                            onCopyPrompt = { calls.copy++ },
                            onClearApplied = { calls.clear++ },
                            onToggleAgentSettings = {
                                settingsShown = !settingsShown
                                calls.settings++
                            },
                        )
                        Box(Modifier.size(10.dp).focusable().testTag("after"))
                    }
                }
            }
        }
        waitForIdle()
        return calls
    }

    private fun ComposeUiTest.focusedTag(): String? =
        onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
            ?.config?.getOrNull(SemanticsProperties.TestTag)

    private fun ComposeUiTest.state(): String? =
        onNodeWithTag(toolbar, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    private fun ComposeUiTest.press(tag: String, key: Key) {
        onNodeWithTag(tag, useUnmergedTree = true).performKeyInput { pressKey(key) }
        waitForIdle()
    }

    @Test
    fun `Tab enters the toolbar once and leaves it with the next press`() = runComposeUiTest {
        showToolbar()
        onNodeWithTag("before", useUnmergedTree = true).requestFocus()
        waitForIdle()
        press("before", Key.Tab)
        assertEquals(toolbar, focusedTag(), "one Tab reaches the toolbar")
        press(toolbar, Key.Tab)
        assertEquals("after", focusedTag(), "the next Tab leaves the toolbar, with no stop on its buttons")
        onNodeWithTag("after", useUnmergedTree = true).performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
        waitForIdle()
        assertEquals(toolbar, focusedTag(), "Shift+Tab comes back to the toolbar as one stop")
        onNodeWithTag(toolbar, useUnmergedTree = true).performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
        waitForIdle()
        assertEquals("before", focusedTag())
    }

    @Test
    fun `arrows Home and End move the highlight and only Enter or Space run it`() = runComposeUiTest {
        val calls = showToolbar()
        onNodeWithTag(toolbar, useUnmergedTree = true).requestFocus()
        waitForIdle()
        assertEquals("Send now, 1 of 4", state())
        press(toolbar, Key.DirectionRight)
        assertEquals("Copy prompt, 2 of 4", state())
        press(toolbar, Key.MoveEnd)
        assertEquals("Agent connection, 4 of 4", state())
        press(toolbar, Key.DirectionLeft)
        assertEquals("Clear applied comments, 3 of 4", state())
        press(toolbar, Key.MoveHome)
        assertEquals("Send now, 1 of 4", state())
        assertEquals(listOf(0, 0, 0, 0), listOf(calls.send, calls.copy, calls.clear, calls.settings), "moving runs nothing")

        press(toolbar, Key.Enter)
        assertEquals(1, calls.send)
        press(toolbar, Key.DirectionRight)
        press(toolbar, Key.Spacebar)
        assertEquals(1, calls.copy)
        press(toolbar, Key.DirectionRight)
        press(toolbar, Key.Enter)
        assertEquals(1, calls.clear)
        press(toolbar, Key.DirectionRight)
        press(toolbar, Key.Spacebar)
        assertEquals(1, calls.settings)
        val toggle = onNodeWithTag("ciacola-review-agent-config-toggle", useUnmergedTree = true).fetchSemanticsNode()
        assertEquals(androidx.compose.ui.state.ToggleableState.On, toggle.config.getOrNull(SemanticsProperties.ToggleableState))
        assertEquals(toolbar, focusedTag(), "the toolbar keeps focus after a run")
    }

    @Test
    fun `a disabled Clear applied is skipped by the arrows and End`() = runComposeUiTest {
        val calls = showToolbar(canSend = false, appliedCount = { 0 })
        onNodeWithTag(toolbar, useUnmergedTree = true).requestFocus()
        waitForIdle()
        assertEquals("Copy prompt, 1 of 3", state())
        press(toolbar, Key.DirectionRight)
        assertEquals("Agent connection, 3 of 3", state(), "Right skips the disabled Clear applied")
        press(toolbar, Key.DirectionLeft)
        assertEquals("Copy prompt, 1 of 3", state(), "Left skips it too")
        press(toolbar, Key.MoveEnd)
        assertEquals("Agent connection, 3 of 3", state())
        assertEquals(0, calls.clear)
        val clear = onNodeWithTag("ciacola-review-clear-applied", useUnmergedTree = true).fetchSemanticsNode()
        assertTrue(SemanticsProperties.Disabled in clear.config, "Clear applied stays a disabled Jewel button")
    }
}
