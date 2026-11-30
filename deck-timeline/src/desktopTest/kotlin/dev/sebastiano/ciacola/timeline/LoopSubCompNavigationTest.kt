package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The loop sub-comp (#186): a back button and breadcrumb, its timing stated once, and ways in that are controls. */
@OptIn(ExperimentalTestApi::class)
class LoopSubCompNavigationTest {

    private fun loopController(): Pair<DocumentTimelineController, DocumentTimelineTrackRef.LoopTrackBar> {
        val controller = TimelineFixtures.controller()
        val ref = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().first()
        return controller to ref
    }

    private fun ComposeUiTest.showPanel(controller: DocumentTimelineController) {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_100.dp, 260.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.hoverShows(tag: String, tooltip: String) {
        onNodeWithTag(tag).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        onNodeWithText(tooltip, useUnmergedTree = true).fetchSemanticsNode()
        onNodeWithTag(tag).performMouseInput { moveTo(center.copy(y = -200f)) }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
    }

    @Test
    fun `the sub-comp has a back button and a breadcrumb, and states its timing once`() = runComposeUiTest {
        val (controller, ref) = loopController()
        controller.enterLoopSubComp(ref.loopId)
        showPanel(controller)

        assertEquals(0, onAllNodesWithText("← Master", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
        val back = onNodeWithTag("ciacola-timeline-exit-subcomp")
        assertEquals("Back to Slide Timeline", back.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
        hoverShows("ciacola-timeline-exit-subcomp", "Back to Slide Timeline (Esc)")

        val slide = controller.currentPresentedSceneIndex.takeIf { it in ref.sceneIndices } ?: ref.sceneIndices.min()
        val crumb = onNodeWithTag("ciacola-timeline-subcomp-title", useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsProperties.Text].joinToString { it.text }
        assertEquals("Slide ${slide + 1} › ${ref.label} loop", crumb)

        // The period is stated once (the canvas draws no timing of its own), and never as ∞.
        val period = "${ref.effectivePeriodMs}ms"
        assertEquals(1, onAllNodesWithText(period, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size, "the period is stated once")
        assertEquals(0, onAllNodesWithText("∞", substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)

        // Prev/Next step build steps, which the loop does not have: they are not offered here.
        assertEquals(0, onAllNodesWithTag("ciacola-timeline-prev-beat").fetchSemanticsNodes().size)
        assertEquals(0, onAllNodesWithTag("ciacola-timeline-next-beat").fetchSemanticsNodes().size)

        back.performClick()
        waitForIdle()
        assertNull(controller.activeSubCompLoopId, "back returns to the slide timeline")
    }

    @Test
    fun `a loop row opens its timeline from a button or a double-click on the bar`() = runComposeUiTest {
        val (controller, ref) = loopController()
        showPanel(controller)

        val open = onNodeWithTag("ciacola-timeline-open-loop-${ref.loopId}")
        assertEquals("Open loop timeline", open.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
        open.performClick()
        waitForIdle()
        assertEquals(ref.loopId, controller.activeSubCompLoopId)
        controller.exitLoopSubComp()
        waitForIdle()

        onNodeWithTag("ciacola-doc-track-row-${ref.trackId}").performMouseInput { doubleClick(center) }
        waitForIdle()
        assertEquals(ref.loopId, controller.activeSubCompLoopId, "double-clicking the loop bar enters it")
    }

    @Test
    fun `Esc in the timeline leaves the sub-comp`() {
        val (controller, ref) = loopController()
        controller.enterLoopSubComp(ref.loopId)
        assertTrue(handleTimelineShortcut(controller, Key.Escape, isCommandDown = false, isShiftDown = false, textInputHasFocus = false))
        assertNull(controller.activeSubCompLoopId)
    }
}
