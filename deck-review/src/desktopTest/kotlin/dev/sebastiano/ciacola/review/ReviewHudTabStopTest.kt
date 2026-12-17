package dev.sebastiano.ciacola.review

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.rememberAccessibleFocusRingColor
import dev.sebastiano.ciacola.ui.rememberRovingFocusState
import dev.sebastiano.ciacola.ui.rovingFocusItem
import dev.sebastiano.ciacola.ui.shortcut.StageNudge
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import kotlin.test.Test
import kotlin.test.assertEquals
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * Each Review HUD over the stage is one Tab stop (#240). Inside it, the arrow keys, `Home` and `End`
 * move the highlight, a disabled control is skipped, and `Enter` or `Space` runs the highlighted
 * control. While the HUD does not have focus, the stage keeps its own keys.
 */
@OptIn(ExperimentalTestApi::class)
class ReviewHudTabStopTest {

    private val modeHud = "ciacola-review-mode-hud"
    private val floatingHud = "ciacola-hud-toolbar"

    private class Calls {
        var inspect by mutableIntStateOf(0)
        var panel by mutableIntStateOf(0)
        var timeline by mutableIntStateOf(0)
        var flush by mutableIntStateOf(0)
        var nudges by mutableIntStateOf(0)
        var deletes by mutableIntStateOf(0)
    }

    /**
     * A focusable "stage" that binds the stage's Left nudge and Delete through the keymap, then [hud]
     * and a focusable after it, under a shortcut host as in Studio.
     */
    private fun ComposeUiTest.show(calls: Calls, hud: @Composable BoxScope.() -> Unit) {
        val nudgeLeft = StudioActions.Nudges.first {
            it.direction == StageNudge.Direction.Left && it.size == StageNudge.Size.Small
        }.action
        setContent {
            Box(Modifier.then(rememberStudioShortcutHost().resolverRootModifier)) {
                CiacolaJewelTheme(isDark = true) {
                    Column {
                        Box(
                            Modifier.size(40.dp)
                                .shortcut(nudgeLeft) { calls.nudges++ }
                                .shortcut(StudioActions.DeleteElements) { calls.deletes++ }
                                .focusable()
                                .testTag("stage"),
                        )
                        Box(Modifier.size(900.dp, 80.dp), content = hud)
                        Box(Modifier.size(10.dp).focusable().testTag("after"))
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.focusedTag(): String? =
        onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
            ?.config?.getOrNull(SemanticsProperties.TestTag)

    private fun ComposeUiTest.state(tag: String): String? =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    private fun ComposeUiTest.press(tag: String, key: Key) {
        onNodeWithTag(tag, useUnmergedTree = true).performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.shiftTab(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
        waitForIdle()
    }

    private fun ComposeUiTest.focus(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).requestFocus()
        waitForIdle()
    }

    @Composable
    private fun BoxScope.ModeHud(calls: Calls) {
        var inspectOn by remember { mutableStateOf(true) }
        StudioReviewModeHud(
            inspectOn = inspectOn,
            slideHasComments = false,
            onHudBoundsChanged = {},
            onToggleInspect = {
                inspectOn = !inspectOn
                calls.inspect++
            },
            onOpenReviewPanel = { calls.panel++ },
        )
    }

    @Composable
    private fun BoxScope.FloatingHud(calls: Calls, agentConfigured: Boolean = true) {
        ReviewHudToolbar(
            inspectActive = false,
            inspectPinned = false,
            agentConfigured = agentConfigured,
            queuedCount = 2,
            applyingCount = 1,
            appliedCount = 3,
            needsAttentionCount = 1,
            onToggleInspectMode = { calls.inspect++ },
            onToggleTimeline = { calls.timeline++ },
            onOpenReviewPanel = { calls.panel++ },
            onFlushQueued = { calls.flush++ },
        )
    }

    @Test
    fun `Tab enters each HUD once and leaves it with the next press`() {
        for (floating in listOf(false, true)) runComposeUiTest {
            val calls = Calls()
            val hud = if (floating) floatingHud else modeHud
            show(calls) { if (floating) FloatingHud(calls) else ModeHud(calls) }
            focus("stage")
            press("stage", Key.Tab)
            assertEquals(hud, focusedTag(), "one Tab from the stage reaches the HUD, floating=$floating")
            press(hud, Key.Tab)
            assertEquals("after", focusedTag(), "the next Tab leaves the HUD, with no stop on its controls, floating=$floating")
            shiftTab("after")
            assertEquals(hud, focusedTag(), "Shift+Tab comes back to the HUD as one stop")
            shiftTab(hud)
            assertEquals("stage", focusedTag())
        }
    }

    @Test
    fun `the Review mode HUD moves with the arrows Home and End and runs with Enter or Space`() = runComposeUiTest {
        val calls = Calls()
        show(calls) { ModeHud(calls) }
        focus(modeHud)
        assertEquals("Inspect, 1 of 2", state(modeHud))
        press(modeHud, Key.DirectionRight)
        assertEquals("Open panel, 2 of 2", state(modeHud))
        press(modeHud, Key.DirectionRight)
        assertEquals("Open panel, 2 of 2", state(modeHud), "Right stops at the last control")
        press(modeHud, Key.MoveHome)
        assertEquals("Inspect, 1 of 2", state(modeHud))
        press(modeHud, Key.MoveEnd)
        assertEquals("Open panel, 2 of 2", state(modeHud))
        assertEquals(0 to 0, calls.inspect to calls.panel, "moving the highlight runs nothing")

        press(modeHud, Key.Enter)
        assertEquals(1, calls.panel, "Enter on Open panel opens the Review panel")
        press(modeHud, Key.DirectionLeft)
        press(modeHud, Key.Spacebar)
        assertEquals(1, calls.inspect, "Space on Inspect flips it")
        assertEquals(modeHud, focusedTag(), "the HUD keeps the keyboard after a run")
    }

    @Test
    fun `the floating HUD reaches every control and each runs its own action`() = runComposeUiTest {
        val calls = Calls()
        show(calls) { FloatingHud(calls) }
        focus(floatingHud)
        assertEquals("Inspect, 1 of 7", state(floatingHud))
        press(floatingHud, Key.MoveEnd)
        assertEquals("Send now, 7 of 7", state(floatingHud))
        press(floatingHud, Key.Enter)
        assertEquals(1, calls.flush, "Enter on Send now pushes the waiting comments")

        press(floatingHud, Key.MoveHome)
        press(floatingHud, Key.Spacebar)
        assertEquals(1, calls.inspect)
        press(floatingHud, Key.DirectionRight)
        assertEquals("Comments with the agent, 2 of 7", state(floatingHud))
        press(floatingHud, Key.Enter)
        press(floatingHud, Key.DirectionRight)
        assertEquals("Timeline, 3 of 7", state(floatingHud))
        press(floatingHud, Key.Spacebar)
        assertEquals(1, calls.timeline)
        for ((label, opened) in listOf("Comments that need attention, 4 of 7" to 2, "Applied comments, 5 of 7" to 3, "Waiting comments, 6 of 7" to 4)) {
            press(floatingHud, Key.DirectionRight)
            assertEquals(label, state(floatingHud))
            press(floatingHud, Key.Enter)
            assertEquals(opened, calls.panel, "Enter on $label opens the Review panel")
        }
        assertEquals(1, calls.flush)
    }

    @Test
    fun `Set agent opens the Review panel when no agent is set`() = runComposeUiTest {
        val calls = Calls()
        show(calls) { FloatingHud(calls, agentConfigured = false) }
        focus(floatingHud)
        press(floatingHud, Key.MoveEnd)
        assertEquals("Set agent, 7 of 7", state(floatingHud))
        press(floatingHud, Key.Spacebar)
        assertEquals(1, calls.panel)
        assertEquals(0, calls.flush)
    }

    @Test
    fun `a disabled control is skipped by the arrows Home and End`() = runComposeUiTest {
        val calls = Calls()
        val items = listOf(ReviewHudItem.Inspect, ReviewHudItem.Applied, ReviewHudItem.Waiting)
        show(calls) {
            val roving = rememberRovingFocusState()
            val ring = rememberAccessibleFocusRingColor()
            Row(
                Modifier.reviewHudGroup(
                    roving,
                    items,
                    name = "Review status",
                    isEnabled = { it != ReviewHudItem.Applied },
                ) { calls.panel++ }.testTag(floatingHud),
            ) {
                items.forEachIndexed { index, _ -> Box(Modifier.size(24.dp).rovingFocusItem(roving, index, ring)) }
            }
        }
        focus(floatingHud)
        assertEquals("Inspect, 1 of 3", state(floatingHud))
        press(floatingHud, Key.DirectionRight)
        assertEquals("Waiting comments, 3 of 3", state(floatingHud), "Right skips the disabled control")
        press(floatingHud, Key.DirectionLeft)
        assertEquals("Inspect, 1 of 3", state(floatingHud), "Left skips it too")
        press(floatingHud, Key.MoveEnd)
        assertEquals("Waiting comments, 3 of 3", state(floatingHud))
        press(floatingHud, Key.MoveHome)
        assertEquals("Inspect, 1 of 3", state(floatingHud))
        assertEquals(0, calls.panel, "moving runs nothing")
    }

    @Test
    fun `the stage keeps its arrows and Delete while the HUD does not have focus`() = runComposeUiTest {
        val calls = Calls()
        show(calls) { ModeHud(calls) }
        focus("stage")
        press("stage", Key.DirectionLeft)
        press("stage", Key.Delete)
        assertEquals(1 to 1, calls.nudges to calls.deletes, "the stage nudges and deletes with the HUD on screen")

        focus(modeHud)
        press(modeHud, Key.DirectionRight)
        press(modeHud, Key.DirectionLeft)
        assertEquals(1, calls.nudges, "with the HUD focused, the arrows move its highlight, not the selection")
        assertEquals("Inspect, 1 of 2", state(modeHud))
    }

    @Test
    fun `focus comes back to the control used last, and a HUD shown again starts on Inspect`() = runComposeUiTest {
        val calls = Calls()
        var shown by mutableStateOf(true)
        show(calls) { if (shown) ModeHud(calls) }
        onNodeWithTag("ciacola-review-mode-open-panel", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(1, calls.panel)
        focus("stage")
        press("stage", Key.Tab)
        assertEquals(modeHud, focusedTag())
        assertEquals("Open panel, 2 of 2", state(modeHud), "a click moves the highlight, so Tab comes back to it")
        press(modeHud, Key.Tab)
        shiftTab("after")
        assertEquals("Open panel, 2 of 2", state(modeHud), "Tab out and back keeps the highlight")

        // A mode switch takes the HUD away and brings it back: it starts again on its first control.
        focus("stage")
        shown = false
        waitForIdle()
        shown = true
        waitForIdle()
        press("stage", Key.Tab)
        assertEquals(modeHud, focusedTag())
        assertEquals("Inspect, 1 of 2", state(modeHud))
        assertEquals(0, calls.inspect, "moving focus runs nothing")
    }
}
