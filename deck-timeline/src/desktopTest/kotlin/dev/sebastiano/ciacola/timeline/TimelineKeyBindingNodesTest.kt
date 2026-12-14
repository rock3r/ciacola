@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.timeline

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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.shortcut.ObservedShortcutNodes
import dev.sebastiano.ciacola.ui.shortcut.PlayheadKeyFocus
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.shortcut
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The timeline's transport keys and the window's playhead keys, now observed `Modifier.Node`s:
 * the same keys and fall-through rules, enablement read in the node, and the nodes kept across a
 * recomposition with equal inputs.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineKeyBindingNodesTest {

    private fun ComposeUiTest.showKeys(
        focus: FocusRequester,
        recompose: () -> Int = { 0 },
        onComposed: () -> Unit = {},
        bindings: () -> Modifier,
    ) {
        setKeymapContent {
            recompose()
            SideEffect(onComposed)
            Box(Modifier.size(40.dp).then(bindings()).focusRequester(focus).focusable().testTag("host"))
        }
        runOnIdle { focus.requestFocus() }
        waitForIdle()
    }

    private fun ComposeUiTest.press(key: Key) {
        onNodeWithTag("host").performKeyInput { pressKey(key) }
        waitForIdle()
    }

    @Test
    fun transportKeysFollowTheirInputsAndBlockTheOuterSpaceOnlyWhenAsked() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        val focus = FocusRequester()
        var keysEnabled by mutableStateOf(true)
        var spaceEnabled by mutableStateOf(true)
        var blockOuterSpace by mutableStateOf(true)
        val log = mutableListOf<String>()
        val fit: () -> Unit = { log += "fit" }
        showKeys(focus) {
            Modifier
                // The window's own Space, outside the timeline.
                .shortcut(StudioActions.PlayPause) { log += "outer space" }
                .timelineTransportBindings(
                    controller = controller,
                    keysEnabled = keysEnabled,
                    spaceEnabled = spaceEnabled,
                    zoomIn = { log += "zoom in" },
                    zoomOut = { log += "zoom out" },
                    fit = fit,
                    blockOuterSpace = blockOuterSpace,
                )
        }

        press(Key.K)
        assertTrue(controller.isPlaying, "K plays")
        press(Key.Spacebar)
        assertFalse(controller.isPlaying, "Space pauses")
        press(Key.Zero)
        assertEquals(listOf("fit"), log, "0 fits the view")

        val created = ObservedShortcutNodes.createdCount
        runOnIdle { spaceEnabled = false }
        waitForIdle()
        press(Key.Spacebar)
        assertFalse(controller.isPlaying, "a focused control keeps Space")
        assertEquals(listOf("fit"), log, "and the disabled binding hides the window's Space")

        runOnIdle { blockOuterSpace = false }
        waitForIdle()
        press(Key.Spacebar)
        assertEquals("outer space", log.last(), "without blocking, the window's Space runs")

        runOnIdle { keysEnabled = false }
        waitForIdle()
        press(Key.K)
        assertFalse(controller.isPlaying, "a text field keeps the transport keys")
        assertEquals(created, ObservedShortcutNodes.createdCount, "new inputs update the nodes and keep them")
    }

    @Test
    fun transportBindingsKeepTheirNodesAcrossRecompositionsWithEqualInputs() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        val focus = FocusRequester()
        var tick by mutableIntStateOf(0)
        val zoomIn: () -> Unit = {}
        val zoomOut: () -> Unit = {}
        val fit: () -> Unit = {}
        fun bindings() = Modifier.timelineTransportBindings(controller, true, true, zoomIn, zoomOut, fit)
        showKeys(focus, recompose = { tick }) { bindings() }
        val created = ObservedShortcutNodes.createdCount
        repeat(3) {
            runOnIdle { tick++ }
            waitForIdle()
        }
        assertEquals(created, ObservedShortcutNodes.createdCount)
        assertEquals(bindings(), bindings())
        assertNotEquals(bindings(), Modifier.timelineTransportBindings(controller, false, true, zoomIn, zoomOut, fit))
    }

    @Test
    fun playheadKeysFollowAStateSourceWithoutRecomposingTheWindow() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        val focus = FocusRequester()
        val source = StatePlayheadKeys(controller)
        var compositions = 0
        showKeys(focus, onComposed = { compositions++ }) { Modifier.playheadKeyBindings(source) }
        val composedBefore = compositions

        press(Key.K)
        assertFalse(controller.isPlaying, "off while the source is off")

        runOnIdle { source.on = true }
        waitForIdle()
        press(Key.K)
        assertTrue(controller.isPlaying, "K plays once the source turns on")

        runOnIdle { source.focus = PlayheadKeyFocus(textInputFocused = true) }
        waitForIdle()
        press(Key.Spacebar)
        assertTrue(controller.isPlaying, "a focused text field keeps Space")

        runOnIdle { source.focus = PlayheadKeyFocus() }
        waitForIdle()
        press(Key.Spacebar)
        assertFalse(controller.isPlaying, "Space pauses")
        assertEquals(composedBefore, compositions, "no state read recomposes the window")
    }

    @Test
    fun playheadBindingsWithFixedInputsKeepTheirNodes() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        val focus = FocusRequester()
        var tick by mutableIntStateOf(0)
        var enabled by mutableStateOf(true)
        showKeys(focus, recompose = { tick }) {
            Modifier.playheadKeyBindings(controller, focus = PlayheadKeyFocus(), enabled = enabled)
        }
        val created = ObservedShortcutNodes.createdCount
        repeat(3) {
            runOnIdle { tick++ }
            waitForIdle()
        }
        assertEquals(created, ObservedShortcutNodes.createdCount, "equal inputs keep every node")
        press(Key.K)
        assertTrue(controller.isPlaying)

        runOnIdle { enabled = false }
        waitForIdle()
        press(Key.K)
        assertTrue(controller.isPlaying, "disabled through update()")
        assertEquals(created, ObservedShortcutNodes.createdCount, "and the nodes stay")

        assertEquals(
            Modifier.playheadKeyBindings(controller, PlayheadKeyFocus(), enabled = true),
            Modifier.playheadKeyBindings(controller, PlayheadKeyFocus(), enabled = true),
        )
        assertNotEquals(
            Modifier.playheadKeyBindings(controller, PlayheadKeyFocus(), enabled = true),
            Modifier.playheadKeyBindings(controller, PlayheadKeyFocus(textInputFocused = true), enabled = true),
        )
    }

    /** A playhead key source whose focus and enablement are Compose state, like the Story window's. */
    private class StatePlayheadKeys(override val controller: DocumentTimelineController) : PlayheadKeySource {
        var on by mutableStateOf(false)
        var focus by mutableStateOf(PlayheadKeyFocus())

        override fun focus(): PlayheadKeyFocus = focus

        override fun enabled(): Boolean = on
    }
}
