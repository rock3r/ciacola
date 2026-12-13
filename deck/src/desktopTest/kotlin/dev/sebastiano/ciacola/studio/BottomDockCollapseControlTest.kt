package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Issues tab of the bottom dock closes with the Timeline tab's own collapse control, not a
 * separate `×` (#517): it closes Issues and collapses the dock to the header band.
 */
@OptIn(ExperimentalTestApi::class)
class BottomDockCollapseControlTest {

    @Test
    fun issuesTabCollapsesTheDockLikeTheTimelineTab() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        lateinit var workspace: StudioWorkspaceController
        lateinit var timelineWindow: DocumentTimelineWindow
        setKeymapContent {
            val timelineController = remember {
                DocumentTimelineController(store = store, specimens = AllDocumentDecks.foundation.specimens)
            }
            timelineWindow = rememberDocumentTimelineWindow(controller = timelineController, initialDocked = true, initialExpanded = true)
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = timelineController,
                    elementController = DocumentElementInspectorController(store = store),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = AllDocumentDecks.foundation.specimens),
                )
            }
            workspace.timelineWindow = timelineWindow
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(200.dp, 60.dp)) { StudioBottomIssuesDockHeaderTrailing(workspace) }
            }
        }
        runOnIdle { workspace.issuesDockOpen = true }
        waitForIdle()

        val control = onNodeWithTag("ciacola-issues-dock-close", useUnmergedTree = true)
        control.assertIsDisplayed()
        // The collapse icon, read out as a collapse: no `Close` glyph or wording.
        onNode(
            SemanticsMatcher("collapse description") {
                it.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }?.contains("Collapse issues") == true
            },
            useUnmergedTree = true,
        ).assertExists()
        val size = control.fetchSemanticsNode().size
        assertTrue(size.width == size.height, "The control is the transport bar's square icon button: $size")

        control.performClick()
        waitForIdle()
        assertFalse(workspace.issuesDockOpen, "Collapse closes Issues")
        assertFalse(timelineWindow.timelineExpanded, "Collapse folds the dock to its header band, as the Timeline tab's control does")
    }
}
