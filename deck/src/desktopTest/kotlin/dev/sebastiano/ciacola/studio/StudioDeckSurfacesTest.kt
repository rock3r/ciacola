package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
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
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The windows, docks and dialogs that need a deck follow the same rule as the App Bar and the menus
 * ([StudioNoUsableDeck.allows]): they close when the deck stops being usable, and they cannot open
 * again until a usable deck is open.
 */
@OptIn(ExperimentalTestApi::class)
class StudioDeckSurfacesTest {

    private val broken = StudioNoUsableDeck.Unreadable(emptyList())

    /** A coordinator with every surface bound to a plain flag, and the deck state in [deck]. */
    private class Harness {
        var deck: StudioNoUsableDeck? = null
        val surfaces = StudioModeSurfaces(noUsableDeck = { deck })
        val open = StudioSurface.entries.associateWith { false }.toMutableMap()

        init {
            for (surface in StudioSurface.entries) surfaces.bind(surface, { open.getValue(surface) }) { open[surface] = it }
        }

        fun openAll() = StudioSurface.entries.forEach { open[it] = true }

        fun openOnes(): Set<StudioSurface> = open.filterValues { it }.keys
    }

    @Test
    fun everySurfaceNamesTheCommandThatOpensIt() {
        val needsADeck = StudioSurface.entries.filter { it.command != null }.toSet()
        assertEquals(
            StudioSurface.entries.toSet() - setOf(StudioSurface.InsightsSettingsDialog, StudioSurface.WarmUpNotice),
            needsADeck,
            "only Studio's own settings and the warm-up notice (which has no open state) need no deck",
        )
        assertEquals(StudioActions.Issues, StudioSurface.IssuesDock.command)
        assertEquals(StudioActions.PresenterView, StudioSurface.PresenterWindow.command)
        assertEquals(StudioActions.DeckTheme, StudioSurface.DeckThemeDialog.command)
    }

    @Test
    fun aBrokenDeckClosesEverySurfaceThatNeedsADeck() {
        for (state in listOf(broken, StudioNoUsableDeck.NewerFormat("newer"))) {
            val h = Harness()
            h.openAll()
            h.deck = state
            assertEquals(
                StudioSurface.entries.filter { it.command != null }.toSet(),
                h.surfaces.openSurfacesThatNeedADeck().toSet(),
            )
            h.surfaces.closeWhatNeedsADeck()
            assertEquals(
                setOf(StudioSurface.InsightsSettingsDialog, StudioSurface.WarmUpNotice),
                h.openOnes(),
                "with $state only the surfaces that need no deck stay open",
            )
            assertTrue(h.surfaces.openSurfacesThatNeedADeck().isEmpty())
        }
    }

    @Test
    fun aUsableDeckClosesNothing() {
        val h = Harness()
        h.openAll()
        h.surfaces.closeWhatNeedsADeck()
        assertEquals(StudioSurface.entries.toSet(), h.openOnes())
    }

    @Test
    fun anEmptyDeckKeepsTheDeckThemeSurfaces() {
        val h = Harness()
        h.openAll()
        h.deck = StudioNoUsableDeck.NoSlides
        h.surfaces.closeWhatNeedsADeck()
        assertEquals(
            setOf(
                StudioSurface.DeckThemeDialog,
                StudioSurface.DeckThemeSideWindow,
                StudioSurface.FontSheets,
                StudioSurface.InsightsSettingsDialog,
                StudioSurface.WarmUpNotice,
            ),
            h.openOnes(),
            "an empty deck keeps Deck Theme and its font sheets",
        )
    }

    @Test
    fun noSurfaceThatNeedsADeckMayOpenWithoutOne() {
        val h = Harness()
        h.deck = broken
        for (surface in StudioSurface.entries) {
            for (mode in StudioMode.entries) {
                val expected = surface.command == null && (mode != StudioMode.Present || surface.belongsTo(StudioMode.Present))
                assertEquals(expected, h.surfaces.mayOpen(surface, mode), "$surface in $mode with a broken deck")
            }
        }
        h.deck = StudioNoUsableDeck.NoSlides
        assertTrue(h.surfaces.mayOpen(StudioSurface.DeckThemeDialog, StudioMode.Edit))
        assertTrue(h.surfaces.mayOpen(StudioSurface.DeckThemeSideWindow, StudioMode.Present))
        assertFalse(h.surfaces.mayOpen(StudioSurface.IssuesDock, StudioMode.Edit))
        assertFalse(h.surfaces.mayOpen(StudioSurface.PresenterWindow, StudioMode.Edit))

        h.deck = null
        for (surface in StudioSurface.entries) assertTrue(h.surfaces.mayOpen(surface, StudioMode.Edit), "$surface opens again")
    }

    @Test
    fun whatTheDeckClosedDoesNotComeBackByItself() {
        val h = Harness()
        h.open[StudioSurface.IssuesDock] = true
        h.open[StudioSurface.ReviewPanel] = true
        h.surfaces.onModeChanged(StudioMode.Review, StudioMode.Present)
        assertTrue(h.surfaces.willRestore(StudioSurface.IssuesDock))

        // The deck breaks while Studio is in Present: the dock would have come back in Edit.
        h.deck = broken
        h.surfaces.closeWhatNeedsADeck()
        assertFalse(h.surfaces.willRestore(StudioSurface.IssuesDock), "a broken deck forgets the dock")
        assertFalse(h.surfaces.willRestore(StudioSurface.ReviewPanel), "and the Review panel")
        h.surfaces.onModeChanged(StudioMode.Present, StudioMode.Edit)
        assertFalse(h.open.getValue(StudioSurface.IssuesDock))

        // A usable deck again: nothing opens on its own, and a mode change brings nothing back.
        h.open[StudioSurface.PresenterWindow] = true
        h.surfaces.closeWhatNeedsADeck()
        assertFalse(h.open.getValue(StudioSurface.PresenterWindow), "the Presenter window closes too")
        h.deck = null
        h.surfaces.closeWhatNeedsADeck()
        h.surfaces.onModeChanged(StudioMode.Edit, StudioMode.Review)
        assertEquals(emptySet(), h.openOnes())
    }

    @Test
    fun cleanShowKeepsThePresenterWindow() {
        val h = Harness()
        h.openAll()
        h.surfaces.cleanShow()
        assertEquals(setOf(StudioSurface.PresenterWindow), h.openOnes())
    }

    @Test
    fun theWorkspaceTogglesRefuseToOpenWhatNeedsADeck() {
        val ws = workspace(createLoadedTestDeckStore())
        val fake = FakeWindows(ws)
        ws.store = brokenStore()

        ws.toggleDeckLinter()
        ws.showIssuesDock()
        ws.toggleDesignSystemEditor()
        ws.toggleDetachedTimeline()
        ws.onTogglePresenter?.invoke()
        assertFalse(ws.issuesDockOpen, "the Issues toggle does not open the dock")
        assertFalse(ws.themeSheetOpen, "F7 does not open the Deck Theme dialog")
        assertFalse(fake.presenter, "the Presenter view does not open")

        // An empty deck keeps the Deck Theme dialog.
        ws.store = createLoadedTestDeckStore(loadFoundationTestDocument().copy(slides = emptyList()))
        ws.toggleDesignSystemEditor()
        assertTrue(ws.themeSheetOpen, "F7 opens the Deck Theme dialog on an empty deck")
        ws.toggleDesignSystemEditor()
        ws.toggleDeckLinter()
        assertFalse(ws.issuesDockOpen)

        ws.store = createLoadedTestDeckStore()
        ws.toggleDeckLinter()
        ws.onTogglePresenter?.invoke()
        assertTrue(ws.issuesDockOpen, "a usable deck opens the dock again")
        assertTrue(fake.presenter, "and the Presenter view")
    }

    @Test
    fun switchingToABrokenDeckClosesWhatWasOpen() = runComposeUiTest {
        val ws = workspace(createLoadedTestDeckStore())
        val fake = FakeWindows(ws)
        setContent {
            LaunchedEffect(ws) { ws.followDeckUsability() }
            Box(Modifier)
        }
        ws.issuesDockOpen = true
        fake.presenter = true
        fake.themeWindow = true
        fake.issuesWindow = true
        ws.themeSheetOpen = true
        waitForIdle()
        assertTrue(ws.issuesDockOpen && ws.themeSheetOpen && fake.presenter, "a usable deck keeps everything open")

        ws.store = brokenStore()
        waitForIdle()
        assertFalse(ws.issuesDockOpen, "the Issues dock closes")
        assertFalse(ws.themeSheetOpen, "the Deck Theme dialog closes")
        assertFalse(fake.presenter, "the Presenter window closes")
        assertFalse(fake.themeWindow, "the Deck Theme side window closes")
        assertFalse(fake.issuesWindow, "the Issues side window closes")

        // A path that opens the dock without asking first is undone at once.
        ws.issuesDockOpen = true
        waitForIdle()
        assertFalse(ws.issuesDockOpen, "nothing that needs a deck stays open without one")

        ws.store = createLoadedTestDeckStore()
        waitForIdle()
        assertFalse(ws.issuesDockOpen, "a usable deck does not reopen the dock by itself")
        ws.issuesDockOpen = true
        waitForIdle()
        assertTrue(ws.issuesDockOpen, "and lets it open again")
    }

    /** Fake side windows and Presenter window, wired the way the Studio root wires the real ones. */
    private class FakeWindows(ws: StudioWorkspaceController) {
        var presenter by mutableStateOf(false)
        var themeWindow by mutableStateOf(false)
        var issuesWindow by mutableStateOf(false)

        init {
            ws.isPresenterOpenProvider = { presenter }
            ws.onTogglePresenter = {
                if (presenter || ws.modeSurfaces.mayOpen(StudioSurface.PresenterWindow, ws.mode)) presenter = !presenter
            }
            ws.designSidecarVisibleProvider = { themeWindow }
            ws.setDesignSidecarVisible = { themeWindow = it }
            ws.lintSidecarVisibleProvider = { issuesWindow }
            ws.setLintSidecarVisible = { issuesWindow = it }
        }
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
}
