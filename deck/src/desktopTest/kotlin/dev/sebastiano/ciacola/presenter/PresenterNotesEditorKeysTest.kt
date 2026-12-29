package dev.sebastiano.ciacola.presenter

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckStructureEdits
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.render.DocumentKeyboardCaptureController
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.isStudioTextInputActive
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.rememberMainPresenterWindow
import dev.sebastiano.ciacola.rememberStoryShortcutBindings
import dev.sebastiano.ciacola.review.rememberReviewStageCoordinator
import dev.sebastiano.ciacola.studio.RefusedNotesGuard
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.shortcutTestHost
import dev.sebastiano.ciacola.studio.storyNavigationBindings
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The Story window and the Presenter window with the app's own wiring: keys around the notes editor, and slide titles. */
@OptIn(ExperimentalTestApi::class)
class PresenterNotesEditorKeysTest {

    private class FakeWindow : WindowInfo {
        override var isWindowFocused: Boolean by mutableStateOf(true)
    }

    private val presenterFocus = FakeWindow()
    private lateinit var store: DeckDocumentStore
    private lateinit var animatic: Animatic
    private lateinit var presenter: PresenterWindow
    private lateinit var elementController: DocumentElementInspectorController
    private lateinit var workspace: StudioWorkspaceController
    private var presenterShown by mutableStateOf(true)
    private lateinit var scope: CoroutineScope

    private val controller: PresenterController get() = presenter.controller

    private fun ComposeUiTest.showBothWindows(document: DeckDocument = loadFoundationTestDocument()) {
        store = createLoadedTestDeckStore(document)
        val timelineController = DocumentTimelineController(store = store)
        elementController = DocumentElementInspectorController(store = store)
        val timelineWindow = DocumentTimelineWindow(controller = timelineController, initialDocked = true)
        workspace = StudioWorkspaceController(
            store = store,
            timelineController = timelineController,
            elementController = elementController,
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store),
        )
        val keyboardController = DocumentKeyboardCaptureController()
        val textInputTracker = AuthoringTextInputFocusTracker()
        val storyboard = buildFoundationTestStoryboard(document, store)
        setContent {
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { storyboard })
            val review = rememberReviewStageCoordinator()
            presenter = rememberMainPresenterWindow(
                animatic = animatic,
                store = store,
                activeDeck = DeckEntry(id = "foundation", title = "Foundation"),
                currentPreset = DeckThemePreset.StageDark,
                studioWorkspace = workspace,
                elementController = elementController,
                reviewStageCoordinator = review,
                keyboardController = keyboardController,
                textInputTracker = textInputTracker,
                timelineWindow = timelineWindow,
                presenterWindowProvider = { presenter },
                previewStoryboardProvider = null,
                nextPreviewStoryboardProvider = null,
            )
            val isTextInputActive = { isStudioTextInputActive(textInputTracker, elementController, review, presenter.controller) }
            workspace.isTextInputActiveProvider = isTextInputActive
            val storyKeys = rememberStoryShortcutBindings(workspace, presenter, { animatic }, scope)
            Column {
                Box(
                    Modifier.shortcutTestHost()
                        .then(storyKeys)
                        .storyNavigationBindings(
                            animaticProvider = { animatic },
                            isTextInputActive = isTextInputActive,
                            isStudioOpen = { false },
                            onBeforeNavigate = { presenter.controller.clearCurtain() },
                        ),
                ) {
                    Box(Modifier.size(100.dp, 40.dp).testTag(STORY).focusable())
                }
                Box(Modifier.size(1120.dp, 680.dp).shortcutTestHost()) {
                    if (presenterShown) CompositionLocalProvider(LocalWindowInfo provides presenterFocus) { presenter.Content() }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.press(tag: String, key: Key) {
        onNodeWithTag(tag).performKeyInput { pressKey(key) }
        waitForIdle()
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
    }

    private fun ComposeUiTest.typeADraft() {
        press(DASHBOARD, Key.N)
        assertTrue(controller.isEditingNotes, "precondition: N edits the notes")
        onNodeWithTag(FIELD).performTextReplacement("Draft")
        waitForIdle()
    }

    /** The speaker clicks the slides: the Presenter window loses the keyboard and its editor stays open. */
    private fun ComposeUiTest.clickTheStoryWindow() {
        runOnIdle { presenterFocus.isWindowFocused = false }
        waitForIdle()
        onNodeWithTag(STORY).requestFocus()
        waitForIdle()
        assertTrue(controller.isEditingNotes, "precondition: the editor is still open")
    }

    private fun firstNote(): String? = store.document.slides.first().beats.first().notes

    @Test
    fun `the Story window's keys work while the notes editor is open in the Presenter window`() = runComposeUiTest {
        showBothWindows()
        typeADraft()
        clickTheStoryWindow()

        press(STORY, Key.B)
        assertEquals(StageCurtain.Blackout, controller.curtain, "B blanks the screen")
        press(STORY, Key.B)
        assertEquals(StageCurtain.None, controller.curtain, "B again shows the slide")
        assertEquals(Storyboard.Index(0, 0), animatic.currentIndex)

        press(STORY, Key.PageDown)
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "a clicker's next key steps")
        assertFalse(controller.isEditingNotes, "the step closes the editor")
        assertEquals("Draft", firstNote(), "and saves the draft on the step it was typed for")
    }

    @Test
    fun `the notes editor keeps the keys while the Presenter window has the keyboard`() = runComposeUiTest {
        showBothWindows()
        typeADraft()

        for (key in listOf(Key.B, Key.PageDown)) press(FIELD, key)
        onNodeWithTag(CANCEL).requestFocus()
        waitForIdle()
        press(CANCEL, Key.B)

        assertEquals(StageCurtain.None, controller.curtain)
        assertEquals(Storyboard.Index(0, 0), animatic.currentIndex)
        assertTrue(controller.isEditingNotes)
    }

    @Test
    fun `N does not begin again over an open notes editor`() = runComposeUiTest {
        showBothWindows()
        typeADraft()
        val session = controller.editingSessionId
        clickTheStoryWindow()

        // Back on a button of the Presenter window, before the window is known to have the keyboard again.
        onNodeWithTag(CANCEL).requestFocus()
        waitForIdle()
        press(CANCEL, Key.N)

        assertEquals(session, controller.editingSessionId, "the open editor keeps its draft")
    }

    @Test
    fun `Tab leaves the notes editor for its buttons, and the tab-character key types a tab`() = runComposeUiTest {
        showBothWindows()
        typeADraft()

        val stroke = assertNotNull(StudioKeymap.Default.strokeFor(StudioActions.InsertTabCharacter))
        onNodeWithTag(FIELD).performKeyInput {
            withKeyDown(if (stroke.alt) Key.AltLeft else Key.CtrlLeft) { pressKey(Key.Tab) }
        }
        waitForIdle()
        assertEquals("Draft\t", fieldText())

        press(FIELD, Key.Tab)
        assertEquals("Draft\t", fieldText(), "Tab types nothing")
        onNodeWithTag(CANCEL).assertIsFocused()
        press(CANCEL, Key.Tab)
        onNodeWithTag(SAVE).assertIsFocused()
    }

    @Test
    fun `Esc cancels the notes edit from its buttons too`() = runComposeUiTest {
        showBothWindows()
        val before = firstNote()
        for (button in listOf(CANCEL, SAVE)) {
            typeADraft()
            onNodeWithTag(button).requestFocus()
            waitForIdle()

            press(button, Key.Escape)

            assertFalse(controller.isEditingNotes, "Esc on $button closes the editor")
            assertEquals(before, firstNote(), "and discards the draft")
        }
    }

    /** What a slider in the inspector does while the author holds it. */
    private fun ComposeUiTest.holdASlider() {
        runOnIdle { assertTrue(elementController.beginGesture("Adjust opacity")) }
        waitForIdle()
    }

    private fun ComposeUiTest.releaseTheSlider() {
        runOnIdle { elementController.commitGesture() }
        waitForIdle()
    }

    /** What the file sync does when the deck file gets a newer format, and when it gets the old one back. */
    private fun ComposeUiTest.setReadOnly(readOnly: Boolean) {
        runOnIdle { store.setSyncState(if (readOnly) SyncState.ReadOnly("Newer format") else SyncState.Saved) }
        waitForIdle()
    }

    @Test
    fun `a step during a drag keeps the draft, and the end of the drag saves it`() = runComposeUiTest {
        showBothWindows()
        val before = firstNote()
        val nextBefore = store.document.slides.first().beats[1].notes
        typeADraft()
        clickTheStoryWindow()
        holdASlider()

        press(STORY, Key.PageDown)
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex, "precondition: the stage steps during the drag")
        assertEquals(before, firstNote(), "precondition: the deck refuses the note")
        assertTrue(controller.isEditingNotes, "the editor stays open")
        assertEquals("Draft", fieldText())

        releaseTheSlider()
        assertEquals("Draft", firstNote(), "the draft is saved on the step it was typed for")
        assertEquals(nextBefore, store.document.slides.first().beats[1].notes)
        assertFalse(controller.isEditingNotes, "and the editor closes")
    }

    @Test
    fun `closing the Presenter window during a drag saves the draft when the drag ends`() = runComposeUiTest {
        showBothWindows()
        val before = firstNote()
        typeADraft()
        clickTheStoryWindow()
        holdASlider()

        runOnIdle { presenterShown = false }
        waitForIdle()
        assertEquals(before, firstNote(), "precondition: the deck refuses the note")
        assertFalse(controller.isEditingNotes, "no editor holds the show while the window is closed")

        releaseTheSlider()
        assertEquals("Draft", firstNote())
    }

    @Test
    fun `Save in a deck that became read-only keeps the draft in the editor`() = runComposeUiTest {
        showBothWindows()
        typeADraft()
        setReadOnly(true)

        onNodeWithTag(SAVE).performClick()
        waitForIdle()

        assertTrue(controller.isEditingNotes, "the editor stays open")
        assertEquals("Draft", fieldText())
    }

    @Test
    fun `a draft in a read-only deck outlives the window and is saved when the deck can be edited again`() = runComposeUiTest {
        showBothWindows()
        val before = firstNote()
        typeADraft()
        setReadOnly(true)

        runOnIdle { presenterShown = false }
        waitForIdle()
        runOnIdle { presenterShown = true }
        waitForIdle()
        assertTrue(controller.isEditingNotes, "the window opens with the editor")
        assertEquals("Draft", fieldText())
        assertEquals(before, firstNote(), "precondition: the deck refuses the note")

        setReadOnly(false)
        assertEquals("Draft", firstNote())
        assertFalse(controller.isEditingNotes)
    }

    @Test
    fun `leaving a read-only deck asks about the draft, also when its window is closed`() = runComposeUiTest {
        showBothWindows()
        val copied = mutableListOf<String>()
        val guard = RefusedNotesGuard(workspace, copyText = { copied.add(it) }) { controller }
        var leaves = 0
        typeADraft()
        setReadOnly(true)

        runOnIdle { guard.leaveDeck { leaves++ } }
        assertTrue(guard.isAsking)
        assertEquals(0, leaves)
        runOnIdle { guard.stay() }
        waitForIdle()
        assertTrue(controller.isEditingNotes, "staying keeps the editor")
        assertEquals("Draft", fieldText())

        runOnIdle { presenterShown = false }
        waitForIdle()
        runOnIdle { guard.leaveDeck { leaves++ } }
        assertTrue(guard.isAsking)
        runOnIdle { guard.copyAndLeave() }
        assertEquals(listOf("Draft"), copied)
        assertEquals(1, leaves)
    }

    @Test
    fun `leaving a deck that takes edits saves the draft and does not ask`() = runComposeUiTest {
        showBothWindows()
        val guard = RefusedNotesGuard(workspace, copyText = { error("nothing to copy") }) { controller }
        var leaves = 0
        typeADraft()

        runOnIdle { guard.leaveDeck { leaves++ } }

        assertFalse(guard.isAsking)
        assertEquals(1, leaves)
        assertEquals("Draft", firstNote())
    }

    /** Another program saves the deck file while the author types here, and Studio loads it. */
    private fun ComposeUiTest.changeOutside(change: (DeckDocument) -> DeckDocument) {
        runOnIdle { store.applyExternalChange(change(store.document)) }
        waitForIdle()
    }

    @Test
    fun `a draft stays open when another program changes the deck's id, and Save writes it`() = runComposeUiTest {
        showBothWindows()
        typeADraft()

        changeOutside { it.copy(id = "renamed") }
        assertTrue(controller.isEditingNotes, "the editor stays open")
        assertEquals("Draft", fieldText())

        onNodeWithTag(SAVE).performClick()
        waitForIdle()
        assertEquals("Draft", firstNote())
        assertFalse(controller.isEditingNotes)
    }

    /** The draft has no place in the deck after [change]: it stays in its editor, and leaving asks about it. */
    private fun assertDraftIsKept(change: (DeckDocument) -> DeckDocument) = runComposeUiTest {
        showBothWindows()
        val copied = mutableListOf<String>()
        val guard = RefusedNotesGuard(workspace, copyText = { copied.add(it) }) { controller }
        var leaves = 0
        typeADraft()

        val changed = change(store.document)
        changeOutside { changed }
        assertTrue(controller.isEditingNotes, "the editor stays open")
        assertEquals("Draft", fieldText())
        onNodeWithTag(GONE).assertExists()
        onNodeWithTag(SAVE).assertIsNotEnabled()

        runOnIdle { guard.leaveDeck { leaves++ } }
        assertTrue(guard.isAsking)
        assertEquals(0, leaves)
        runOnIdle { guard.copyAndLeave() }
        assertEquals(listOf("Draft"), copied)
        assertEquals(1, leaves)
        assertEquals(changed, store.document, "the draft is on no other slide")
    }

    @Test
    fun `a draft for a slide that another program deleted is kept`() = assertDraftIsKept { it.copy(slides = it.slides.drop(1)) }

    @Test
    fun `a draft for a slide that another program gave another id is kept`() = assertDraftIsKept { deck ->
        deck.copy(slides = deck.slides.mapIndexed { i, slide -> if (i == 0) slide.copy(id = "renamed") else slide })
    }

    @Test
    fun `a draft for a deleted slide is saved when undo brings the slide back`() = runComposeUiTest {
        showBothWindows()
        typeADraft()
        changeOutside { it.copy(slides = it.slides.drop(1)) }
        assertTrue(controller.isEditingNotes, "the editor stays open")

        runOnIdle { store.undo() }
        waitForIdle()

        assertEquals("Draft", firstNote())
        assertFalse(controller.isEditingNotes)
    }

    @Test
    fun `an unchanged note of a deleted slide closes its editor`() = runComposeUiTest {
        showBothWindows()
        press(DASHBOARD, Key.N)
        assertTrue(controller.isEditingNotes, "precondition: N edits the notes")

        changeOutside { it.copy(slides = it.slides.drop(1)) }

        assertFalse(controller.isEditingNotes)
    }

    @Test
    fun `the curtain button gives the keyboard back to the open notes editor`() = runComposeUiTest {
        showBothWindows()
        typeADraft()
        clickTheStoryWindow()
        press(STORY, Key.B)
        assertEquals(StageCurtain.Blackout, controller.curtain, "precondition: the screen is black")
        runOnIdle { presenterFocus.isWindowFocused = true }
        onNodeWithTag(FIELD).requestFocus()
        waitForIdle()

        onNodeWithTag(CURTAIN).performClick()
        waitForIdle()

        assertEquals(StageCurtain.None, controller.curtain)
        onNodeWithTag(FIELD).assertIsFocused()
        assertEquals("Draft", fieldText())
    }

    @Test
    fun `a slide without a title shows its number, not its id`() = runComposeUiTest {
        val foundation = loadFoundationTestDocument()
        // As Insert Slide does it: the new slide has no title.
        val (document, id) = DeckStructureEdits.insertSlide(foundation, afterSlideId = foundation.slides.first().id)
        assertEquals(id, document.slides[1].id)
        showBothWindows(document)

        assertEquals(2 to "Slide 2", controller.slideJumpEntries()[1], "in Jump to Slide")

        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(0, document.slides.first().beats.lastIndex)) } }
        waitForIdle()
        assertEquals("Next Slide (#2)", controller.nextStepLabel(), "over the next preview")

        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(1, 0)) } }
        waitForIdle()
        assertEquals("Slide 2", controller.currentSlideTitle(), "in the top bar")
    }

    private fun ComposeUiTest.fieldText(): String =
        onNodeWithTag(FIELD).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private companion object {
        const val STORY = "story"
        const val DASHBOARD = "ciacola-presenter-dashboard"
        const val FIELD = "ciacola-presenter-notes-input"
        const val CANCEL = "ciacola-presenter-notes-cancel"
        const val CURTAIN = "ciacola-presenter-curtain-pill"
        const val GONE = "ciacola-presenter-notes-gone"
        const val SAVE = "ciacola-presenter-notes-save"
    }
}
