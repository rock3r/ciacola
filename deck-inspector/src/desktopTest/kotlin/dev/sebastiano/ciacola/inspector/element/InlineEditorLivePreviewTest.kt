package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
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
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

/**
 * The stage shows an inline text edit while it is typed: the document holds the typed text in one
 * open gesture, commit turns it into one undo step, and cancel restores the original text.
 */
@OptIn(ExperimentalTestApi::class)
class InlineEditorLivePreviewTest {
    private val runs = listOf(
        TextRun(text = "Bold ", weight = 700),
        TextRun(text = "plain", italic = true, color = "#FF0000"),
    )

    private fun document(value: RichTextValue) = DeckDocument(
        format = 1,
        id = "inline-live-preview",
        title = "Inline Live Preview",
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
                        text = TextPayload(value = value),
                    ),
                    NodeSpec(
                        id = "subtitle",
                        frame = FrameSpec(x = 100.0, y = 300.0, w = 400.0, h = 80.0),
                        text = TextPayload(value = RichTextValue.Plain("Sub")),
                    ),
                ),
            ),
            SlideSpec(id = "s2", beats = listOf(BeatSpec())),
        ),
    )

    private fun editing(value: RichTextValue): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val store = DeckDocumentStore(document(value), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        assertTrue(c.startInlineTextEdit("title"))
        return store to c
    }

    private fun value(store: DeckDocumentStore): RichTextValue? =
        store.document.slides.first { it.id == "s1" }.nodes.single { it.id == "title" }.text?.value

    private fun text(store: DeckDocumentStore): String? = value(store)?.plainText

    @Test
    fun previewUpdatesTheDocumentBeforeCommit() {
        val (store, c) = editing(RichTextValue.Plain("Hello"))
        val edits = listOf(TextRangeEdit(start = 5, removedLength = 0, insertedText = " world"))

        assertTrue(c.previewInlineTextEdits(edits, "Hello world"))

        assertEquals("Hello world", text(store), "the stage reads the typed text before commit")
        assertTrue(c.isLiveTextEditOpen, "the preview is one open gesture")
        assertEquals("title", c.inlineEditingNodeId, "the editor stays open")
        assertTrue(store.hasOpenTransaction, "nothing is committed to the history before commit")
    }

    @Test
    fun cancelRestoresTheOriginalText() {
        val (store, c) = editing(RichTextValue.Plain("Hello"))
        c.previewInlineTextEdits(listOf(TextRangeEdit(start = 0, removedLength = 5, insertedText = "Bye")), "Bye")
        assertEquals("Bye", text(store))

        c.cancelInlineTextEdit()

        assertEquals("Hello", text(store))
        assertFalse(store.hasOpenTransaction)
        assertFalse(store.canUndo, "a cancelled edit leaves no undo step")
    }

    @Test
    fun typingBackToTheOriginalDropsThePreview() {
        val (store, c) = editing(RichTextValue.Plain("Hello"))
        c.previewInlineTextEdits(listOf(TextRangeEdit(start = 5, removedLength = 0, insertedText = "!")), "Hello!")
        c.previewInlineTextEdits(
            listOf(
                TextRangeEdit(start = 5, removedLength = 0, insertedText = "!"),
                TextRangeEdit(start = 5, removedLength = 1, insertedText = ""),
            ),
            "Hello",
        )
        assertEquals("Hello", text(store))
        assertFalse(c.isLiveTextEditOpen)
    }

    @Test
    fun commitAfterPreviewIsOneUndoStep() {
        val (store, c) = editing(RichTextValue.Plain("Hello"))
        val edits = mutableListOf<TextRangeEdit>()
        for ((i, ch) in " world".withIndex()) {
            edits += TextRangeEdit(start = 5 + i, removedLength = 0, insertedText = ch.toString())
            c.previewInlineTextEdits(edits.toList(), "Hello" + " world".take(i + 1))
        }

        assertTrue(c.commitInlineTextEdits(edits, "Hello world"))

        assertEquals("Hello world", text(store))
        assertNull(c.inlineEditingNodeId)
        assertFalse(store.hasOpenTransaction)
        store.undo()
        assertEquals("Hello", text(store), "one undo restores the text from before the edit")
        assertFalse(store.canUndo, "the whole edit was one step")
    }

    @Test
    fun previewAndCommitKeepPerRunStyles() {
        val (store, c) = editing(RichTextValue.Runs(runs))
        // Append to the italic run and change the bold word: each run keeps its own style.
        val edits = listOf(
            TextRangeEdit(start = 10, removedLength = 0, insertedText = " text"),
            TextRangeEdit(start = 0, removedLength = 4, insertedText = "Big"),
        )

        c.previewInlineTextEdits(edits, "Big plain text")
        val previewed = value(store) as RichTextValue.Runs
        assertEquals(listOf("Big ", "plain text"), previewed.runs.map { it.text })
        assertEquals(700, previewed.runs[0].weight)
        assertEquals(true, previewed.runs[1].italic)
        assertEquals("#FF0000", previewed.runs[1].color)

        assertTrue(c.commitInlineTextEdits(edits, "Big plain text"))
        assertEquals(previewed, value(store), "the commit writes what the preview showed")
        store.undo()
        assertEquals(RichTextValue.Runs(runs), value(store))
    }

    @Test
    fun typingInPlaceUpdatesTheStageLiveAndEscKeepsTheText() = runComposeUiTest {
        val (store, c) = editing(RichTextValue.Plain("Hello"))
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.keymapTestRoot().size(1000.dp, 700.dp)) {
                    if (c.inlineEditingNodeId != null) {
                        DocumentStageInPlaceTextEditor(
                            controller = c,
                            editingNodeId = "title",
                            registry = null,
                            fallbackBoundsPx = Rect(40f, 40f, 280f, 104f),
                            start = null,
                            onRestoreStageFocus = null,
                        )
                    }
                }
            }
        }
        waitForIdle()
        val field = onNodeWithTag("ciacola-doc-inline-text-field", useUnmergedTree = true)
        field.requestFocus()
        field.performTextInput(" there")
        waitForIdle()

        assertEquals("Hello there", text(store), "the document shows the typed text before commit")
        assertEquals("title", c.inlineEditingNodeId)

        // Esc leaves editing and keeps the change, as in Keynote. The node stays selected.
        field.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()

        assertNull(c.inlineEditingNodeId, "Esc leaves editing")
        assertEquals("Hello there", text(store), "Esc keeps the typed text")
        assertEquals("title", c.selectedNodeId, "the edited node stays selected")
        assertFalse(store.hasOpenTransaction)
        runOnIdle { store.undo() }
        assertEquals("Hello", text(store), "one undo step undoes the whole session")
        assertFalse(store.canUndo, "the session is one undo step")
    }

    @Test
    fun closingTheInspectorDoesNotCommitTheStagePreview() = runComposeUiTest {
        val (store, c) = editing(RichTextValue.Plain("Hello"))
        var inspectorShown by mutableStateOf(true)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.keymapTestRoot().size(380.dp, 1_400.dp)) {
                    if (inspectorShown) DocumentElementInspectorUi(controller = c, onCopyText = { true })
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-inspector-text-section", useUnmergedTree = true).assertExists()
        runOnIdle {
            c.previewInlineTextEdits(listOf(TextRangeEdit(start = 5, removedLength = 0, insertedText = " there")), "Hello there")
        }
        waitForIdle()
        assertEquals("Hello there", text(store))

        // The Text section's onDispose commits an inspector live edit; it must leave the stage preview open.
        inspectorShown = false
        waitForIdle()
        assertTrue(c.isLiveTextEditOpen, "the stage preview survives the inspector closing")

        runOnIdle { c.cancelInlineTextEdit() }
        waitForIdle()
        assertEquals("Hello", text(store), "Cancel still restores the original text")
        assertFalse(store.hasOpenTransaction)
        assertFalse(store.canUndo, "no undo step is left behind")
    }

    @Test
    fun aSiblingGestureCommitEndsTheStageEditWithItsText() {
        val (store, c) = editing(RichTextValue.Plain("Hello"))
        c.previewInlineTextEdits(listOf(TextRangeEdit(start = 5, removedLength = 0, insertedText = "!")), "Hello!")

        // Studio commits sibling controllers' gestures before a timeline or theme gesture starts.
        c.commitGesture()

        assertNull(c.inlineEditingNodeId, "the editor closes, so Cancel cannot promise a rollback")
        assertEquals("Hello!", text(store))
        store.undo()
        assertEquals("Hello", text(store), "the committed preview is one undo step")
    }

    @Test
    fun changingSlideSavesTheTypedText() {
        val (store, c) = editing(RichTextValue.Plain("Hello"))
        c.previewInlineTextEdits(listOf(TextRangeEdit(start = 5, removedLength = 0, insertedText = " there")), "Hello there")

        c.selectLocation("s2", 0) // A click in the Timeline or the Overview.

        assertNull(c.inlineEditingNodeId, "the editor closes")
        assertEquals("Hello there", text(store), "the typed text is saved, not dropped")
        assertFalse(store.hasOpenTransaction)
        store.undo()
        assertEquals("Hello", text(store), "the saved edit is one undo step")
        assertFalse(store.canUndo)
    }

    @Test
    fun changingBuildStepSavesTheTypedText() {
        val (store, c) = editing(RichTextValue.Plain("Hello"))
        c.previewInlineTextEdits(listOf(TextRangeEdit(start = 0, removedLength = 5, insertedText = "Bye")), "Bye")

        c.selectLocation("s1", 1)

        assertNull(c.inlineEditingNodeId)
        assertEquals("Bye", text(store))
        store.undo()
        assertEquals("Hello", text(store))
    }

    @Test
    fun changingSlideWithUnchangedTextOnlyClosesTheEditor() {
        val (store, c) = editing(RichTextValue.Plain("Hello"))

        c.selectLocation("s2", 0)

        assertNull(c.inlineEditingNodeId)
        assertEquals("Hello", text(store))
        assertFalse(store.canUndo, "nothing to save, so no undo step")
    }

    @Test
    fun selectingAnotherElementSavesTheTypedText() {
        val (store, c) = editing(RichTextValue.Plain("Hello"))
        c.previewInlineTextEdits(listOf(TextRangeEdit(start = 5, removedLength = 0, insertedText = "!")), "Hello!")

        c.selectNode("subtitle")

        assertNull(c.inlineEditingNodeId, "the editor closes")
        assertEquals("subtitle", c.selectedNodeId)
        assertEquals("Hello!", text(store), "the typed text is saved")
        assertFalse(store.hasOpenTransaction)
        store.undo()
        assertEquals("Hello", text(store), "the saved edit is one undo step")
        assertFalse(store.canUndo)
    }

    @Test
    fun clickingEmptyStageSavesTheTypedText() {
        val (store, c) = editing(RichTextValue.Plain("Hello"))
        c.previewInlineTextEdits(listOf(TextRangeEdit(start = 0, removedLength = 5, insertedText = "Bye")), "Bye")

        c.selectNode(null) // What an empty-stage click does.

        assertNull(c.inlineEditingNodeId)
        assertNull(c.selectedNodeId)
        assertEquals("Bye", text(store))
        store.undo()
        assertEquals("Hello", text(store))
        assertFalse(store.canUndo)
    }

    @Test
    fun selectingAnotherElementWithUnchangedTextOnlyClosesTheEditor() {
        val (store, c) = editing(RichTextValue.Plain("Hello"))

        c.selectNodes(setOf("subtitle"))

        assertNull(c.inlineEditingNodeId)
        assertEquals("Hello", text(store))
        assertFalse(store.canUndo)
    }

    @Test
    fun escOutsideTheEditorSavesTheTypedText() {
        val (store, c) = editing(RichTextValue.Plain("Hello"))
        c.previewInlineTextEdits(listOf(TextRangeEdit(start = 5, removedLength = 0, insertedText = "!")), "Hello!")

        assertTrue(c.handleShortcut(Key.Escape))

        assertNull(c.inlineEditingNodeId)
        assertEquals("Hello!", text(store), "only the editor's own Esc or Cancel discards")
    }

    private fun style(store: DeckDocumentStore): String? =
        store.document.slides.first { it.id == "s1" }.nodes.single { it.id == "title" }.text?.style

    @Test
    fun anInspectorEditAfterTypingOnStageSavesTheTextThenApplies() {
        val (store, c) = editing(RichTextValue.Plain("Hello"))
        c.previewInlineTextEdits(listOf(TextRangeEdit(start = 5, removedLength = 0, insertedText = "!")), "Hello!")

        assertTrue(c.setTextProperty("style", JsonPrimitive("title")), "the inspector edit is not rejected")

        assertNull(c.inlineEditingNodeId, "the stage session was saved and closed first")
        assertEquals("Hello!", text(store))
        assertEquals("title", style(store))
        store.undo()
        assertEquals("Hello!", text(store), "the style is its own, later undo step")
        assertEquals(null, style(store))
        store.undo()
        assertEquals("Hello", text(store), "then the stage text")
        assertFalse(store.canUndo)
    }

    @Test
    fun editOnStageAgainForTheSameNodeKeepsTheSession() {
        val (store, c) = editing(RichTextValue.Plain("Hello"))
        val edits = listOf(TextRangeEdit(start = 5, removedLength = 0, insertedText = "!"))
        c.previewInlineTextEdits(edits, "Hello!")

        assertTrue(c.startInlineTextEdit("title"))

        assertEquals("Hello", c.inlineOriginalText, "the original text is not reset to the preview")
        assertTrue(c.commitInlineTextEdits(edits, "Hello!"))
        assertEquals("Hello!", text(store))
        store.undo()
        assertEquals("Hello", text(store))
    }

    @Test
    fun editOnStageForAnotherNodeSavesTheFirstSession() {
        val (store, c) = editing(RichTextValue.Plain("Hello"))
        c.previewInlineTextEdits(listOf(TextRangeEdit(start = 5, removedLength = 0, insertedText = "!")), "Hello!")

        assertTrue(c.startInlineTextEdit("subtitle"))

        assertEquals("subtitle", c.inlineEditingNodeId)
        assertEquals("Sub", c.inlineOriginalText)
        assertEquals("Hello!", text(store), "the first session was saved")
        assertFalse(store.hasOpenTransaction)
    }

    @Test
    fun theInspectorTextFieldShowsTheStageTextAndNeverWritesIt() = runComposeUiTest {
        val (store, c) = editing(RichTextValue.Plain("Hello"))
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.keymapTestRoot().size(380.dp, 1_400.dp)) {
                    DocumentElementInspectorUi(controller = c, onCopyText = { true })
                }
            }
        }
        waitForIdle()
        runOnIdle {
            c.previewInlineTextEdits(listOf(TextRangeEdit(start = 5, removedLength = 0, insertedText = " there")), "Hello there")
        }
        waitForIdle()

        assertEquals(LiveTextOwner.Stage, c.liveTextOwner)
        onNodeWithTag("ciacola-doc-text-value-input", useUnmergedTree = true).assertTextContains("Hello there")
        // What the field's blur would write: refused while the stage owns the session.
        runOnIdle { assertFalse(c.applyWholeTextReplacement("Hello", live = true)) }
        waitForIdle()
        assertEquals("Hello there", text(store), "the stage text is not overwritten")
        assertEquals(LiveTextOwner.Stage, c.liveTextOwner)
    }
}
