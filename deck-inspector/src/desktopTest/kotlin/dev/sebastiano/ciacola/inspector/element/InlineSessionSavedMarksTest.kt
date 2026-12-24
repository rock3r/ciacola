package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.text.TextRange
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextFormatToggle
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.document.TextRoleBase
import dev.sebastiano.ciacola.document.TextRun
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A mark over words that are typed again, with a pause in the typing, is saved as the stage showed it. */
class InlineSessionSavedMarksTest {

    private var now = 0L
    private val session = InPlaceTextSession(clockMs = { now })
    private var text = "Hello world today"

    private val deck = DeckDocument(
        id = "saved-marks",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec()),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(id = "m", mark = MarkPayload(anchor = "t", start = 6, end = 11)),
                    NodeSpec(id = "t", frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 200.0), text = TextPayload(value = RichTextValue.Plain(text))),
                ),
            ),
        ),
    )

    private val controller = DocumentElementInspectorController(DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("s1", 0) }

    private fun node(id: String) = controller.store.document.slides.single().nodes.first { it.id == id }

    /** The characters under the mark. */
    private fun marked(): String = node("m").mark!!.let { node("t").text!!.value.plainText.substring(it.start, it.end!!) }

    private fun input(edit: TextRangeEdit) {
        val before = text
        text = edit.applyTo(before)
        session.recordInput(listOf(edit), before, TextRange(edit.start, edit.oldEnd), text) { TextRoleBase() }
    }

    /** Shows the session on the stage, then saves it, as Esc does. */
    private fun previewThenSave() {
        assertTrue(controller.startInlineTextEdit("t"))
        controller.inlineEditFlush = { session.history(text) }
        assertTrue(controller.previewInlineTextEdits(session.edits.toList(), text, session.formats.toList()))
        assertEquals("there", marked(), "on the stage")
        controller.saveInlineTextEdit()
        assertEquals("Hello there today", node("t").text!!.value.plainText)
        assertEquals("there", marked(), "saved")
    }

    @Test
    fun `a pause while typing over a marked word keeps the whole new word marked`() {
        input(TextRangeEdit(6, 5, "the"))
        now += 5_000
        input(TextRangeEdit(9, 0, "re"))
        previewThenSave()

        controller.performUndo()
        assertEquals("Hello the today", node("t").text!!.value.plainText, "each typing run is still its own undo step")
        assertEquals("the", marked())
        controller.performUndo()
        assertEquals(deck, controller.store.document)
    }

    @Test
    fun `a style set in the middle of the new word keeps the whole word marked`() {
        input(TextRangeEdit(6, 5, "the"))
        session.togglePending(TextFormatToggle.Bold, caret = 9, applied = false)
        input(TextRangeEdit(9, 0, "re"))
        previewThenSave()
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Hello the"), TextRun(text = "re", weight = 700), TextRun(text = " today"))),
            node("t").text!!.value,
        )
    }
}
