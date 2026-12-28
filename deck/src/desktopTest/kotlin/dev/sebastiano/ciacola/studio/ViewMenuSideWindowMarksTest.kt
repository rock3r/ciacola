package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.window.setContent
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import javax.swing.JMenuBar
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Present shows Deck Theme and Issues as side windows. Their View menu items show a check mark for those too. */
@OptIn(ExperimentalTestApi::class)
class ViewMenuSideWindowMarksTest {
    @Test
    fun `the View menu marks the side windows that are open in Present`() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        var themeWindow by mutableStateOf(false)
        var issuesWindow by mutableStateOf(false)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
        workspace.designSidecarVisibleProvider = { themeWindow }
        workspace.setDesignSidecarVisible = { themeWindow = it }
        workspace.lintSidecarVisibleProvider = { issuesWindow }
        workspace.setLintSidecarVisible = { issuesWindow = it }
        val actions = StudioMenuActions(
            onOpenDeck = {},
            onExportPdf = {},
            onExportVideo = {},
            onExportSlideImage = {},
            isExporting = false,
            reducedMotion = false,
            onToggleReducedMotion = {},
            ambientLoopsPaused = false,
            onToggleAmbientLoopsPaused = {},
        )
        val sections = StudioMenuSections(
            stageWindowItems = {},
            deckItems = {},
            showItems = {},
            timelineItems = {},
            reviewItems = {},
            themeItems = {},
            linterItems = {},
            insightsSettingsItem = {},
            inspectorTabItems = {},
        )
        val bar = JMenuBar()
        setContent {
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent) { StudioMenus(workspace, actions, sections) }
                onDispose { composition.dispose() }
            }
        }
        waitForIdle()
        fun marked(title: String): Boolean {
            val view = (0 until bar.menuCount).map { bar.getMenu(it) }.single { it.text == "View" }
            return (0 until view.itemCount).mapNotNull { view.getItem(it) }.single { it.text == title }.isSelected
        }
        val theme = StudioActions.DeckTheme.title
        val issues = StudioActions.Issues.title

        runOnIdle { workspace.switchMode(StudioMode.Present) }
        waitForIdle()
        assertFalse(marked(theme))
        assertFalse(marked(issues))

        runOnIdle {
            workspace.toggleDesignSystemEditor()
            workspace.toggleDeckLinter()
        }
        waitForIdle()
        assertTrue(themeWindow && issuesWindow, "both side windows are open")
        assertTrue(marked(theme), "Deck Theme is open, so its item has a check mark")
        assertTrue(marked(issues), "Issues is open, so its item has a check mark")

        runOnIdle { workspace.toggleDesignSystemEditor() }
        waitForIdle()
        assertFalse(marked(theme), "the window is closed again")
        assertTrue(marked(issues))
    }
}
