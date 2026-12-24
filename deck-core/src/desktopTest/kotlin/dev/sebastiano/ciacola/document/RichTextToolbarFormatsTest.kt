package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The format core behind the floating text toolbar (#162, phase 3): the mixed state of a range,
 * the values a range shows, the text style, and whole-block formats on every build step.
 */
class RichTextToolbarFormatsTest {

    private val partlyBold = TextPayload(
        value = RichTextValue.Runs(listOf(TextRun(text = "Hello", weight = 700), TextRun(text = " world", color = "accent"))),
    )

    @Test
    fun `a range shows on off or mixed for each format`() {
        assertEquals(FormatState.On, RichTextFormatEdits.stateOf(partlyBold, 0, 5, TextFormatToggle.Bold))
        assertEquals(FormatState.Off, RichTextFormatEdits.stateOf(partlyBold, 6, 11, TextFormatToggle.Bold))
        assertEquals(FormatState.Mixed, RichTextFormatEdits.stateOf(partlyBold, 2, 8, TextFormatToggle.Bold))
        assertEquals(FormatState.Off, RichTextFormatEdits.stateOf(partlyBold, 0, 11, TextFormatToggle.Italic))
        // A bold role makes every character bold.
        assertEquals(FormatState.On, RichTextFormatEdits.stateOf(TextPayload(value = RichTextValue.Plain("Title")), 0, 5, TextFormatToggle.Bold, TextRoleBase(weight = 700)))
    }

    @Test
    fun `values over a range list each distinct value and an empty range reads the whole text`() {
        val colors = { start: Int, end: Int -> RichTextFormatEdits.valuesOver(partlyBold, start, end) { it.color ?: partlyBold.color } }
        assertEquals(listOf<String?>(null), colors(0, 5))
        assertEquals(listOf<String?>("accent"), colors(6, 11))
        assertEquals(listOf(null, "accent"), colors(3, 9), "a mixed range lists both")
        assertEquals(listOf(null, "accent"), colors(4, 4), "a caret reads the whole text")
        val blockSized = partlyBold.copy(size = 48.0)
        assertEquals(listOf(48.0), RichTextFormatEdits.valuesOver(blockSized, 0, 11) { it.size ?: blockSized.size })
    }

    @Test
    fun `an emptied text shows the style that the next typed text gets`() {
        fun edited(payload: TextPayload, edit: TextRangeEdit) = payload.copy(value = RichTextValueEdits.applyRangeEdit(payload.value, edit))
        val text = TextPayload(value = RichTextValue.Runs(listOf(TextRun(text = "Hello", weight = 700, color = "accent"), TextRun(text = " world"))))
        val emptied = edited(text, TextRangeEdit(0, 11, ""))
        val retyped = edited(emptied, TextRangeEdit(0, 0, "New"))
        for ((payload, length) in listOf(emptied to 0, retyped to 3)) {
            assertTrue(RichTextFormatEdits.isApplied(payload, 0, 0, TextFormatToggle.Bold), "length $length")
            assertEquals(listOf<String?>("accent"), RichTextFormatEdits.valuesOver(payload, 0, length) { it.color ?: payload.color })
        }
        assertEquals(TextFormat.Bold(false), RichTextFormatEdits.toggled(emptied, 0, 0, TextFormatToggle.Bold), "the first toggle turns it off")
    }

    @Test
    fun `a text style always changes the whole block and keeps the runs`() {
        val styled = RichTextFormatEdits.applyToRange(partlyBold, 2, 4, TextFormat.Style("title"))
        assertEquals("title", styled.style)
        assertEquals(partlyBold.value, styled.value, "the runs stay as they are")
        assertEquals(null, RichTextFormatEdits.applyToBlock(styled, TextFormat.Style(null)).style)
    }

    @Test
    fun `a text style edit is written to the deck file on its build step`() {
        val doc = deck(TextPayload(value = RichTextValue.Plain("Hello world")), beats = 2)
        val edited = RichTextFormatEdits.formatTextNode(doc, "s1", "t", beat = 1, start = 0, end = 11, format = TextFormat.Style("caption"))
        val node = edited.slides.single().nodes.single()
        assertEquals(null, node.text!!.style, "the base keeps its style")
        assertEquals("caption", JsonMergePatch.resolveNodeAtBeat(node, 1).text!!.style)
        val printed = CanonicalJson.print(edited)
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed), printed)
        assertEquals(edited, decoded.document)
    }

    @Test
    fun `a block format on all builds formats each build step's own whole text`() {
        val base = deck(TextPayload(value = RichTextValue.Plain("Hello world")), beats = 3)
        // Build step 2 has text of its own: a block format still reaches it.
        val doc = DeckStructureEdits.applyWholeTextReplacement(base, "s1", "t", beat = 2, newText = "Goodbye").first
        val edited = RichTextFormatEdits.formatBlockOnAllBeats(doc, "s1", "t", TextFormat.Color("accent")) { TextRoleBase() }
        val node = edited.slides.single().nodes.single()
        for (beat in 0..2) assertEquals("accent", JsonMergePatch.resolveNodeAtBeat(node, beat).text!!.color, "build step $beat")
        assertEquals("Goodbye", JsonMergePatch.resolveNodeAtBeat(node, 2).text!!.value.plainText)

        val bold = RichTextFormatEdits.formatBlockOnAllBeats(doc, "s1", "t", TextFormat.Underline(true)) { TextRoleBase() }
        val boldNode = bold.slides.single().nodes.single()
        for (beat in 0..2) {
            val payload = JsonMergePatch.resolveNodeAtBeat(boldNode, beat).text!!
            assertTrue(RichTextFormatEdits.isApplied(payload, 0, payload.value.plainText.length, TextFormatToggle.Underline), "build step $beat")
        }
    }

    @Test
    fun `a whole-block format on one build step also formats empty text and is unchanged on other text`() {
        val formats = listOf(TextFormat.Font("JetBrains Mono"), TextFormat.Size(64.0), TextFormat.Color("accent"), TextFormat.Bold(true), TextFormat.Italic(true))
        val empty = deck(TextPayload(value = RichTextValue.Plain("")), beats = 1)
        val formatted = formats.fold(empty) { doc, format -> RichTextFormatEdits.formatBlockAt(doc, "s1", "t", beat = 0, format = format) }
        val text = formatted.slides.single().nodes.single().text!!
        assertEquals(TextPayload(value = RichTextValue.Plain(""), weight = 700, italic = true, color = "accent", size = 64.0, font = "JetBrains Mono"), text)

        // On text, it is the same as formatting the range over the whole text.
        val partly = deck(partlyBold, beats = 2)
        val length = partlyBold.value.plainText.length
        for (beat in 0..1) {
            for (format in formats) {
                assertEquals(
                    RichTextFormatEdits.formatTextNode(partly, "s1", "t", beat, 0, length, format),
                    RichTextFormatEdits.formatBlockAt(partly, "s1", "t", beat, format),
                    "$format on build step $beat",
                )
            }
        }
    }

    private fun deck(text: TextPayload, beats: Int) = DeckDocument(
        id = "toolbar-formats",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = List(beats) { BeatSpec() },
                nodes = listOf(NodeSpec(id = "t", frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 200.0), text = text)),
            ),
        ),
    )
}
