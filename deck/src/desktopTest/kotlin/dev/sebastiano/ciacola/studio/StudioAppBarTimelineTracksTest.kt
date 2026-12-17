package dev.sebastiano.ciacola.studio

import androidx.compose.ui.state.ToggleableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import dev.bnorm.storyboard.text.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The App Bar's F9 action expands and collapses the timeline's tracks; the collapsed bar stays on
 * screen either way, so the button names the tracks and is lit only while they are open (#185).
 */
@OptIn(ExperimentalTestApi::class)
class StudioAppBarTimelineTracksTest {

    @Test
    fun `the timeline button names the tracks and is lit only while they are open`() = runDesktopComposeUiTest(width = 1_600, height = 200) {
        var tracksOpen by mutableStateOf(false)
        val actions = StudioAppBarActions(
            onSelectMode = {},
            onUndo = {},
            onRedo = {},
            onToggleTheme = {},
            onToggleIssues = {},
            onToggleTimeline = {},
            onTogglePresenter = {},
        )
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_440.dp, 60.dp)) {
                    StudioAppBar(
                        model = StudioAppBarModel(
                            breadcrumb = "Slide 1 of 3",
                            mode = StudioMode.Edit,
                            canUndo = false,
                            canRedo = false,
                            saveState = StudioSaveState.Saved,
                            themeOpen = false,
                            issuesOpen = false,
                            timelineOpen = tracksOpen,
                            presenterOpen = false,
                            errorCount = 0,
                            warningCount = 0,
                        ),
                        actions = actions,
                        deckSwitcher = { Text("Deck") },
                    )
                }
            }
        }
        waitForIdle()

        // Collapsed: the bar is on screen, the tracks are not.
        val collapsed = onNodeWithTag("ciacola-app-bar-timeline").fetchSemanticsNode().config
        assertEquals("Tracks", collapsed[SemanticsProperties.Text].single().text)
        assertEquals("Expand Timeline Tracks", collapsed[SemanticsProperties.ContentDescription].single())
        assertEquals(ToggleableState.Off, collapsed[SemanticsProperties.ToggleableState], "off while the tracks are collapsed")

        runOnIdle { tracksOpen = true }
        waitForIdle()
        val expanded = onNodeWithTag("ciacola-app-bar-timeline").fetchSemanticsNode().config
        assertEquals(ToggleableState.On, expanded[SemanticsProperties.ToggleableState], "on while the tracks are open")
    }
}
