package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The timeline transport bar's keyboard model (#240). Each group of plain buttons is one Tab stop:
 * the transport group (Previous, Play, Next, the readout) and the zoom group (Zoom out, Zoom in).
 * Inside a group the arrow keys, `Home` and `End` move the highlight and skip a disabled button, and
 * `Enter` or `Space` runs the highlighted button. The editable controls (the track filter, the
 * scope, the zoom slider and Fit) stay Tab stops of their own.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineTransportTabStopTest {

    private val transport = "ciacola-timeline-transport-group"
    private val zoom = "ciacola-timeline-zoom-group"
    private val buttonTags = listOf(
        "ciacola-timeline-prev-beat",
        "ciacola-timeline-play",
        "ciacola-timeline-next-beat",
        "ciacola-doc-timeline-playhead-readout",
        "ciacola-doc-timeline-zoom-out",
        "ciacola-doc-timeline-zoom-in",
    )

    private var goToSlideCalls = 0

    private fun ComposeUiTest.showPanel(controller: DocumentTimelineController, width: Dp = 1_200.dp) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStudioA11yFocusState provides StudioA11yFocusState()) {
                    Box(Modifier.size(width, 360.dp)) {
                        DocumentTimelineStudioPanel(
                            controller = controller,
                            showInlineInspector = false,
                            onGoToSlide = { goToSlideCalls++ },
                        )
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.state(tag: String): String? =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    private fun ComposeUiTest.focus(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).requestFocus()
        waitForIdle()
    }

    private fun ComposeUiTest.press(key: Key, shift: Boolean = false) {
        onAllNodes(isFocused(), useUnmergedTree = true).onFirst().performKeyInput {
            if (shift) withKeyDown(Key.ShiftLeft) { pressKey(key) } else pressKey(key)
        }
        waitForIdle()
    }

    /** The test tag of the focused node, or of its nearest tagged ancestor. */
    private fun ComposeUiTest.focusedTag(): String? {
        var node: SemanticsNode? = onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
        while (node != null) {
            node.config.getOrNull(SemanticsProperties.TestTag)?.let { return it }
            node = node.parent
        }
        return null
    }

    @Test
    fun `Tab visits each button group once and each editable control on its own`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showPanel(controller)
        focus(transport)
        val stops = mutableListOf(focusedTag())
        repeat(6) {
            press(Key.Tab)
            stops += focusedTag()
        }
        assertEquals<List<String?>>(
            listOf(
                transport,
                "ciacola-timeline-playback-toggles",
                "ciacola-doc-timeline-search",
                "ciacola-timeline-track-scope",
                zoom,
                "ciacola-timeline-zoom-slider",
                "ciacola-doc-timeline-fit-all",
            ),
            stops,
            "the bar's Tab stops in order",
        )
        assertTrue(stops.none { it in buttonTags }, "no button of a group is a Tab stop of its own: $stops")

        // Shift+Tab walks back the same way and lands on each group once.
        val back = mutableListOf<String?>()
        repeat(6) {
            press(Key.Tab, shift = true)
            back += focusedTag()
        }
        assertEquals(stops.dropLast(1).reversed(), back, "Shift+Tab walks the same stops backwards")
    }

    @Test
    fun `the transport group moves with the arrows, skips a disabled step and runs the highlighted button`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.seekToMs(0)
        showPanel(controller)
        assertTrue(buildStepBlockedReason(controller, -1) != null, "Previous is disabled at the start of the deck")

        focus(transport)
        assertEquals(transport, focusedTag())
        assertEquals("Play, 2 of 4", state(transport), "the highlight starts on the first enabled button")
        press(Key.DirectionLeft)
        assertEquals("Play, 2 of 4", state(transport), "Left skips the disabled Previous")
        press(Key.MoveHome)
        assertEquals("Play, 2 of 4", state(transport), "Home skips the disabled Previous")

        press(Key.DirectionRight)
        assertEquals("Next Build Step, 3 of 4", state(transport))
        val before = controller.playheadMs
        press(Key.Enter)
        assertTrue(controller.playheadMs > before, "Enter steps to the next build step")
        assertFalse(controller.isPlaying, "Enter on Next does not play")

        press(Key.MoveHome)
        assertEquals("Previous Build Step, 1 of 4", state(transport), "Previous is enabled once the playhead moved")
        press(Key.Spacebar)
        assertEquals(before, controller.playheadMs, "Space steps back to the previous build step")
        assertFalse(controller.isPlaying, "Space on Previous does not play")

        press(Key.MoveEnd)
        assertEquals("Go to Slide, 4 of 4", state(transport))
        press(Key.Enter)
        assertEquals(1, goToSlideCalls, "Enter on the readout opens Go to Slide")

        press(Key.DirectionLeft)
        press(Key.DirectionLeft)
        assertEquals("Play, 2 of 4", state(transport))
        press(Key.Spacebar)
        assertTrue(controller.isPlaying, "Space on Play plays")
        press(Key.Spacebar)
        assertFalse(controller.isPlaying, "Space on Pause pauses")
        assertEquals(transport, focusedTag(), "the group keeps the keyboard")
    }

    @Test
    fun `a click moves the transport highlight to the clicked button`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showPanel(controller)
        onNodeWithTag("ciacola-timeline-next-beat", useUnmergedTree = true).performClick()
        waitForIdle()
        focus(transport)
        assertEquals("Next Build Step, 3 of 4", state(transport), "Tab back lands on the button used last")
    }

    @Test
    fun `the zoom group is one Tab stop and the slider after it keeps its arrows`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showPanel(controller)
        focus(zoom)
        assertEquals("Zoom out, 1 of 2", state(zoom))
        press(Key.DirectionRight)
        assertEquals("Zoom in, 2 of 2", state(zoom))
        val zoomBefore = controller.viewport.dpPerMs
        press(Key.Enter)
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertTrue(controller.viewport.dpPerMs > zoomBefore, "Enter on Zoom in zooms in")

        press(Key.Tab)
        assertEquals("ciacola-timeline-zoom-slider", focusedTag(), "the slider is the next Tab stop")
        val sliderBefore = controller.viewport.dpPerMs
        press(Key.DirectionLeft)
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertNotEquals(sliderBefore, controller.viewport.dpPerMs, "the focused slider takes the arrows")
        assertEquals("Zoom in, 2 of 2", state(zoom), "the group's highlight does not move while the slider has focus")

        press(Key.Tab, shift = true)
        assertEquals(zoom, focusedTag(), "Shift+Tab comes back to the zoom group")
    }

    @Test
    fun `the play keys still work while the transport group has focus`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showPanel(controller)
        focus(transport)
        press(Key.K)
        assertTrue(controller.isPlaying, "K plays from the transport group")
        press(Key.K)
        assertFalse(controller.isPlaying, "K pauses from the transport group")
    }

    @Test
    fun `inside a loop the transport group starts with Back to Slide Timeline`() {
        val controller = TimelineFixtures.controller()
        val items = transportGroupItems(
            controller = controller,
            inLoop = true,
            previousEnabled = true,
            nextEnabled = true,
            onGoToSlide = null,
            showInlineUndoRedo = true,
        )
        assertEquals(
            listOf(TransportItem.BackToSlide, TransportItem.PlayPause, TransportItem.Undo, TransportItem.Redo),
            items.map { it.item },
        )
        assertFalse(items.first { it.item == TransportItem.Undo }.enabled, "Undo is disabled with nothing to undo")
    }
}
