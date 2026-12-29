package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.text.TextRange
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.document.TextRoleBase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Highlight turned on in an empty text box, before the first letter, covers the words typed after it. */
class InlineSessionMarkOnEmptyTextTest {

    private val session = InPlaceTextSession(clockMs = { 0L })

    private val deck = DeckDocument(
        id = "mark-on-empty",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec()),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(id = "t", frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 200.0), text = TextPayload(value = RichTextValue.Plain(""))),
                ),
            ),
        ),
    )

    private val controller = DocumentElementInspectorController(DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("s1", 0) }

    private fun marks(): List<MarkPayload> = controller.store.document.slides.single().nodes.mapNotNull { it.mark }

    /** The characters under the only mark. */
    private fun marked(): String {
        val text = controller.store.document.slides.single().nodes.first { it.id == "t" }.text!!.value.plainText
        return marks().single().let { text.substring(it.start.coerceAtMost(text.length), it.end ?: text.length) }
    }

    @Test
    fun `the words typed after the highlight is turned on are highlighted`() {
        assertTrue(controller.startInlineTextEdit("t"))
        session.mark("", TextRange.Zero, 0, 0, MarkStyles.HIGHLIGHTER, on = true, TextRoleBase())
        session.recordInput(listOf(TextRangeEdit(0, 0, "Hello")), "", TextRange.Zero, "Hello") { TextRoleBase() }
        controller.inlineEditFlush = { session.history("Hello") }

        assertTrue(controller.previewInlineTextEdits(session.edits.toList(), "Hello", session.formats.toList()))
        assertEquals("Hello", marked(), "on the stage")

        controller.saveInlineTextEdit()
        assertEquals("Hello", marked(), "saved")
    }
}
