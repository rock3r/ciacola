package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The detached timeline window can be docked back from its own toolbar (#203). */
@OptIn(ExperimentalTestApi::class)
class DetachedTimelineDockTest {

    @Test
    fun `the detached toolbar has a Dock in Main Window button that docks`() = runComposeUiTest {
        val window = DocumentTimelineWindow(controller = TimelineFixtures.controller(), initialDetachedVisible = true)
        setContent { Box(Modifier.size(1_100.dp, 220.dp)) { window.Content() } }
        waitForIdle()

        val button = onNodeWithTag("ciacola-timeline-dock-in-main-window")
        assertEquals("Dock in Main Window", button.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single())
        button.performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(2_000)
        waitForIdle()
        onNodeWithText("Dock in Main Window", useUnmergedTree = true).fetchSemanticsNode()
        // The tooltip shows the keymap's first key: ⇧⌥⌘T on macOS, F6 elsewhere.
        val key = checkNotNull(StudioKeymap.Default.shortcutText(StudioActions.DetachedTimeline))
        onNodeWithText(key, useUnmergedTree = true).fetchSemanticsNode()

        button.performClick()
        waitForIdle()
        assertFalse(window.detachedWindowVisible, "the detached window closes")
        assertTrue(window.dockedInStoryWindow && window.timelineExpanded, "the timeline is docked, expanded, in the main window")
    }

    @Test
    fun `dockInMainWindow closes the detached window and docks the timeline expanded`() {
        val window = DocumentTimelineWindow(controller = TimelineFixtures.controller(), initialDetachedVisible = true)
        window.dockInMainWindow()
        assertTrue(window.dockedInStoryWindow && !window.detachedWindowVisible && window.timelineExpanded)
    }
}
