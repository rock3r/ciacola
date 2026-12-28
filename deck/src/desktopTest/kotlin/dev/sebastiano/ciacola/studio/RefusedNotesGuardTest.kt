package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.sync.COPY_NOTES_FAILED
import dev.sebastiano.ciacola.inspector.sync.DocumentSyncController
import dev.sebastiano.ciacola.inspector.sync.LocalSyncDialogsDrawInline
import dev.sebastiano.ciacola.inspector.sync.REFUSED_NOTES_REASON
import dev.sebastiano.ciacola.inspector.sync.RefusedNotesTestTags
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** Leaving a deck that refuses typed speaker notes asks first. The deck, its file and its close guard are real. */
@OptIn(ExperimentalTestApi::class)
class RefusedNotesGuardTest {
    private val dir: Path = Files.createTempDirectory("ciacola-refused-notes-")
    private val deckFile: Path = dir.resolve("notes.deck.json")
    private val store = DeckDocumentStore()
    private val fileSync = DeckFileSync(targetFile = deckFile, recoveryRootDir = dir.resolve("recovery"), store = store, pollIntervalMs = 60_000L)
    private val sync = DocumentSyncController(store = store, fileSync = fileSync, ownerContext = Dispatchers.Default)
    private lateinit var workspace: StudioWorkspaceController
    private lateinit var guard: RefusedNotesGuard

    private val copied = mutableListOf<String>()
    private var clipboardWorks = true
    private var leaves = 0
    private var slide by mutableStateOf("s1")

    @BeforeTest
    fun openDeck() {
        val document = DeckDocument(
            format = 1,
            id = "notes",
            title = "Notes",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(id = "s1", title = "One", beats = listOf(BeatSpec(notes = "Hello"))),
                SlideSpec(id = "s2", title = "Two", beats = listOf(BeatSpec())),
            ),
        )
        Files.writeString(deckFile, CanonicalJson.print(document))
        runBlocking { assertEquals(DeckLoadState.Loaded, fileSync.open()) }
        val specimens = AllDocumentDecks.foundation.specimens
        workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
        guard = RefusedNotesGuard(workspace, copyText = ::copy) { null }
    }

    @AfterTest
    fun closeDeck() {
        sync.close()
        fileSync.close()
        dir.toFile().deleteRecursively()
    }

    private fun copy(text: String): Boolean {
        if (clipboardWorks) copied += text
        return clipboardWorks
    }

    private fun savedNote(): String? = store.document.slides.first().beats.first().notes

    /** What quitting, closing and switching do: the guard, then the deck's own close guard. */
    private fun ComposeUiTest.leaveTheDeck() {
        runOnIdle { guard.leaveDeck { runBlocking { sync.requestClose(onAllowClose = { leaves++ }) } } }
        frames()
    }

    private fun ComposeUiTest.frames() {
        repeat(3) { mainClock.advanceTimeByFrame() }
        waitForIdle()
    }

    private fun ComposeUiTest.showNotes(extra: @Composable () -> Unit = {}) {
        mainClock.autoAdvance = false
        setKeymapContent {
            CompositionLocalProvider(
                LocalAuthoringTextInputTracker provides AuthoringTextInputFocusTracker(),
                LocalPendingTextEdits provides workspace.pendingTextEdits,
                LocalSyncDialogsDrawInline provides true,
            ) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(900.dp, 600.dp)) {
                        Column(Modifier.size(360.dp, 400.dp)) { StudioSpeakerNotesPanel(store = store, slideId = slide, beatIndex = 0) }
                        RefusedNotesDialogHost(guard)
                        extra()
                    }
                }
            }
        }
        frames()
    }

    private fun ComposeUiTest.field() = onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true)

    private fun ComposeUiTest.type(text: String) {
        field().performClick()
        frames()
        field().performTextReplacement(text)
        frames()
    }

    /** As the file sync does when the deck file gets a newer format. */
    private fun ComposeUiTest.makeReadOnly() {
        runOnIdle { store.setSyncState(SyncState.ReadOnly("Newer format")) }
        frames()
    }

    private fun ComposeUiTest.typeNotesThatTheDeckRefuses() {
        showNotes()
        type(TYPED)
        makeReadOnly()
        assertEquals("Hello", savedNote(), "precondition: the notes are not in the deck")
        assertFalse(store.isDirty, "precondition: the deck's own close guard has nothing to ask about")
    }

    private fun ComposeUiTest.click(tag: String) {
        onNodeWithTag(tag).performClick()
        frames()
    }

    private fun ComposeUiTest.assertAsks() {
        onNodeWithTag(RefusedNotesTestTags.DIALOG).assertExists()
        assertEquals(0, leaves, "Studio waits for the answer")
    }

    private fun ComposeUiTest.assertDoesNotAsk() {
        onNodeWithTag(RefusedNotesTestTags.DIALOG).assertDoesNotExist()
        assertFalse(guard.isAsking)
        assertEquals(1, leaves)
    }

    @Test
    fun copyingPutsExactlyTheTypedTextOnTheClipboardAndLeavesOnce() = runComposeUiTest {
        typeNotesThatTheDeckRefuses()
        leaveTheDeck()
        assertAsks()

        click(RefusedNotesTestTags.BTN_COPY_AND_LEAVE)

        assertEquals(listOf(TYPED), copied)
        assertDoesNotAsk()
        runOnIdle {
            guard.copyAndLeave()
            guard.leaveWithoutNotes()
        }
        assertEquals(1, leaves, "a second click does nothing")
        assertEquals(1, copied.size)
    }

    @Test
    fun leavingWithoutTheNotesCopiesNothing() = runComposeUiTest {
        typeNotesThatTheDeckRefuses()
        leaveTheDeck()
        assertAsks()

        click(RefusedNotesTestTags.BTN_LEAVE)

        assertDoesNotAsk()
        assertEquals(emptyList(), copied)
    }

    @Test
    fun stayingKeepsTheNotesAndTheNextLeaveAsksAgain() = runComposeUiTest {
        typeNotesThatTheDeckRefuses()
        leaveTheDeck()
        assertAsks()
        onNodeWithTag(RefusedNotesTestTags.BTN_STAY).assertIsFocused()
        onNodeWithTag(RefusedNotesTestTags.BTN_STAY).performKeyInput { pressKey(Key.Escape) }
        frames()
        assertFalse(guard.isAsking, "Escape stays")

        leaveTheDeck()
        assertAsks()
        click(RefusedNotesTestTags.BTN_STAY)
        assertFalse(guard.isAsking, "Cancel stays")
        assertEquals(0, leaves)
        assertEquals(emptyList(), copied)
        field().assertTextEquals(TYPED)

        runOnIdle { store.setSyncState(SyncState.Saved) }
        frames()
        assertEquals(TYPED.trimEnd(), savedNote(), "the notes are saved when the deck takes edits again")
    }

    @Test
    fun notesThatCannotBeCopiedKeepStudioOpen() = runComposeUiTest {
        typeNotesThatTheDeckRefuses()
        clipboardWorks = false
        leaveTheDeck()

        click(RefusedNotesTestTags.BTN_COPY_AND_LEAVE)

        assertAsks()
        onNodeWithText(COPY_NOTES_FAILED).assertExists()
    }

    @Test
    fun notesOfASlideThatIsNotShownAnyMoreAskToo() = runComposeUiTest {
        typeNotesThatTheDeckRefuses()
        runOnIdle { slide = "s2" }
        frames()
        field().assertTextEquals("")

        leaveTheDeck()

        assertAsks()
        click(RefusedNotesTestTags.BTN_COPY_AND_LEAVE)
        assertEquals(listOf(TYPED), copied)
    }

    @Test
    fun aDeckSwitchAsksOnceAndANewLeaveAsksAgain() = runComposeUiTest {
        typeNotesThatTheDeckRefuses()
        var switches = 0
        // A switch looks for typed text again, once the other deck is loaded.
        fun switchDeck() = guard.leaveDeck { if (!guard.asksBeforeLeaving { switches++ }) switches++ }
        runOnIdle { switchDeck() }
        frames()
        assertEquals(0, switches)

        click(RefusedNotesTestTags.BTN_LEAVE)
        assertFalse(guard.isAsking, "the author has answered already")
        assertEquals(1, switches)

        runOnIdle { switchDeck() }
        frames()
        assertTrue(guard.isAsking)
        assertEquals(1, switches)
    }

    @Test
    fun aDeckThatSavesDoesNotAsk() = runComposeUiTest {
        showNotes()
        type("Hello again")

        leaveTheDeck()

        assertDoesNotAsk()
        assertTrue("Hello again" in Files.readString(deckFile), "the notes are in the file")
    }

    @Test
    fun aReadOnlyDeckWithUnchangedNotesDoesNotAsk() = runComposeUiTest {
        showNotes()
        type("Hello again")
        type("Hello")
        makeReadOnly()

        leaveTheDeck()

        assertDoesNotAsk()
    }

    @Test
    fun aReadOnlyDeckWithBlankNotesDoesNotAsk() = runComposeUiTest {
        showNotes()
        type("  \n")
        makeReadOnly()

        leaveTheDeck()

        assertDoesNotAsk()
    }

    @Test
    fun notesOfTheDeckBeforeDoNotAsk() = runComposeUiTest {
        showNotes()
        // The field of the deck before can go away after the switch.
        workspace.pendingTextEdits.keepRefused("place", deck = DeckDocumentStore(), text = TYPED) { false }

        leaveTheDeck()

        assertDoesNotAsk()
    }

    @Test
    fun theExitWithoutTheStudioWindowIsHeldForTheNotesToo() = runComposeUiTest {
        val session = ActiveDeckSession(
            entry = DeckEntry(id = "notes", title = "Notes", externalFilePath = deckFile.toString()),
            source = DeckSource.File(deckFile, assetsDir = null),
            store = store,
            fileSync = fileSync,
            loadToken = 0,
        )
        val safeExit = StudioSafeExit(StudioDeckSessionHolder(session, closeSync = {}), copyText = ::copy)
        safeExit.bindTypedText(guard)
        showNotes {
            safeExit.saveFailure?.let { UnsavedDeckNotice(safeExit, it, onSaveCopy = { runBlocking { safeExit.saveCopyThenExit(this) } }) }
        }
        type(TYPED)
        makeReadOnly()

        runOnIdle { runBlocking { safeExit.saveThenExit(this, restart = false) { leaves++ } } }
        frames()
        assertEquals(0, leaves)
        assertEquals(REFUSED_NOTES_REASON, safeExit.saveFailure)
        onNodeWithText("Your speaker notes could not be saved, so Studio did not quit.").assertExists()

        onNodeWithText("Copy notes and quit").performClick()
        frames()
        assertEquals(listOf(TYPED), copied)
        assertEquals(1, leaves)
        assertNull(safeExit.saveFailure)
    }

    private companion object {
        /** With spaces at the end, which the deck would drop: the clipboard gets them as typed. */
        const val TYPED = "First line\n  second line  "
    }
}
