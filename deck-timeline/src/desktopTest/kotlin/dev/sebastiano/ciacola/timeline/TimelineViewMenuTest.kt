package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** The narrow transport bar's View menu says which playback toggles are on (#184). */
@OptIn(ExperimentalTestApi::class)
class TimelineViewMenuTest {

    private fun ComposeUiTest.stateOf(tag: String): String? =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    private fun ComposeUiTest.openMenu() {
        onNodeWithTag("ciacola-doc-timeline-zoom-menu", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    @Test
    fun `the View menu shows each playback toggle as checked or not`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.playCurrentSlideOnly = false
        controller.previewLoopsLive = true
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(500.dp, 360.dp)) {
                    DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false)
                }
            }
        }
        waitForIdle()
        openMenu()
        assertEquals("Not checked", stateOf("ciacola-timeline-this-slide-only"))
        assertEquals("Checked", stateOf("ciacola-timeline-preview-loops"))

        onNodeWithTag("ciacola-timeline-this-slide-only", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(true, controller.playCurrentSlideOnly)
        openMenu()
        assertEquals("Checked", stateOf("ciacola-timeline-this-slide-only"))
    }
}
