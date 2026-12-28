package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.SaveRefusedNotesEffect
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.jetbrains.skiko.hostOs

/** Speaker notes in the Studio main window: saved on a debounce or on blur, one undo step per burst. */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class StudioSpeakerNotesPanelTest {

    private fun store() = DeckDocumentStore(
        DeckDocument(
            id = "notes",
            slides = listOf(
                SlideSpec(id = "s1", beats = listOf(BeatSpec(notes = "Hello"), BeatSpec())),
                SlideSpec(id = "s2"),
            ),
        ),
        initialLoad = DeckLoadState.Loaded,
    )

    private fun DeckDocumentStore.notes(slide: String, beat: Int) =
        document.slides.first { it.id == slide }.beats[beat].notes

    @Test
    fun aBurstOfTypingIsSavedOnceAfterThePause() = runTest {
        val store = store()
        val saves = mutableListOf<String>()
        val draft = SpeakerNotesDraft("s1", 1, this, debounceMs = 700) { id, beat, text ->
            saves += text
            saveSpeakerNote(store, id, beat, text)
        }
        draft.onEdited("W")
        advanceTimeBy(300)
        draft.onEdited("Wel")
        advanceTimeBy(300)
        draft.onEdited("Welcome")
        advanceTimeBy(699)
        runCurrent()
        assertTrue(saves.isEmpty(), "Nothing is saved while typing continues")
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf("Welcome"), saves)
        assertEquals("Welcome", store.notes("s1", 1))
        assertEquals(listOf("Edit speaker notes"), store.undoHistoryLabels())

        // A second burst is a second undo step; undo takes back only that burst.
        draft.onEdited("Welcome all")
        assertTrue(draft.flush())
        assertEquals(2, store.undoHistoryLabels().size)
        store.undo()
        assertEquals("Welcome", store.notes("s1", 1))
        store.undo()
        assertEquals(null, store.notes("s1", 1))
    }

    @Test
    fun flushSavesAtOnceAndARefusedSaveStaysPending() = runTest {
        val store = store()
        var allow = false
        val draft = SpeakerNotesDraft("s1", 0, this) { id, beat, text -> allow && saveSpeakerNote(store, id, beat, text) }
        draft.onEdited("Hi there")
        assertFalse(draft.flush())
        assertTrue(draft.hasPending)
        allow = true
        assertTrue(draft.flush())
        assertFalse(draft.hasPending)
        assertEquals("Hi there", store.notes("s1", 0))
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(1, store.undoHistoryLabels().size, "The cancelled debounce never saves a second time")
    }

    @Test
    fun typingBackToTheSavedNotesDropsThePendingDraft() = runTest {
        val store = store()
        val saves = mutableListOf<String>()
        val draft = SpeakerNotesDraft("s1", 0, this, debounceMs = 700) { id, beat, text ->
            saves += text
            saveSpeakerNote(store, id, beat, text)
        }
        draft.onTextChanged("Hello X", saved = "Hello")
        advanceTimeBy(300)
        draft.onTextChanged("Hello", saved = "Hello")
        assertFalse(draft.hasPending)
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(draft.flush())
        assertTrue(saves.isEmpty(), "The stale draft is never saved")
        assertEquals("Hello", store.notes("s1", 0))
        assertFalse(store.canUndo)
    }

    @Test
    fun theFieldDoesNotSaveAStaleDraftAfterTypingBackToTheSavedNotes() = runComposeUiTest {
        val store = store()
        setContent {
            CompositionLocalProvider(LocalAuthoringTextInputTracker provides AuthoringTextInputFocusTracker()) {
                CiacolaJewelTheme(isDark = true) {
                    Column(Modifier.size(360.dp, 400.dp)) { StudioSpeakerNotesPanel(store = store, slideId = "s1", beatIndex = 0) }
                }
            }
        }
        waitForIdle()
        val field = onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true)
        field.performClick()
        waitForIdle()
        field.performTextReplacement("Hello X")
        mainClock.advanceTimeBy(200)
        field.performTextReplacement("Hello")
        mainClock.advanceTimeBy(SPEAKER_NOTES_DEBOUNCE_MS * 3)
        waitForIdle()
        assertEquals("Hello", store.notes("s1", 0))
        assertFalse(store.canUndo, "Nothing was saved")
        field.assertTextEquals("Hello")
    }

    @Test
    fun theFieldEditsTheCurrentBeatHoldsShortcutsAndFollowsUndo() = runComposeUiTest {
        val store = store()
        val tracker = AuthoringTextInputFocusTracker()
        var beat by mutableIntStateOf(0)
        setContent {
            CompositionLocalProvider(LocalAuthoringTextInputTracker provides tracker) {
                CiacolaJewelTheme(isDark = true) {
                    Column(Modifier.size(360.dp, 400.dp)) {
                        StudioSpeakerNotesPanel(store = store, slideId = "s1", beatIndex = beat)
                        // Somewhere else to move focus to.
                        Box(Modifier.size(10.dp))
                    }
                }
            }
        }
        waitForIdle()
        val field = onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true)
        field.assertTextEquals("Hello")
        // The panel shows only the notes: no caption naming the beat they belong to.
        onNodeWithText("Shown on", substring = true, useUnmergedTree = true).assertDoesNotExist()

        field.performClick()
        waitForIdle()
        assertTrue(tracker.hasFocusedTextInput, "Typing in the notes holds Studio's single-key shortcuts")
        field.performTextReplacement("Hello and welcome")
        mainClock.advanceTimeBy(SPEAKER_NOTES_DEBOUNCE_MS + 100)
        waitForIdle()
        assertEquals("Hello and welcome", store.notes("s1", 0))
        assertEquals(listOf("Edit speaker notes"), store.undoHistoryLabels())

        // Moving to another beat saves what was typed there at once, to that beat.
        field.performTextInput(" B")
        runOnIdle { beat = 1 }
        waitForIdle()
        assertEquals("Hello and welcome B", store.notes("s1", 0))
        onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true).assertTextEquals("")

        // Undo while the field is not typing shows the document's notes again.
        runOnIdle { beat = 0 }
        waitForIdle()
        runOnIdle { store.undo() }
        waitForIdle()
        onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true).assertTextEquals("Hello and welcome")
    }

    private fun ComposeUiTest.focusedNotesField(store: DeckDocumentStore): SemanticsNodeInteraction {
        setContent {
            CompositionLocalProvider(LocalAuthoringTextInputTracker provides AuthoringTextInputFocusTracker()) {
                CiacolaJewelTheme(isDark = true) {
                    Column(Modifier.size(360.dp, 400.dp)) { StudioSpeakerNotesPanel(store = store, slideId = "s1", beatIndex = 0) }
                }
            }
        }
        waitForIdle()
        return onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true).also {
            it.performClick()
            waitForIdle()
        }
    }

    private fun ComposeUiTest.pauseTyping() {
        mainClock.advanceTimeBy(SPEAKER_NOTES_DEBOUNCE_MS + 100)
        waitForIdle()
    }

    @Test
    fun undoOfSavedNotesShowsInTheFieldThatStillHasFocus() = runComposeUiTest {
        val store = store()
        val field = focusedNotesField(store)
        field.performTextReplacement("Hello and welcome")
        pauseTyping()
        assertEquals("Hello and welcome", store.notes("s1", 0))

        // Undo from the App Bar or the Edit menu leaves the keyboard in the field.
        runOnIdle { store.undo() }
        waitForIdle()
        field.assertTextEquals("Hello")

        // Typing goes on from the notes the deck holds: the undone text does not come back.
        field.performTextInput(" you")
        pauseTyping()
        assertEquals("Hello you", store.notes("s1", 0))
    }

    @Test
    fun savingNotesThatEndInASpaceLeavesTheTypedTextAlone() = runComposeUiTest {
        val store = store()
        val field = focusedNotesField(store)
        field.performTextReplacement("Hello there ")
        pauseTyping()
        assertEquals("Hello there", store.notes("s1", 0))
        field.assertTextEquals("Hello there ")
        field.performTextInput("friends")
        pauseTyping()
        assertEquals("Hello there friends", store.notes("s1", 0))
    }

    private fun workspaceFor(store: DeckDocumentStore): Pair<StudioWorkspaceController, DocumentElementInspectorController> {
        val specimens = AllDocumentDecks.foundation.specimens
        val elementController = DocumentElementInspectorController(store = store, specimens = specimens)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = elementController,
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
        return workspace to elementController
    }

    @Test
    fun leavingTheDeckSavesAPendingNotesDraftBeforeTheDeckIsSaved() = runComposeUiTest {
        val store = store()
        val (workspace, elementController) = workspaceFor(store)
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(
                LocalAuthoringTextInputTracker provides AuthoringTextInputFocusTracker(),
                LocalPendingTextEdits provides workspace.pendingTextEdits,
            ) {
                CiacolaJewelTheme(isDark = true) {
                    Column(Modifier.size(360.dp, 400.dp)) { StudioSpeakerNotesPanel(store = store, slideId = "s1", beatIndex = 1) }
                }
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals(1, workspace.pendingTextEdits.size, "The notes field registers its draft")
        val field = onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true)
        field.performClick()
        mainClock.advanceTimeByFrame()
        field.performTextReplacement("Last words")
        mainClock.advanceTimeByFrame()
        assertEquals(null, store.notes("s1", 1), "The debounce has not run yet")

        // Quitting, closing the window and switching decks all run this before the guarded save.
        runOnIdle { prepareToLeaveDeck(workspace, elementController, presenterController = null) }
        assertEquals("Last words", store.notes("s1", 1))
        assertEquals(listOf("Edit speaker notes"), store.undoHistoryLabels())

        // The cancelled debounce never saves a second time.
        mainClock.advanceTimeBy(SPEAKER_NOTES_DEBOUNCE_MS * 3)
        waitForIdle()
        assertEquals(1, store.undoHistoryLabels().size)
    }

    @Test
    fun appBarUndoWhileTypingNotesDropsTheUnsavedTextAndAddsNoUndoStep() = runComposeUiTest {
        val store = store()
        val (workspace, _) = workspaceFor(store)
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(
                LocalAuthoringTextInputTracker provides AuthoringTextInputFocusTracker(),
                LocalPendingTextEdits provides workspace.pendingTextEdits,
            ) {
                CiacolaJewelTheme(isDark = true) {
                    Column(Modifier.size(360.dp, 400.dp)) { StudioSpeakerNotesPanel(store = store, slideId = "s1", beatIndex = 1) }
                }
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        val field = onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true)
        field.performClick()
        mainClock.advanceTimeByFrame()
        field.performTextReplacement("Not yet saved")
        mainClock.advanceTimeByFrame()

        // The App Bar's Undo: as ⌘Z in the field, the typed text goes and the document is not stepped.
        runOnIdle { workspace.undo() }
        mainClock.advanceTimeBy(SPEAKER_NOTES_DEBOUNCE_MS * 3)
        waitForIdle()
        field.assertTextEquals("")
        assertEquals(null, store.notes("s1", 1))
        assertEquals(emptyList(), store.undoHistoryLabels())
    }

    @Test
    fun whileTheDeckIsLeavingTheNotesAreReadOnlyAndACancelledLeaveMakesThemEditableAgain() = runComposeUiTest {
        val store = store()
        val (workspace, elementController) = workspaceFor(store)
        // The window wires the registry to the same check that blocks the Presenter's notes.
        var leaving by mutableStateOf(false)
        workspace.pendingTextEdits.leavingProvider = { leaving }
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(
                LocalAuthoringTextInputTracker provides AuthoringTextInputFocusTracker(),
                LocalPendingTextEdits provides workspace.pendingTextEdits,
            ) {
                CiacolaJewelTheme(isDark = true) {
                    Column(Modifier.size(360.dp, 400.dp)) { StudioSpeakerNotesPanel(store = store, slideId = "s1", beatIndex = 1) }
                }
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        val field = onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true)
        field.performClick()
        mainClock.advanceTimeByFrame()
        field.performTextReplacement("Last words")
        mainClock.advanceTimeByFrame()

        // A close starts: the drafts are flushed, then the close waits for the save or a prompt.
        runOnIdle {
            prepareToLeaveDeck(workspace, elementController, presenterController = null)
            leaving = true
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals("Last words", store.notes("s1", 1))
        // Typing during the wait is refused, so nothing is lost after the flush.
        runCatching { field.performTextInput(" and more") }
        mainClock.advanceTimeBy(SPEAKER_NOTES_DEBOUNCE_MS * 3)
        waitForIdle()
        field.assertTextEquals("Last words")
        assertEquals("Last words", store.notes("s1", 1))
        assertEquals(1, store.undoHistoryLabels().size)

        // The close is cancelled (for example at the unsaved-changes prompt): the notes take text again.
        leaving = false
        mainClock.advanceTimeByFrame()
        waitForIdle()
        field.performTextReplacement("Second thoughts")
        mainClock.advanceTimeBy(SPEAKER_NOTES_DEBOUNCE_MS * 3)
        waitForIdle()
        assertEquals("Second thoughts", store.notes("s1", 1))
    }

    @Test
    fun movingToAnotherSlideSavesAPendingNotesDraftToItsOwnSlide() = runComposeUiTest {
        val store = store()
        var slide by mutableStateOf("s1")
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(LocalAuthoringTextInputTracker provides AuthoringTextInputFocusTracker()) {
                CiacolaJewelTheme(isDark = true) {
                    Column(Modifier.size(360.dp, 400.dp)) { StudioSpeakerNotesPanel(store = store, slideId = slide, beatIndex = 0) }
                }
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        val field = onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true)
        field.performClick()
        mainClock.advanceTimeByFrame()
        field.performTextReplacement("Hello, slide one")
        mainClock.advanceTimeByFrame()
        assertEquals("Hello", store.notes("s1", 0), "The debounce has not run yet")

        runOnIdle { slide = "s2" }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals("Hello, slide one", store.notes("s1", 0))
        assertEquals(null, store.notes("s2", 0), "Nothing lands on the slide moved to")
        onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true).assertTextEquals("")
    }

    /** Types in the notes of slide `s1` and does not wait for the pause. The panel and the effect are wired as in the app. */
    private fun ComposeUiTest.typeOnSlideOne(store: DeckDocumentStore, workspace: StudioWorkspaceController, slide: () -> String) {
        mainClock.autoAdvance = false
        setContent {
            SaveRefusedNotesEffect(store, workspace.pendingTextEdits, presenter = null)
            CompositionLocalProvider(
                LocalAuthoringTextInputTracker provides AuthoringTextInputFocusTracker(),
                LocalPendingTextEdits provides workspace.pendingTextEdits,
            ) {
                CiacolaJewelTheme(isDark = true) {
                    Column(Modifier.size(360.dp, 400.dp)) { StudioSpeakerNotesPanel(store = store, slideId = slide(), beatIndex = 0) }
                }
            }
        }
        frames()
        val field = onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true)
        field.performClick()
        frames()
        field.performTextReplacement("Hello, slide one")
        frames()
        assertEquals("Hello", store.notes("s1", 0), "The debounce has not run yet")
    }

    private fun ComposeUiTest.frames() {
        repeat(3) { mainClock.advanceTimeByFrame() }
        waitForIdle()
    }

    @Test
    fun movingToAnotherSlideDuringADragSavesTheNotesWhenTheDragEnds() = runComposeUiTest {
        val store = store()
        val (workspace, elementController) = workspaceFor(store)
        var slide by mutableStateOf("s1")
        typeOnSlideOne(store, workspace) { slide }

        // A slider in the inspector is held.
        runOnIdle { assertTrue(elementController.beginGesture("Adjust opacity")) }
        runOnIdle { slide = "s2" }
        frames()
        assertEquals("Hello", store.notes("s1", 0), "The deck refuses the notes during the drag")

        runOnIdle { elementController.commitGesture() }
        frames()
        assertEquals("Hello, slide one", store.notes("s1", 0))
        assertEquals(null, store.notes("s2", 0))
        assertEquals(listOf("Edit speaker notes"), store.undoHistoryLabels())
    }

    @Test
    fun notesTypedBeforeTheDeckBecameReadOnlyComeBackAndAreSavedWhenItCanBeEdited() = runComposeUiTest {
        val store = store()
        val (workspace, _) = workspaceFor(store)
        var slide by mutableStateOf("s1")
        typeOnSlideOne(store, workspace) { slide }

        // As the file sync does when the deck file gets a newer format.
        runOnIdle { store.setSyncState(SyncState.ReadOnly("Newer format")) }
        frames()
        runOnIdle { slide = "s2" }
        frames()
        onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true).assertTextEquals("")
        runOnIdle { slide = "s1" }
        frames()
        onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true).assertTextEquals("Hello, slide one")
        assertEquals("Hello", store.notes("s1", 0), "The deck is still read-only")

        runOnIdle { store.setSyncState(SyncState.Saved) }
        frames()
        assertEquals("Hello, slide one", store.notes("s1", 0))
    }

    @Test
    fun undoInTheNotesAfterADeckSwitchNeverBringsTheOtherDecksNotes() = runComposeUiTest {
        val second = DeckDocumentStore(
            DeckDocument(id = "second", slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(notes = "Second deck"))))),
            initialLoad = DeckLoadState.Loaded,
        )
        var shown by mutableStateOf(store())
        setContent {
            CompositionLocalProvider(LocalAuthoringTextInputTracker provides AuthoringTextInputFocusTracker()) {
                CiacolaJewelTheme(isDark = true) {
                    Column(Modifier.size(360.dp, 400.dp)) { StudioSpeakerNotesPanel(store = shown, slideId = "s1", beatIndex = 0) }
                }
            }
        }
        waitForIdle()
        // Both decks have a slide "s1".
        runOnIdle { shown = second }
        waitForIdle()
        val field = onNodeWithTag(SpeakerNotesPanelTags.FIELD, useUnmergedTree = true)
        field.assertTextEquals("Second deck")
        field.performClick()
        waitForIdle()
        field.performKeyInput { withKeyDown(if (hostOs.isMacOS) Key.MetaLeft else Key.CtrlLeft) { pressKey(Key.Z) } }
        pauseTyping()
        assertEquals("Second deck", second.notes("s1", 0))
        assertFalse(second.canUndo, "nothing was edited in the second deck")
    }

    @Test
    fun otherLineBreaksInTheNotesAreSavedAsLineFeeds() = runComposeUiTest {
        val store = store()
        val field = focusedNotesField(store)
        field.performTextReplacement("one\r\ntwo\rthree")
        pauseTyping()
        assertEquals("one\ntwo\nthree", store.notes("s1", 0))
    }
}
