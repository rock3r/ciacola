@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.ui.shortcut

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.JewelClaimedShortcuts
import org.jetbrains.jewel.foundation.shortcut.JewelKeySequence
import org.jetbrains.jewel.foundation.shortcut.JewelKeyStroke
import org.jetbrains.jewel.foundation.shortcut.JewelShortcutActions
import org.jetbrains.jewel.foundation.shortcut.shortcut
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * The observed key nodes that replace the `composed {}` key bindings: their enablement follows
 * Compose state without recomposing the caller, they nest like `Modifier.shortcut`, and a
 * recomposition with equal inputs keeps them.
 */
@OptIn(ExperimentalTestApi::class)
class ObservedShortcutNodesTest {

    /** State the specs read; the test host never reads it in composition. */
    private class Switches {
        var outer by mutableStateOf(false)
        var inner by mutableStateOf(false)
        var claim by mutableStateOf(false)
        val log = mutableListOf<String>()
        var enabledReads = 0
    }

    private data class Inputs(val switches: Switches, val label: String = "a")

    private val outerCancel = ObservedShortcut<Inputs>(StudioActions.Cancel, enabled = {
        it.switches.enabledReads++
        it.switches.outer
    }) { it.switches.log += "outer:${it.label}" }

    private val innerCancel = ObservedShortcut<Inputs>(StudioActions.Cancel, enabled = { it.switches.inner }) {
        it.switches.log += "inner:${it.label}"
    }

    private val claimX = ObservedKeyClaim<Inputs>(
        enabled = { it.switches.claim },
        matches = { _, event -> event.key == Key.X },
        onKeyEvent = { inputs, _ -> inputs.switches.log += "claim" },
    )

    private fun ComposeUiTest.showHost(
        switches: Switches,
        label: () -> String = { "a" },
        recompose: () -> Int = { 0 },
        onComposed: () -> Unit = {},
    ) {
        val focus = FocusRequester()
        setContent {
            StudioShortcutRoot(rememberStudioShortcutHost()) {
                recompose()
                SideEffect(onComposed)
                Box(
                    Modifier
                        .size(40.dp)
                        // A plain binding outside the observed ones: it runs when they are all off.
                        .shortcut(StudioActions.Cancel) { switches.log += "fallback" }
                        .observedShortcut(outerCancel, Inputs(switches, label()))
                        .observedShortcut(innerCancel, Inputs(switches, label()))
                        .observedKeyClaim(claimX, Inputs(switches, label()))
                        .focusRequester(focus)
                        .focusable()
                        .testTag("host"),
                )
            }
        }
        runOnIdle { focus.requestFocus() }
        waitForIdle()
    }

    private fun ComposeUiTest.press(key: Key) {
        onNodeWithTag("host").performKeyInput { pressKey(key) }
        waitForIdle()
    }

    @Test
    fun enablementFollowsStateWithoutRecomposingTheCaller() = runComposeUiTest {
        val switches = Switches()
        var compositions = 0
        showHost(switches, onComposed = { compositions++ })
        val composedOnce = compositions

        press(Key.Escape)
        assertEquals(listOf("fallback"), switches.log, "both observed bindings are off: Esc falls through")

        runOnIdle { switches.outer = true }
        waitForIdle()
        press(Key.Escape)
        assertEquals("outer:a", switches.log.last())

        runOnIdle { switches.inner = true }
        waitForIdle()
        press(Key.Escape)
        assertEquals("inner:a", switches.log.last(), "the nearer binding wins, as with Modifier.shortcut")

        runOnIdle {
            switches.inner = false
            switches.outer = false
        }
        waitForIdle()
        press(Key.Escape)
        assertEquals("fallback", switches.log.last())
        assertEquals(composedOnce, compositions, "a state change never recomposes the caller")
    }

    @Test
    fun observedBindingsPublishTheirActionsLikeModifierShortcut() = runComposeUiTest {
        showHost(Switches())
        val actions = onNodeWithTag("host").fetchSemanticsNode().config[JewelShortcutActions]
        assertEquals(List(3) { StudioActions.Cancel.id.value }, actions, "the plain binding and both observed ones")
    }

    @Test
    fun aRawClaimFollowsStateAndConsumesItsKey() = runComposeUiTest {
        val switches = Switches()
        showHost(switches)
        press(Key.X)
        assertEquals(emptyList(), switches.log)
        runOnIdle { switches.claim = true }
        waitForIdle()
        press(Key.X)
        assertEquals(listOf("claim"), switches.log)
    }

    @Test
    fun aRecompositionWithEqualInputsKeepsTheNodesAndDoesNotUpdateThem() = runComposeUiTest {
        val switches = Switches()
        var tick by mutableIntStateOf(0)
        var label by mutableStateOf("a")
        showHost(switches, label = { label }, recompose = { tick })
        runOnIdle { switches.outer = true }
        waitForIdle()
        val created = ObservedShortcutNodes.createdCount
        val reads = switches.enabledReads

        repeat(3) {
            runOnIdle { tick++ }
            waitForIdle()
        }
        assertEquals(created, ObservedShortcutNodes.createdCount, "equal inputs keep every node")
        assertEquals(reads, switches.enabledReads, "equal inputs do not even update the node")

        // New inputs reach the node through update(), and the node stays.
        runOnIdle { label = "b" }
        waitForIdle()
        assertEquals(created, ObservedShortcutNodes.createdCount)
        assertNotEquals(reads, switches.enabledReads, "new inputs refresh the enablement")
        press(Key.Escape)
        assertEquals("outer:b", switches.log.last(), "the action runs with the new inputs")
    }

    @Test
    fun equalSpecsAndInputsMakeEqualModifiers() {
        val switches = Switches()
        assertEquals(
            Modifier.observedShortcut(outerCancel, Inputs(switches)).observedKeyClaim(claimX, Inputs(switches)),
            Modifier.observedShortcut(outerCancel, Inputs(switches)).observedKeyClaim(claimX, Inputs(switches)),
        )
        assertNotEquals(
            Modifier.observedShortcut(outerCancel, Inputs(switches)),
            Modifier.observedShortcut(outerCancel, Inputs(switches, label = "b")),
        )
        assertNotEquals(
            Modifier.observedShortcut(outerCancel, Inputs(switches)),
            Modifier.observedShortcut(innerCancel, Inputs(switches)),
        )
        val onHoldEnd = {}
        assertEquals(
            Modifier.holdKeyAfterUnseenPress(BSequence, holding = true, onHoldEnd = onHoldEnd),
            Modifier.holdKeyAfterUnseenPress(BSequence, holding = true, onHoldEnd = onHoldEnd),
        )
        assertNotEquals(
            Modifier.holdKeyAfterUnseenPress(BSequence, holding = true, onHoldEnd = onHoldEnd),
            Modifier.holdKeyAfterUnseenPress(BSequence, holding = false, onHoldEnd = onHoldEnd),
        )
    }

    private fun ComposeUiTest.showHoldHost(holding: () -> Boolean, recompose: () -> Int = { 0 }, log: MutableList<String>) {
        val focus = FocusRequester()
        val onHoldEnd = { log += "end" }
        setContent {
            StudioShortcutRoot(rememberStudioShortcutHost()) {
                recompose()
                Box(
                    Modifier
                        .size(40.dp)
                        .shortcut(StudioActions.Blackout) { log += "blackout" }
                        .holdKeyAfterUnseenPress(BSequence, holding = holding(), onHoldEnd = onHoldEnd)
                        .focusRequester(focus)
                        .focusable()
                        .testTag("host"),
                )
            }
        }
        runOnIdle { focus.requestFocus() }
        waitForIdle()
    }

    @Test
    fun aHeldKeyIsSwallowedOnceWhileHoldingAndTheHoldEndsOnItsOwn() = runComposeUiTest {
        val log = mutableListOf<String>()
        var holding by mutableStateOf(false)
        showHoldHost(holding = { holding }, log = log)

        press(Key.B)
        assertEquals(listOf("blackout"), log, "not holding: the key reaches its binding")

        runOnIdle { holding = true }
        waitForIdle()
        press(Key.B)
        assertEquals(listOf("blackout", "end"), log, "holding: the press is swallowed and ends the hold")

        // The caller ends the hold when told; without a press, the timeout ends it.
        runOnIdle { holding = false }
        waitForIdle()
        runOnIdle { holding = true }
        waitForIdle()
        mainClock.advanceTimeBy(UNSEEN_PRESS_HOLD_MILLIS - 100)
        waitForIdle()
        assertEquals(listOf("blackout", "end"), log, "no end before the timeout")
        mainClock.advanceTimeBy(200)
        waitForIdle()
        assertEquals(listOf("blackout", "end", "end"), log, "the timeout ends the hold")

        runOnIdle { holding = false }
        waitForIdle()
        press(Key.B)
        assertEquals("blackout", log.last(), "after the hold, the key reaches its binding again")
    }

    @Test
    fun turningTheHoldOffStopsItsTimer() = runComposeUiTest {
        val log = mutableListOf<String>()
        var holding by mutableStateOf(true)
        showHoldHost(holding = { holding }, log = log)
        runOnIdle { holding = false }
        waitForIdle()
        mainClock.advanceTimeBy(UNSEEN_PRESS_HOLD_MILLIS * 2)
        waitForIdle()
        assertEquals(emptyList(), log, "a hold turned off before its timeout never ends again")
    }

    @Test
    fun aRecompositionWithEqualHoldInputsKeepsTheNode() = runComposeUiTest {
        val log = mutableListOf<String>()
        var tick by mutableIntStateOf(0)
        showHoldHost(holding = { true }, recompose = { tick }, log = log)
        val created = ObservedShortcutNodes.createdCount
        repeat(3) {
            runOnIdle { tick++ }
            waitForIdle()
        }
        assertEquals(created, ObservedShortcutNodes.createdCount)
        // The timer started on attach and was not restarted by the recompositions.
        mainClock.advanceTimeBy(UNSEEN_PRESS_HOLD_MILLIS + 100)
        waitForIdle()
        assertEquals(listOf("end"), log)
        assertEquals(
            listOf(BSequence.displayText()),
            onNodeWithTag("host").fetchSemanticsNode().config[JewelClaimedShortcuts],
            "the hold publishes its claim like Modifier.claimShortcut",
        )
    }

    private companion object {
        val BSequence = JewelKeySequence(JewelKeyStroke(Key.B))
    }
}
