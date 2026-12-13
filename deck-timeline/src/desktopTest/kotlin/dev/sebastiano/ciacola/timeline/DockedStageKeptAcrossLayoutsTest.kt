package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.decorateInTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Opening the tracks or the Issues tab, a mode switch and a docking change only move or resize the
 * stage: the composed slide is kept, not built again (#514).
 */
@OptIn(ExperimentalTestApi::class)
class DockedStageKeptAcrossLayoutsTest {

    @Test
    fun theStageIsComposedOnceAcrossDockLayoutChanges() = runComposeUiTest {
        val window = DocumentTimelineWindow(
            controller = TimelineFixtures.controller(),
            initialDocked = true,
            initialExpanded = false,
        )
        var stageBuilds = 0
        setContent {
            Box(Modifier.size(1_280.dp, 800.dp)) {
                window.decorator.decorateInTheme(isDark = true) {
                    remember { Any().also { stageBuilds++ } }
                    Box(Modifier.size(320.dp, 180.dp))
                }
            }
        }
        waitForIdle()
        assertEquals(1, stageBuilds, "the stage is built once")

        val steps = listOf<Pair<String, () -> Unit>>(
            "open the tracks" to { window.timelineExpanded = true },
            "close the tracks" to { window.timelineExpanded = false },
            "open the Issues tab" to { window.alternateBottomContent = { Box(Modifier.size(100.dp)) } },
            "close the Issues tab" to { window.alternateBottomContent = null },
            "leave the dock (Review)" to { window.dockedInStoryWindow = false },
            "hide the chrome (Present)" to { window.showStudioChrome = false },
            "show the chrome" to { window.showStudioChrome = true },
            "dock again (Edit)" to { window.dockedInStoryWindow = true },
        )
        for ((label, step) in steps) {
            step()
            waitForIdle()
            assertEquals(1, stageBuilds, "the stage is kept after: $label")
        }
    }
}
