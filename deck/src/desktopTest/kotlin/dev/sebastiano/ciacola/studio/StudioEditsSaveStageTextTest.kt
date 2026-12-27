package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.saveOpenTextEdits
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Studio edits that write the store directly (slide operations, speaker notes) first save the text
 * being typed on the stage or in the inspector. Neither edit is refused or lost, and each one is its
 * own undo step.
 */
class StudioEditsSaveStageTextTest {
    private val document = DeckDocument(
        format = 1,
        id = "studio-edits-stage-text",
        title = "Studio Edits Stage Text",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 80.0),
                        text = TextPayload(value = RichTextValue.Plain("Hello")),
                    ),
                ),
            ),
            SlideSpec(id = "s2", beats = listOf(BeatSpec())),
        ),
    )

    private fun workspaceTypingOnStage(): StudioWorkspaceController {
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val element = DocumentElementInspectorController(store)
        val workspace = StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store),
            elementController = element,
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store),
        )
        element.selectLocation("s1", 0)
        assertTrue(element.startInlineTextEdit("title"))
        assertTrue(element.previewInlineTextEdits(listOf(TextRangeEdit(start = 5, removedLength = 0, insertedText = " world")), "Hello world"))
        assertTrue(store.hasOpenTransaction, "the stage text edit is open")
        return workspace
    }

    private fun DeckDocumentStore.titleText() =
        document.slides.first { it.id == "s1" }.nodes.single { it.id == "title" }.text?.value?.plainText

    private fun StudioWorkspaceController.assertTextSavedAsItsOwnStep(secondLabel: String) {
        assertNull(elementController.inlineEditingNodeId, "saving the stage text closes the editor")
        assertFalse(store.hasOpenTransaction)
        assertEquals("Hello world", store.titleText(), "the typed text is kept")
        assertEquals(listOf("Edit text", secondLabel), store.undoHistoryLabels(), "two separate undo steps")
    }

    @Test
    fun insertSlideSavesTheStageTextFirst() {
        val workspace = workspaceTypingOnStage()
        val store = workspace.store

        val created = workspace.insertSlideAfter("s1")

        assertNotNull(created, "Insert slide is not refused by the open stage edit")
        assertEquals(3, store.document.slides.size)
        workspace.assertTextSavedAsItsOwnStep("Insert slide")
        store.undo()
        assertEquals(2, store.document.slides.size, "the first undo removes only the new slide")
        assertEquals("Hello world", store.titleText())
        store.undo()
        assertEquals("Hello", store.titleText(), "the second undo reverts the text")
    }

    @Test
    fun everyOtherSlideOperationSavesTheStageTextFirst() {
        val operations: List<Pair<String, StudioWorkspaceController.() -> Boolean>> = listOf(
            "Duplicate slide" to { duplicateSlide("s1") != null },
            "Delete slide" to { deleteSlide("s2") },
            "Move slide down" to { moveSlide(+1, "s1") },
            "Skip slide" to { setSlideSkipped(true, "s2") },
        )
        for ((label, operation) in operations) {
            val workspace = workspaceTypingOnStage()
            assertTrue(workspace.operation(), "$label is not refused by the open stage edit")
            workspace.assertTextSavedAsItsOwnStep(label)
        }
    }

    @Test
    fun leavingTheDeckSavesTheStageTextBeforeAnythingIsCancelled() {
        // Quit, closing the window, switching deck and opening a deck all run prepareToLeaveDeck.
        val workspace = workspaceTypingOnStage()

        prepareToLeaveDeck(workspace, workspace.elementController, presenterController = null)

        assertNull(workspace.elementController.inlineEditingNodeId, "the editor is closed")
        assertFalse(workspace.store.hasOpenTransaction)
        assertEquals("Hello world", workspace.store.titleText(), "the typed text is saved, not cancelled")
        assertEquals(listOf("Edit text"), workspace.store.undoHistoryLabels())
    }

    @Test
    fun theSharedSaveHookKeepsTheTextEvenIfCancelsFollow() {
        // Any leave or Present flow calls saveOpenTextEdits first; later cancels then find nothing open.
        val workspace = workspaceTypingOnStage()

        workspace.elementController.saveOpenTextEdits()
        workspace.cancelAnyActiveGesture()
        workspace.elementController.cancelInlineTextEdit()

        assertEquals("Hello world", workspace.store.titleText())
        assertEquals(listOf("Edit text"), workspace.store.undoHistoryLabels())
    }

    @Test
    fun startingPresentSavesTheStageText() {
        val workspace = workspaceTypingOnStage()

        workspace.switchMode(StudioMode.Present)

        assertNull(workspace.elementController.inlineEditingNodeId)
        assertFalse(workspace.store.hasOpenTransaction)
        assertEquals("Hello world", workspace.store.titleText(), "the typed text is saved before presenting")
        assertEquals(listOf("Edit text"), workspace.store.undoHistoryLabels())
    }

    @Test
    fun savingSpeakerNotesSavesTheStageTextFirst() {
        val workspace = workspaceTypingOnStage()
        val store = workspace.store

        assertTrue(saveSpeakerNote(store, "s1", 0, "Say hello"), "the notes save is not refused by the open stage edit")

        assertEquals("Say hello", store.document.slides.first { it.id == "s1" }.beats[0].notes, "the notes are kept")
        workspace.assertTextSavedAsItsOwnStep("Edit speaker notes")
        store.undo()
        assertNull(store.document.slides.first { it.id == "s1" }.beats[0].notes, "the first undo reverts only the notes")
        assertEquals("Hello world", store.titleText())
        store.undo()
        assertEquals("Hello", store.titleText(), "the second undo reverts the text")
    }

    /** A click in another window does not take the focus from the inspector's Text field, so its edit stays open. */
    private fun workspaceTypingInTheInspector(): StudioWorkspaceController {
        val workspace = workspaceTypingOnStage()
        val element = workspace.elementController
        element.cancelInlineTextEdit()
        element.selectNode("title")
        assertTrue(element.applyWholeTextReplacement("Hello world", live = true, nodeIds = listOf("title")))
        assertTrue(workspace.store.hasOpenTransaction, "the inspector text edit is open")
        return workspace
    }

    @Test
    fun savingSpeakerNotesSavesTheInspectorTextFirst() {
        val workspace = workspaceTypingInTheInspector()
        val store = workspace.store

        assertTrue(saveSpeakerNote(store, "s1", 0, "Say hello"), "the notes save is not refused by the open text edit")

        assertEquals("Say hello", store.document.slides.first { it.id == "s1" }.beats[0].notes, "the notes are kept")
        workspace.assertTextSavedAsItsOwnStep("Edit speaker notes")
        store.undo()
        assertEquals("Hello world", store.titleText(), "the first undo reverts only the notes")
        store.undo()
        assertEquals("Hello", store.titleText(), "the second undo reverts the text")
    }

    @Test
    fun aTimelineEditSavesTheInspectorTextFirst() {
        val workspace = workspaceTypingInTheInspector()
        val timeline = workspace.timelineController

        timeline.updateBeatStagger("s1", 0, ms = 120)

        assertEquals(120, workspace.store.document.slides.first().beats[0].stagger?.ms, "the edit is not refused")
        assertFalse(workspace.store.hasOpenTransaction)
        assertEquals("Hello world", workspace.store.titleText())
        assertEquals("Edit text", workspace.store.undoHistoryLabels().first(), "the text is its own undo step")
        assertEquals(2, workspace.store.undoHistoryLabels().size)
    }
}
