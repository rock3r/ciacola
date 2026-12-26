package dev.sebastiano.ciacola.inspector.lint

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
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The lint Fix action first saves an open stage text edit, so neither edit is lost or refused. */
class LintFixSavesStageTextTest {
    private val document = DeckDocument(
        format = 1,
        id = "lint-fix-stage-text",
        title = "Lint Fix Stage Text",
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
                    NodeSpec(
                        id = "box",
                        frame = FrameSpec(x = -200.0, y = 300.0, w = 400.0, h = 80.0),
                        text = TextPayload(value = RichTextValue.Plain("Off stage")),
                    ),
                ),
            ),
        ),
    )

    private fun DeckDocumentStore.node(id: String) = document.slides.single().nodes.single { it.id == id }

    @Test
    fun theLintFixSavesTheStageTextFirstAsItsOwnUndoStep() {
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val element = DocumentElementInspectorController(store)
        val lint = DocumentDeckLintController(store)
        element.selectLocation("s1", 0)
        assertTrue(element.startInlineTextEdit("title"))
        assertTrue(element.previewInlineTextEdits(listOf(TextRangeEdit(start = 5, removedLength = 0, insertedText = " world")), "Hello world"))
        assertTrue(store.hasOpenTransaction, "the stage text edit is open")

        val issue = DocumentLintIssue(
            id = "oob-box",
            code = "STAGE_OUT_OF_BOUNDS",
            severity = LintSeverity.Warning,
            source = DocumentLintSource.Layout,
            slideIndex = 0,
            slideId = "s1",
            nodeId = "box",
            title = "Out of bounds",
            detail = "The box leaves the stage",
        )
        assertTrue(lint.fixIssue(issue), "the fix is not refused by the open stage edit")

        assertNull(element.inlineEditingNodeId, "saving the stage text closes the editor")
        assertFalse(store.hasOpenTransaction)
        assertEquals("Hello world", store.node("title").text?.value?.plainText, "the typed text is kept")
        assertEquals(29.0, store.node("box").frame?.x, "the fix moved the box onto the stage, inside the safe margin")
        assertEquals(2, store.undoHistoryLabels().size, "two separate undo steps")

        store.undo()
        assertEquals(-200.0, store.node("box").frame?.x, "the first undo reverts only the fix")
        assertEquals("Hello world", store.node("title").text?.value?.plainText)
        store.undo()
        assertEquals("Hello", store.node("title").text?.value?.plainText, "the second undo reverts the text")
    }
}
