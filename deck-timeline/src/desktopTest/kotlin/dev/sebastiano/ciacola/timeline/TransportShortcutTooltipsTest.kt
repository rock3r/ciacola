package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Transport bar tooltips name the action, show its shortcut in the info slot, and say why a control is disabled. */
@OptIn(ExperimentalTestApi::class)
class TransportShortcutTooltipsTest {

    private fun ComposeUiTest.showPanel(controller: DocumentTimelineController) {
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_100.dp, 260.dp)) { DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false) }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.tooltipText(tag: String): Map<String, String> {
        onNodeWithTag(tag).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        val parts = listOf("description", "shortcut", "detail").mapNotNull { part ->
            runCatching {
                part to onNodeWithTag("ciacola-tooltip-$part", useUnmergedTree = true).fetchSemanticsNode()
                    .config[SemanticsProperties.Text].joinToString { it.text }
            }.getOrNull()
        }.toMap()
        onNodeWithTag(tag).performMouseInput { moveTo(center.copy(y = -200f)) }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        return parts
    }

    @Test
    fun `play shows Space and K as its shortcut`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showPanel(controller)

        val tip = tooltipText("ciacola-timeline-play")
        assertEquals("Play", tip["description"])
        assertTrue(tip["shortcut"] in setOf("Space / K", "␣ / K"), "Play's shortcut slot: ${tip["shortcut"]}")
        assertEquals(null, tip["detail"])
    }

    @Test
    fun `a disabled previous build step says why`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.seekToMs(0)
        showPanel(controller)

        onNodeWithTag("ciacola-timeline-prev-beat").assertIsNotEnabled()
        val prev = tooltipText("ciacola-timeline-prev-beat")
        assertEquals("Previous Build Step", prev["description"])
        assertEquals("J", prev["shortcut"])
        assertEquals("Already at the start of the deck", prev["detail"])

        onNodeWithTag("ciacola-timeline-next-beat").assertIsEnabled()
        assertEquals(null, tooltipText("ciacola-timeline-next-beat")["detail"])

        controller.seekToMs(controller.snapshot.snapshot.totalDurationMs)
        waitForIdle()
        onNodeWithTag("ciacola-timeline-prev-beat").assertIsEnabled()
        onNodeWithTag("ciacola-timeline-next-beat").assertIsNotEnabled()
        assertEquals("Already at the end of the deck", tooltipText("ciacola-timeline-next-beat")["detail"])
    }

    @Test
    fun `next build step says why it is disabled at the last step of a slide that playback stays on`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        val scene = controller.currentPresentedSceneIndex
        val rests = controller.snapshot.snapshot.eventBeats.filter { it.sceneIndex == scene }.map { it.timeMs }
        assertTrue(rests.size > 1, "the slide has steps")
        controller.playCurrentSlideOnly = true
        controller.seekToMs(rests.last() - 10)
        showPanel(controller)
        onNodeWithTag("ciacola-timeline-next-beat").assertIsEnabled()

        controller.seekToMs(rests.last())
        waitForIdle()
        onNodeWithTag("ciacola-timeline-next-beat").assertIsNotEnabled()
        assertEquals("Already at this slide's last Build Step", tooltipText("ciacola-timeline-next-beat")["detail"])

        controller.playCurrentSlideOnly = false
        waitForIdle()
        onNodeWithTag("ciacola-timeline-next-beat").assertIsEnabled()
    }

    @Test
    fun `the track filter and zoom controls carry their shortcuts`() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        showPanel(controller)

        assertEquals("Zoom in", tooltipText("ciacola-doc-timeline-zoom-in")["description"])
        assertEquals("=", tooltipText("ciacola-doc-timeline-zoom-in")["shortcut"])
        assertEquals("0", tooltipText("ciacola-doc-timeline-fit-all")["shortcut"])
        assertEquals("Showing every slide's tracks", tooltipText("ciacola-timeline-filter-all")["description"])
    }
}
