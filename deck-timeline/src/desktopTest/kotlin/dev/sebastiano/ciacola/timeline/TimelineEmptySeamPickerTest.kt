package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A click on an empty transition seam in the header band, or `Enter` on it, selects the seam and
 * opens its Type picker once, as Edit ▸ Add Transition… does (#512). A seam that holds a
 * transition only selects it.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineEmptySeamPickerTest {

    private val band = "ciacola-timeline-header-band"
    private val browser = "ciacola-transition-browser"

    private fun ComposeUiTest.showPanel(controller: DocumentTimelineController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_300.dp, 900.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = true) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.browserCount(): Int =
        onAllNodes(androidx.compose.ui.test.hasTestTag(browser), useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun `a click on an empty seam selects it and opens its Type picker once`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        var pointerSelections = 0
        controller.onPointerSelection = { pointerSelections++ }
        showPanel(controller)
        assertEquals(0, browserCount())

        onNodeWithTag("ciacola-header-transition-s001-s002", useUnmergedTree = true).performClick()
        waitForIdle()

        assertEquals(DocumentTimelineSelection.TransitionHeader("s001", "s002"), controller.selection)
        assertEquals(1, pointerSelections, "the host shows the Animate pane, as for any header click")
        assertEquals(1, browserCount(), "the Type picker is open")
        assertNull(controller.transitionPickerRequest, "the request is used once")
    }

    @Test
    fun `Enter on an empty seam in the header band opens its Type picker too`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showPanel(controller)
        onNodeWithTag(band, useUnmergedTree = true).requestFocus()
        waitForIdle()
        // Slide 1's two build steps, its `+`, then the empty seam to slide 2.
        repeat(3) {
            onNodeWithTag(band, useUnmergedTree = true).performKeyInput { pressKey(Key.DirectionRight) }
            waitForIdle()
        }
        onNodeWithTag(band, useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()

        assertEquals(DocumentTimelineSelection.TransitionHeader("s001", "s002"), controller.selection)
        assertEquals(1, browserCount(), "the Type picker is open")
        assertNull(controller.transitionPickerRequest, "the request is used once")
    }

    @Test
    fun `a click on a seam that holds a transition only selects it`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showPanel(controller)

        onNodeWithTag("ciacola-header-transition-s002-s003", useUnmergedTree = true).performClick()
        waitForIdle()

        assertEquals(DocumentTimelineSelection.TransitionHeader("s002", "s003"), controller.selection)
        assertEquals(0, browserCount(), "the Type picker stays closed")
        assertNull(controller.transitionPickerRequest)
    }
}
