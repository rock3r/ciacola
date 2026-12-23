package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The detached timeline window has no invisible Tab stop. Its root and the timeline panel inside it
 * cover the whole window and draw no focus ring, so they hold the keyboard for the timeline keys
 * only when code gives it to them, and Tab and Shift+Tab pass over them.
 */
@OptIn(ExperimentalTestApi::class)
class DetachedTimelineFocusTest {

    private fun ComposeUiTest.showDetachedWindow(): DocumentTimelineController {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val window = DocumentTimelineWindow(controller = controller, initialDetachedVisible = true)
        setKeymapContent { Box(Modifier.size(1_100.dp, 360.dp)) { window.Content() } }
        waitForIdle()
        return controller
    }

    @Test
    fun `the detached window root is not a Tab stop`() = runComposeUiTest {
        showDetachedWindow()
        assertNotATabStop(onNodeWithTag("ciacola-timeline-studio", useUnmergedTree = true).fetchSemanticsNode())
    }

    @Test
    fun `the timeline panel is not a Tab stop`() = runComposeUiTest {
        showDetachedWindow()
        assertNotATabStop(onNodeWithTag("ciacola-doc-timeline-panel", useUnmergedTree = true).fetchSemanticsNode())
    }

    @Test
    fun `the timeline keys work when the window opens with no control focused`() = runComposeUiTest {
        val controller = showDetachedWindow()
        assertEquals(null, focusedNode(), "no control holds the keyboard: the window root does")
        onRoot().performKeyInput { pressKey(Key.MoveEnd) }
        waitForIdle()
        assertEquals(controller.snapshot.snapshot.totalDurationMs, controller.playheadMs, "End moves the playhead to the end")
    }

    @Test
    fun `a text field focused in another window leaves the timeline keys on`() = runComposeUiTest {
        // The tracker all windows share, held by a field that keeps its focus in the Story window.
        val shared = AuthoringTextInputFocusTracker().apply { onFocusAcquired() }
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val window = DocumentTimelineWindow(
            controller = controller,
            suppressShortcutsProvider = { shared.hasFocusedTextInput },
            initialDetachedVisible = true,
        )
        setKeymapContent {
            CompositionLocalProvider(LocalAuthoringTextInputTracker provides shared) {
                Box(Modifier.size(1_100.dp, 360.dp)) { window.Content() }
            }
        }
        waitForIdle()
        val end = controller.snapshot.snapshot.totalDurationMs
        assertNotEquals(end, controller.playheadMs)

        focusTimelinePanel()
        waitForIdle()
        onRoot().performKeyInput { pressKey(Key.MoveEnd) }
        waitForIdle()
        assertEquals(end, controller.playheadMs, "End moves the playhead to the end")

        mainClock.autoAdvance = false
        onRoot().performKeyInput { pressKey(Key.Spacebar) }
        assertTrue(controller.isPlaying, "Space plays")
        onRoot().performKeyInput { pressKey(Key.K) }
        assertFalse(controller.isPlaying)
        mainClock.autoAdvance = true
    }

    @Test
    fun `a press in the panel gives the panel keys the keyboard`() = runComposeUiTest {
        val controller = showDetachedWindow()
        focusTimelinePanel()
        waitForIdle()
        assertEquals(null, focusedNode(), "the panel holds the keyboard, with no ring of its own")
        mainClock.autoAdvance = false
        onRoot().performKeyInput { pressKey(Key.Spacebar) }
        assertTrue(controller.isPlaying, "Space plays while the panel holds the keyboard")
        onRoot().performKeyInput { pressKey(Key.K) }
        assertFalse(controller.isPlaying)
        mainClock.autoAdvance = true
    }

    @Test
    fun `Tab and Shift+Tab stop only on controls that show focus`() = runComposeUiTest {
        showDetachedWindow()
        val root = onRoot().fetchSemanticsNode().boundsInRoot
        for (shift in listOf(false, true)) {
            repeat(TAB_PRESSES) { press ->
                onRoot().performKeyInput {
                    if (shift) withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } else pressKey(Key.Tab)
                }
                waitForIdle()
                val walk = if (shift) "Shift+Tab" else "Tab"
                val node = assertNotNull(focusedNode(), "$walk press ${press + 1} stops on a control that shows focus")
                val bounds = node.boundsInRoot
                assertFalse(
                    bounds.width >= root.width * 0.9f && bounds.height >= root.height * 0.9f,
                    "$walk press ${press + 1} stops on a window-sized node: ${node.config.getOrNull(SemanticsProperties.TestTag)}",
                )
            }
        }
    }

    private fun ComposeUiTest.focusedNode(): SemanticsNode? =
        onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .firstOrNull()

    private fun assertNotATabStop(node: SemanticsNode) {
        val tag = node.config.getOrNull(SemanticsProperties.TestTag)
        assertFalse(SemanticsProperties.Focused in node.config, "$tag must not be focusable by traversal")
        assertFalse(SemanticsActions.RequestFocus in node.config, "$tag must have no focus action")
    }

    private companion object {
        const val TAB_PRESSES = 12
    }
}
