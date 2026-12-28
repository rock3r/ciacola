package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test

/** Studio starts with the timeline docked, so the shell window is built with no Issues panel of its own. */
@OptIn(ExperimentalTestApi::class)
class IssuesPanelWithDetachedTimelineTest {
    @Test
    fun theIssuesPanelShowsOnceTheTimelineIsDetached() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val timeline = DocumentTimelineController(store)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = timeline,
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store),
            lintController = DocumentDeckLintController(store),
        )
        setContent {
            val timelineWindow = rememberDocumentTimelineWindow(controller = timeline, initialDocked = true)
            remember(timelineWindow) { workspace.timelineWindow = timelineWindow }
            val shell = rememberStudioShellWindow(
                workspace = workspace,
                appBar = {},
                themeSheet = {},
                issuesDock = if (timelineWindow.dockedInStoryWindow) null else {
                    { Box(Modifier.size(1_000.dp, 160.dp).testTag("issues-panel")) }
                },
            )
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_000.dp, 700.dp)) { shell.decorator.decorate { Box(Modifier.fillMaxSize()) } }
            }
        }
        waitForIdle()

        runOnIdle {
            workspace.toggleDetachedTimeline()
            workspace.toggleDeckLinter()
        }
        waitForIdle()

        onNodeWithTag("issues-panel").assertExists()
    }
}
