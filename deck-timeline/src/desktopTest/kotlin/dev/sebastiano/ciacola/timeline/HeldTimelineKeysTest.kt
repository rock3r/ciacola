@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.PlayheadKeyFocus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.ExperimentalJewelApi

/**
 * A held play key plays or pauses once, and a held Space on the curve's handles switches the handle
 * once. The keys that step and zoom still repeat. Each hold sends an even number of key-downs, so a
 * key that toggles on every repeat ends where it started.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class HeldTimelineKeysTest {

    private fun ComposeUiTest.press(tag: String, key: Key, keyDowns: Int) {
        val node = onNodeWithTag(tag, useUnmergedTree = true)
        repeat(keyDowns) { node.performKeyPress(KeyEvent(key, KeyEventType.KeyDown)) }
        node.performKeyPress(KeyEvent(key, KeyEventType.KeyUp))
        waitForIdle()
    }

    private fun ComposeUiTest.showKeys(bindings: Modifier) {
        setKeymapContent { Box(bindings.size(40.dp).testTag(HOST).focusable()) }
        onNodeWithTag(HOST).requestFocus()
        waitForIdle()
    }

    private fun ComposeUiTest.checkPlayKeysActOncePerPress(tag: String, controller: DocumentTimelineController, keys: List<Key>) {
        for (key in keys) {
            press(tag, key, keyDowns = 2)
            assertTrue(controller.isPlaying, "$key held plays")
            press(tag, key, keyDowns = 2)
            assertFalse(controller.isPlaying, "$key held again pauses")
            press(tag, key, keyDowns = 1)
            assertTrue(controller.isPlaying, "$key plays")
            press(tag, key, keyDowns = 1)
            assertFalse(controller.isPlaying, "$key right after it pauses")
        }
    }

    @Test
    fun aHeldPlayKeyActsOnceInTheTimelineAndItsZoomStillRepeats() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        var zooms = 0
        showKeys(
            Modifier.timelineTransportBindings(
                controller = controller,
                keysEnabled = true,
                spaceEnabled = true,
                zoomIn = { zooms++ },
                zoomOut = { zooms++ },
                fit = {},
            ),
        )
        checkPlayKeysActOncePerPress(HOST, controller, listOf(Key.Spacebar, Key.K))

        press(HOST, Key.Minus, keyDowns = 3)
        assertEquals(3, zooms, "a held zoom key goes on zooming")
    }

    @Test
    fun aHeldPlayKeyActsOnceFromTheStage() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showKeys(Modifier.playheadKeyBindings(controller, PlayheadKeyFocus(), enabled = true))
        checkPlayKeysActOncePerPress(HOST, controller, listOf(Key.Spacebar, Key.K))
    }

    @Test
    fun aHeldSpaceOnTheTrackListPlaysOnce() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStudioA11yFocusState provides StudioA11yFocusState()) {
                    Box(Modifier.size(1_200.dp, 360.dp)) {
                        DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false)
                    }
                }
            }
        }
        waitForIdle()
        val list = "ciacola-doc-timeline-track-list"
        onNodeWithTag(list, useUnmergedTree = true).requestFocus()
        waitForIdle()
        checkPlayKeysActOncePerPress(list, controller, listOf(Key.Spacebar))
    }

    @Test
    fun aHeldSpaceSwitchesTheCurveHandleOnceAndAHeldArrowStillNudges() = runComposeUiTest {
        var curve: Curve by mutableStateOf(Curve.Bezier(0.3, 0.5, 0.6, 1.0))
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStudioA11yFocusState provides StudioA11yFocusState()) {
                    Box(Modifier.size(360.dp, 640.dp)) {
                        DocumentTimelineCurveEditor(
                            targetKey = "test",
                            curve = curve,
                            onBeginGesture = {},
                            onCommitGesture = {},
                            onCancelGesture = {},
                            onCurveChanged = { next, _ -> curve = next },
                        )
                    }
                }
            }
        }
        waitForIdle()
        val handles = "ciacola-bezier-handles"
        onNodeWithTag(handles, useUnmergedTree = true).requestFocus()
        waitForIdle()
        fun activeHandle(): String = onNodeWithTag(handles, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.StateDescription].substringBefore(" ")

        assertEquals("P1", activeHandle())
        press(handles, Key.Spacebar, keyDowns = 2)
        assertEquals("P2", activeHandle(), "a held Space switches once")
        press(handles, Key.Enter, keyDowns = 2)
        assertEquals("P1", activeHandle(), "a held Enter switches once")

        val node = onNodeWithTag(handles, useUnmergedTree = true)
        repeat(2) {
            node.performKeyPress(KeyEvent(Key.DirectionRight, KeyEventType.KeyDown))
            waitForIdle()
        }
        assertEquals(0.4, (curve as Curve.Bezier).x1, absoluteTolerance = 0.005, "a held arrow goes on nudging")
    }

    private companion object {
        const val HOST = "host"
    }
}
