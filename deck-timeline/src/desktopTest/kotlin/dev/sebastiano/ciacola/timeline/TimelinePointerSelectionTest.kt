package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** A selection made by clicking in the timeline is reported, so the Studio can open Animate (#171). */
@OptIn(ExperimentalTestApi::class)
class TimelinePointerSelectionTest {

    private fun ComposeUiTest.showPanel(controller: DocumentTimelineController) {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_200.dp, 360.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false) }
            }
        }
        waitForIdle()
    }

    @Test
    fun `clicking a track row or a beat tick reports a pointer selection, a stage selection does not`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        var pointerSelections = 0
        controller.onPointerSelection = { pointerSelections++ }
        showPanel(controller)

        // A selection driven from the stage is not a timeline click.
        runOnIdle { controller.selectTracksForNode("s001", "s1:prose") }
        val trackId = (controller.selection as DocumentTimelineSelection.Track).trackId
        assertEquals(0, pointerSelections)
        runOnIdle { controller.clearSelection() }

        onNodeWithTag("ciacola-doc-track-row-$trackId", useUnmergedTree = true).performClick()
        waitForIdle()
        assertIs<DocumentTimelineSelection.Track>(controller.selection)
        assertEquals(1, pointerSelections, "track row")

        onNodeWithTag("ciacola-header-beat-s001-1", useUnmergedTree = true).performClick()
        waitForIdle()
        assertIs<DocumentTimelineSelection.BeatHeader>(controller.selection)
        assertEquals(2, pointerSelections, "beat tick")

    }

    @Test
    fun `clicking a transition marker reports a pointer selection`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        var pointerSelections = 0
        controller.onPointerSelection = { pointerSelections++ }
        showPanel(controller)
        onNodeWithTag("ciacola-header-transition-s001-s002", useUnmergedTree = true).performClick()
        waitForIdle()
        assertIs<DocumentTimelineSelection.TransitionHeader>(controller.selection)
        assertEquals(1, pointerSelections)
    }
}
