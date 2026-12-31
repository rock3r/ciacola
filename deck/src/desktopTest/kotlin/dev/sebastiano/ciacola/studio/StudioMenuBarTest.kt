package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.window.MenuScope
import androidx.compose.ui.window.setContent
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.welcome.DeckFileCommands
import javax.swing.JMenu
import javax.swing.JMenuBar
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class StudioMenuBarTest {

    @Test
    fun menuBarFollowsMacOsOrderWithHelpLastAndPlacesEveryWindowsItems() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val bar = JMenuBar()
        var slideImageExports = 0
        var exits = 0
        setContent {
            val workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = DocumentTimelineController(
                        store = store,
                        specimens = AllDocumentDecks.foundation.specimens,
                    ),
                    elementController = DocumentElementInspectorController(store = store),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = AllDocumentDecks.foundation.specimens),
                )
            }
            val actions = StudioMenuActions(
                onOpenDeck = {},
                onExportPdf = {},
                onExportVideo = {},
                onExportSlideImage = { slideImageExports++ },
                isExporting = false,
                reducedMotion = false,
                onToggleReducedMotion = {},
                ambientLoopsPaused = false,
                onToggleAmbientLoopsPaused = {},
                deckFiles = DeckFileCommands(onExit = { exits++ }),
            )
            val sections = StudioMenuSections(
                stageWindowItems = { Marker("stage") },
                deckItems = { Marker("deck") },
                showItems = { Marker("show") },
                timelineItems = { Marker("timeline") },
                reviewItems = { Marker("review") },
                themeItems = { Marker("theme") },
                linterItems = { Marker("linter") },
                insightsSettingsItem = { Marker("insights") },
                inspectorTabItems = { Marker("tabs") },
            )
            val parent = rememberCompositionContext()
            DisposableEffect(Unit) {
                val composition = bar.setContent(parent) { StudioMenus(workspace, actions, sections) }
                onDispose { composition.dispose() }
            }
        }
        waitForIdle()

        val menus = (0 until bar.menuCount).map { bar.getMenu(it) }
        assertEquals(StudioMenuTitles, menus.map { it.text })
        assertEquals(listOf("File", "Edit", "View", "Deck", "Show", "Window", "Help"), StudioMenuTitles)
        assertTrue(menus.all { it.itemCount > 0 }, "No top-level menu may be empty")

        fun labels(title: String): List<String> = menus.single { it.text == title }.allLabels()
        assertEquals(
            listOf(
                "New Deck…", "Open…", "Open Recent", "Clear Recent Decks", "Close Deck", "Open Recovery Copy…",
                "Export", "PDF…", "Video (MP4)…", "Current Slide as Image…", "Exit",
            ),
            labels("File"),
        )
        menus.single { it.text == "File" }.let { file -> file.getItem(file.itemCount - 1) }.doClick()
        waitForIdle()
        assertEquals(1, exits, "File ▸ Exit closes the app")
        val exportMenu = menus.single { it.text == "File" }.let { file ->
            (0 until file.itemCount).mapNotNull { file.getItem(it) }.filterIsInstance<JMenu>().single { it.text == "Export" }
        }
        val slideImageItem = (0 until exportMenu.itemCount).map { exportMenu.getItem(it) }
            .single { it.text == "Current Slide as Image…" }
        assertTrue(slideImageItem.isEnabled)
        slideImageItem.doClick()
        waitForIdle()
        assertEquals(1, slideImageExports, "The menu item runs the slide image export")
        assertTrue("stage" in labels("View"))
        assertEquals(
            listOf("deck", "insights", "Theme", "theme", "Check for Issues", "linter", "Review Comments", "review"),
            labels("Deck"),
        )
        assertEquals(listOf("show"), labels("Show"))
        assertEquals(listOf("timeline", "tabs"), labels("Window"))
        assertEquals(listOf("Keyboard Shortcuts…", "Show Log File"), labels("Help"))

        fun addBuildStep() = menus.single { it.text == "Edit" }.let { edit -> (0 until edit.itemCount).mapNotNull { edit.getItem(it) } }
            .single { it.text == "Add Build Step" }
        assertTrue(addBuildStep().isEnabled)
        val toReturnSlide = store.edit { doc ->
            doc.copy(slides = listOf(doc.slides[0].copy(nodes = emptyList(), reprise = doc.slides[1].id)) + doc.slides.drop(1))
        }
        assertTrue(toReturnSlide)
        waitForIdle()
        assertFalse(addBuildStep().isEnabled, "The stage always shows one step of a return slide")
    }

    private fun JMenu.allLabels(): List<String> = (0 until itemCount).mapNotNull { getItem(it) }.flatMap { item ->
        if (item is JMenu) listOf(item.text) + item.allLabels() else listOf(item.text)
    }
}

@androidx.compose.runtime.Composable
private fun MenuScope.Marker(label: String) {
    Item(text = label, onClick = {})
}
