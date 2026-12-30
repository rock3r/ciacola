package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onChildAt
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.text.Text
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioCommandGate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * While the deck has nothing to show, every command that needs a slide is disabled by one rule
 * ([StudioNoUsableDeck.allows]): in the App Bar, in `⋯`, in the window key bindings and in the menus.
 * The save state of a file that did not load is neutral.
 */
@OptIn(ExperimentalTestApi::class)
class StudioNoUsableDeckActionsTest {

    private val broken = StudioNoUsableDeck.Unreadable(emptyList())

    @Test
    fun `a file that did not load keeps only the commands that need no deck`() {
        for (state in listOf(broken, StudioNoUsableDeck.NewerFormat("newer"))) {
            val kept = listOf(
                StudioActions.NewDeck, StudioActions.OpenDeck, StudioActions.ClearRecentDecks, StudioActions.CloseDeck,
                StudioActions.EditMode, StudioActions.KeyboardShortcuts, StudioActions.ReducedMotion,
            ) + StudioActions.SwitchToDeck
            for (action in kept) assertTrue(state.allows(action), "${action.id} stays available")
            val refused = listOf(
                StudioActions.Timeline, StudioActions.PresenterView, StudioActions.ReviewMode, StudioActions.PresentMode,
                StudioActions.ClickerStart, StudioActions.Issues, StudioActions.DeckTheme, StudioActions.Inspector,
                StudioActions.Overview, StudioActions.JumpToSlide, StudioActions.ExportPdf, StudioActions.ExportVideo,
                StudioActions.ExportSlideImage, StudioActions.InsertSlide, StudioActions.Undo, StudioActions.Redo,
                StudioActions.AddBuildStep, StudioActions.AskAgent, StudioActions.DetachedTimeline,
            )
            for (action in refused) {
                assertFalse(state.allows(action), "${action.id} needs a deck")
                assertEquals(state.reason, state.unavailableReason(action))
            }
            assertFalse(state.allowsSlideContent)
        }
    }

    @Test
    fun `an empty deck also keeps the commands that change the deck as a whole`() {
        val empty = StudioNoUsableDeck.NoSlides
        for (action in listOf(StudioActions.InsertSlide, StudioActions.PasteSlide, StudioActions.Undo, StudioActions.Redo, StudioActions.DeckTheme, StudioActions.OpenDeck)) {
            assertTrue(empty.allows(action), "${action.id} works on an empty deck")
        }
        for (action in listOf(StudioActions.Timeline, StudioActions.PresenterView, StudioActions.Issues, StudioActions.ExportPdf, StudioActions.PresentMode)) {
            assertFalse(empty.allows(action), "${action.id} needs a slide")
        }
        assertFalse(empty.allowsSlideContent, "a text or a shape needs a slide to go on")
        val none: StudioNoUsableDeck? = null
        assertTrue(none.allows(StudioActions.Timeline))
        assertNull(none.unavailableReason(StudioActions.PresenterView))
    }

    @Test
    fun `the save state of a file that did not load is neutral`() {
        val store = brokenStore()
        assertEquals(StudioSaveState.NotLoaded, studioSaveStateFor(store))
        assertNull(saveStateIcon(StudioSaveState.NotLoaded), "no check mark, no info mark, no warning")
        // An empty deck did load: its edits are saved, so its save state stays truthful.
        assertNotEquals(StudioSaveState.NotLoaded, studioSaveStateFor(emptyStore()))
        assertNotEquals(StudioSaveState.NotLoaded, studioSaveStateFor(createLoadedTestDeckStore()))
    }

    @Test
    fun `the workspace refuses commands that need a deck`() {
        val workspace = workspace(brokenStore())
        var ran = 0
        assertFalse(workspace.runCommand(StudioActions.Timeline, StudioCommandGate.Origin.Menu) { ran++ })
        assertFalse(workspace.runCommand(StudioActions.PresenterView, StudioCommandGate.Origin.Menu) { ran++ })
        assertEquals(0, ran, "a refused command does not run")
        assertTrue(workspace.runCommand(StudioActions.OpenDeck, StudioCommandGate.Origin.Menu) { ran++ })
        assertEquals(1, ran)
        assertEquals(StudioSaveState.NotLoaded, workspace.saveState)

        val emptyDeck = workspace(emptyStore())
        assertTrue(emptyDeck.runCommand(StudioActions.InsertSlide, StudioCommandGate.Origin.Menu) { ran++ })
        assertFalse(emptyDeck.runCommand(StudioActions.Timeline, StudioCommandGate.Origin.Menu) { ran++ })
    }

    @Test
    fun `the App Bar disables what needs a deck on a broken file`() = runDesktopComposeUiTest(width = 1_700, height = 200) {
        val calls = mutableListOf<String>()
        showAppBar(broken, calls)
        for (tag in listOf(
            "ciacola-app-bar-timeline", "ciacola-app-bar-presenter", "ciacola-app-bar-theme", "ciacola-app-bar-insert",
            "ciacola-app-bar-issues", "ciacola-app-bar-insights-menu", "ciacola-app-bar-inspector",
            "ciacola-app-bar-overview",
        )) {
            onNodeWithTag(tag, useUnmergedTree = true).assertIsNotEnabled()
        }
        // The breadcrumb's tag sits on its tooltip area; the Jewel button inside it is disabled.
        onNodeWithTag("ciacola-app-bar-breadcrumb", useUnmergedTree = true).onChildAt(0).assertIsNotEnabled()
        onNodeWithTag("ciacola-app-bar-overflow").assertIsEnabled()
        onNodeWithTag("ciacola-app-bar-timeline").performClick()
        onNodeWithTag("ciacola-app-bar-presenter").performClick()
        onNodeWithText("Present").performClick()
        onNodeWithText("Review").performClick()
        waitForIdle()
        assertEquals(emptyList(), calls, "a disabled control does nothing")
        val save = onNodeWithTag("ciacola-app-bar-save-state").fetchSemanticsNode().config
        assertEquals("Save state: Not loaded", save[SemanticsProperties.ContentDescription].single())

        // `⋯` lists Export and the inspector toggle disabled, and keeps Studio's own preferences.
        onNodeWithTag("ciacola-app-bar-overflow").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-overflow-export-pdf", useUnmergedTree = true).assertExists()
        onNodeWithText("Export PDF…").assertIsNotEnabled()
        onNodeWithText("Export Video (MP4)…").assertIsNotEnabled()
        onNodeWithText("Show Inspector").assertIsNotEnabled()
        onNodeWithText("Reduced Motion").assertIsEnabled()
    }

    @Test
    fun `the App Bar of an empty deck keeps Insert Slide and Deck Theme`() = runDesktopComposeUiTest(width = 1_700, height = 200) {
        val calls = mutableListOf<String>()
        showAppBar(StudioNoUsableDeck.NoSlides, calls)
        onNodeWithTag("ciacola-app-bar-insert", useUnmergedTree = true).assertIsEnabled()
        onNodeWithTag("ciacola-app-bar-theme", useUnmergedTree = true).assertIsEnabled()
        onNodeWithTag("ciacola-app-bar-timeline", useUnmergedTree = true).assertIsNotEnabled()
        onNodeWithTag("ciacola-app-bar-presenter", useUnmergedTree = true).assertIsNotEnabled()

        onNodeWithTag("ciacola-app-bar-insert").performClick()
        waitForIdle()
        onNodeWithText("Slide").assertIsEnabled()
        onNodeWithText("Text").assertIsNotEnabled()
        onNodeWithText("Slide").performClick()
        waitForIdle()
        assertEquals(listOf("insert-slide"), calls)
    }

    private fun androidx.compose.ui.test.ComposeUiTest.showAppBar(state: StudioNoUsableDeck, calls: MutableList<String>) {
        val actions = StudioAppBarActions(
            onSelectMode = { calls += "mode $it" },
            onUndo = { calls += "undo" },
            onRedo = { calls += "redo" },
            onToggleTheme = { calls += "theme" },
            onToggleIssues = { calls += "issues" },
            onToggleTimeline = { calls += "timeline" },
            onTogglePresenter = { calls += "presenter" },
            onToggleInspector = { calls += "inspector" },
            onExportPdf = { calls += "pdf" },
            onExportVideo = { calls += "video" },
            onToggleReducedMotion = {},
            onToggleOverview = { calls += "overview" },
            onOpenQuickJump = { calls += "jump" },
            onInsertElement = { calls += "insert-element" },
            onInsertSlide = { calls += "insert-slide" },
        )
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_600.dp, 60.dp)) {
                    StudioAppBar(
                        model = StudioAppBarModel(
                            breadcrumb = "No slides",
                            mode = StudioMode.Edit,
                            canUndo = false,
                            canRedo = false,
                            saveState = if (state is StudioNoUsableDeck.NoSlides) StudioSaveState.Saved else StudioSaveState.NotLoaded,
                            themeOpen = false,
                            issuesOpen = false,
                            timelineOpen = false,
                            presenterOpen = false,
                            errorCount = 0,
                            warningCount = 0,
                            inspectorVisible = false,
                            noUsableDeck = state,
                        ),
                        actions = actions,
                        deckSwitcher = { Text("Deck") },
                    )
                }
            }
        }
        waitForIdle()
    }

    private fun workspace(store: DeckDocumentStore): StudioWorkspaceController {
        val specimens = AllDocumentDecks.foundation.specimens
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
    }

    private fun brokenStore(): DeckDocumentStore = DeckDocumentStore().apply {
        markLoadInvalid(assertIs<DeckDecodeResult.Failure>(DeckDocumentCodec.decode("""{ "format": 1, "slides": [""")).errors)
    }

    private fun emptyStore(): DeckDocumentStore =
        createLoadedTestDeckStore(loadFoundationTestDocument().copy(slides = emptyList()))
}
