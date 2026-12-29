package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** A mark turned on in a text with no characters yet covers what the author types next. */
class MarkOnEmptyTextTest {

    private val empty = DeckDocument(
        id = "empty",
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = listOf(BeatSpec()),
                nodes = listOf(NodeSpec(id = "t", frame = FrameSpec(0.0, 0.0, 600.0, 80.0), text = TextPayload(value = RichTextValue.Plain("")))),
            ),
        ),
    )

    private fun type(document: DeckDocument, edit: TextRangeEdit): DeckDocument =
        DeckStructureEdits.applyTextRangeEdit(document, slideId = "s", nodeId = "t", beat = 0, edit = edit).first

    /** The start and the end of the only mark on the slide. */
    private fun range(document: DeckDocument): Pair<Int, Int?> =
        document.slides.single().nodes.mapNotNull { it.mark }.single().let { it.start to it.end }

    @Test
    fun `every mark style covers the text typed into an empty text`() {
        for (style in MarkStyles.ALL) {
            val marked = assertNotNull(MarkEdits.setMark(empty, "s", "t", style, start = 0, end = 0, on = true))
            val typed = type(marked, TextRangeEdit(0, 0, "Hel"))
            assertEquals(0 to null, range(typed), style)
            assertEquals(0 to null, range(type(typed, TextRangeEdit(3, 0, "lo"))), "$style, more text")
        }
    }

    @Test
    fun `text typed in front of a marked word stays outside the mark`() {
        val word = type(empty, TextRangeEdit(0, 0, "word"))
        val marked = assertNotNull(MarkEdits.setMark(word, "s", "t", MarkStyles.HIGHLIGHTER, start = 0, end = 4, on = true))
        assertEquals(2 to null, range(type(marked, TextRangeEdit(0, 0, "a "))))
    }
}
