package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.sync.DocumentLoadStateGate
import dev.sebastiano.ciacola.inspector.sync.DocumentSyncController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** The shell-level state for a deck that has nothing to show: a broken file or a deck with no slides. */
@OptIn(ExperimentalTestApi::class)
class StudioNoUsableDeckTest {

    @Test
    fun breadcrumbSaysNoSlidesInsteadOfSlideOneOfOne() {
        assertEquals("No slides", formatStudioBreadcrumb(0, 0, null, 0, 1))
        assertEquals("No slides", formatStudioBreadcrumb(3, 0, "Title", 0, 2))
        assertEquals("Slide 1 of 1", formatStudioBreadcrumb(0, 1, null, 0, 1))
    }

    @Test
    fun stateFollowsTheLoadStateAndTheSlideCount() {
        assertNull(studioNoUsableDeck(createLoadedTestDeckStore()))
        assertEquals(StudioNoUsableDeck.NoSlides, studioNoUsableDeck(emptyDeckStore()))
        val broken = DeckDocumentStore().apply { markLoadInvalid(decodeErrors(TRUNCATED_JSON)) }
        assertIs<StudioNoUsableDeck.Unreadable>(studioNoUsableDeck(broken))
        assertNull(studioNoUsableDeck(DeckDocumentStore()), "a deck that is still loading is not reported")
    }

    @Test
    fun errorLinesGiveThePositionAndNeverQuoteTheFile() {
        val lines = noUsableDeckErrorLines(decodeErrors(TRUNCATED_JSON))
        assertEquals(1, lines.size, "$lines")
        assertTrue(lines.single().startsWith("Line "), lines.single())
        assertTrue(lines.single().contains("column"), lines.single())
        for (secret in listOf("secret-slide-text", "JSON input", "\"nodes\"")) {
            assertFalse(secret in lines.single(), "the line quotes the file: ${lines.single()}")
        }
    }

    @Test
    fun noLoadedDeckNeverReplacesTheRememberedDeck() = runComposeUiTest {
        val previous = DeckEntry(id = "good", title = "Good Deck")
        val brokenEntry = DeckEntry(id = "broken", title = "Broken Deck")
        val store = DeckDocumentStore().apply { markLoadInvalid(decodeErrors(TRUNCATED_JSON)) }
        val fallback = StudioDeckFallback().apply { lastUsableDeck = previous }
        val remembered = mutableListOf<String>()
        val session = ActiveDeckSession(brokenEntry, DeckSource.Resource("decks/broken.deck.json", "decks/broken.assets"), store, null, 1)
        setContent {
            BindNoUsableDeck(fallback, session, onOpenDeckFile = {}, onSwitchToDeck = {}) { remembered += it.id }
        }
        waitForIdle()
        assertEquals(emptyList(), remembered, "a deck that failed to load is not remembered")
        assertEquals(previous, fallback.reopenTarget, "the last deck that loaded is offered under Reopen")

        // Fixing the file loads the deck: only now does it become the remembered deck.
        runOnIdle { store.loadInitial(loadFoundationTestDocument()) }
        waitForIdle()
        assertEquals(listOf("broken"), remembered)
        assertEquals(brokenEntry, fallback.lastUsableDeck)
        assertNull(fallback.reopenTarget, "the open deck is not offered under Reopen")
    }

    @Test
    fun brokenFileKeepsTheAppBarAndTheDeckSwitcher() = runComposeUiTest {
        val dir = Files.createTempDirectory("ciacola-no-usable-deck")
        val file = dir.resolve("broken.deck.json").also { Files.writeString(it, TRUNCATED_JSON) }
        val store = DeckDocumentStore()
        val sync = DeckFileSync(file, dir.resolve("recovery"), store)
        try {
            assertIs<DeckLoadState.Invalid>(runBlocking { sync.open() })
            val controller = DocumentSyncController(store, sync)
            val previous = DeckEntry(id = "good", title = "Good Deck")
            val switchedTo = mutableListOf<DeckEntry>()
            lateinit var workspace: StudioWorkspaceController
            setContent {
                workspace = rememberWorkspace(store)
                workspace.syncController = controller
                workspace.deckFallback.apply {
                    currentDeck = DeckEntry(id = "broken", title = "Broken Deck")
                    currentFile = file
                    lastUsableDeck = previous
                    onSwitchToDeck = { switchedTo += it }
                }
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(1000.dp, 700.dp)) {
                        DocumentLoadStateGate(store, controller, onAllowClose = {}, unusableFileInContent = true) {
                            ShellWithFakeChrome(workspace)
                        }
                    }
                }
            }
            waitForIdle()
            onNodeWithTag("fake-deck-switcher").assertExists()
            onNodeWithTag(NoUsableDeckTestTags.ERROR_PANEL).assertExists()
            onNodeWithTag("fake-stage").assertDoesNotExist()
            onNodeWithText("“broken.deck.json” could not be opened").assertExists()
            val errorLine = onAllNodesWithTag(NoUsableDeckTestTags.ERROR_LINE).fetchSemanticsNodes().single()
                .config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString()
            assertTrue(errorLine.startsWith("Line "), errorLine)
            assertFalse("secret-slide-text" in errorLine, errorLine)

            // Review and Present need a slide: the mode stays Edit.
            runOnIdle { workspace.switchMode(StudioMode.Present) }
            runOnIdle { workspace.switchMode(StudioMode.Review) }
            assertEquals(StudioMode.Edit, workspace.mode)

            onNodeWithTag(NoUsableDeckTestTags.REOPEN).performClick()
            assertEquals(listOf(previous), switchedTo)
        } finally {
            sync.close()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun aBrokenFileThatStudioDoesNotWatchSaysToOpenItAgain() = runComposeUiTest {
        val dir = Files.createTempDirectory("ciacola-no-usable-deck")
        val file = dir.resolve("broken.deck.json").also { Files.writeString(it, TRUNCATED_JSON) }
        assertTrue(file.toFile().setWritable(false))
        try {
            val entry = DeckEntry(id = "broken", title = "Broken Deck", externalFilePath = file.toString())
            val session = openInitialDeckSession(entry, dir.resolve("recovery"), decksDirProperty = null)
            assertNull(session.fileSync, "a file that cannot be written has no file sync")
            setContent {
                val workspace = rememberWorkspace(session.store)
                workspace.deckFallback.currentDeck = entry
                workspace.deckFallback.currentFile = file
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(1000.dp, 700.dp)) { ShellWithFakeChrome(workspace) }
                }
            }
            waitForIdle()
            onNodeWithTag(NoUsableDeckTestTags.ERROR_PANEL).assertExists()
            onNodeWithText("Fix the file and save it. Studio opens it again by itself.").assertDoesNotExist()
            onNodeWithText("Fix the file and save it. Then choose Open Deck… to open it again.").assertExists()
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun emptyDeckOffersAddSlideAsOneUndoStep() = runComposeUiTest {
        val store = emptyDeckStore()
        lateinit var workspace: StudioWorkspaceController
        setContent {
            workspace = rememberWorkspace(store)
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1000.dp, 700.dp)) { ShellWithFakeChrome(workspace) }
            }
        }
        waitForIdle()
        onNodeWithTag("fake-deck-switcher").assertExists()
        onNodeWithTag(NoUsableDeckTestTags.EMPTY_PANEL).assertExists()
        onNodeWithTag("fake-stage").assertDoesNotExist()
        runOnIdle { workspace.switchMode(StudioMode.Present) }
        assertEquals(StudioMode.Edit, workspace.mode, "Present needs a slide")

        onNodeWithTag(NoUsableDeckTestTags.ADD_SLIDE).assertIsEnabled().performClick()
        waitForIdle()
        assertEquals(1, store.document.slides.size)
        onNodeWithTag(NoUsableDeckTestTags.PANEL).assertDoesNotExist()
        onNodeWithTag("fake-stage").assertExists()

        runOnIdle { store.undo() }
        waitForIdle()
        assertEquals(0, store.document.slides.size, "one Undo removes the added slide")
        assertFalse(store.canUndo, "adding the slide was one undo step")
        onNodeWithTag(NoUsableDeckTestTags.EMPTY_PANEL).assertExists()
    }

    @Composable
    private fun rememberWorkspace(store: DeckDocumentStore): StudioWorkspaceController {
        val specimens = AllDocumentDecks.foundation.specimens
        return remember {
            StudioWorkspaceController(
                store = store,
                timelineController = DocumentTimelineController(store = store, specimens = specimens),
                elementController = DocumentElementInspectorController(store = store, specimens = specimens),
                themeController = DocumentThemeInspectorController(store = store),
                lintController = DocumentDeckLintController(store = store, specimens = specimens),
            )
        }
    }

    @Composable
    private fun ShellWithFakeChrome(workspace: StudioWorkspaceController) {
        StudioShell(
            workspace = workspace,
            appBar = { Box(Modifier.size(200.dp, 36.dp).testTag("fake-deck-switcher")) },
            themeSheet = {},
        ) {
            Box(Modifier.fillMaxSize().focusable().testTag("fake-stage"))
        }
    }

    private fun emptyDeckStore(): DeckDocumentStore = createLoadedTestDeckStore(
        loadFoundationTestDocument().copy(slides = emptyList()),
    )

    private fun decodeErrors(json: String) =
        assertIs<DeckDecodeResult.Failure>(DeckDocumentCodec.decode(json)).errors

    private companion object {
        /** A deck file cut off in the middle of its first slide. */
        val TRUNCATED_JSON = """
            {
              "format": 1,
              "id": "broken",
              "title": "Broken",
              "slides": [
                { "id": "a", "title": "secret-slide-text", "nodes": [
        """.trimIndent()
    }
}
