package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Bold on text whose weight a `wght` font axis decides, which wins over `weight` when text is drawn. */
class RichTextAxisBoldTest {

    private val light = TextPayload(value = RichTextValue.Plain("Hello world"), axes = mapOf("wght" to 300.0, "wdth" to 90.0))

    @Test
    fun `bold on a word replaces the block's weight axis on that word only`() {
        val bold = RichTextFormatEdits.applyToRange(light, 6, 11, TextFormat.Bold(true))
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", weight = 700, axes = mapOf("wght" to 700.0)))),
            bold.value,
        )
        assertEquals(light.axes, bold.axes)
        assertTrue(RichTextFormatEdits.isApplied(bold, 6, 11, TextFormatToggle.Bold))
        assertEquals(light, RichTextFormatEdits.applyToRange(bold, 6, 11, TextFormat.Bold(false)), "bold off takes it back")
    }

    @Test
    fun `bold on the whole block lets the weight decide and keeps the other axes`() {
        val bold = RichTextFormatEdits.applyToBlock(light, TextFormat.Bold(true))
        assertEquals(light.copy(weight = 700, axes = mapOf("wdth" to 90.0)), bold)
        assertTrue(RichTextFormatEdits.isApplied(bold, 0, 11, TextFormatToggle.Bold))
    }

    @Test
    fun `text with a heavy weight axis counts as bold and bold off makes it regular`() {
        val heavy = TextPayload(value = RichTextValue.Plain("Hello"), axes = mapOf("wght" to 800.0))
        assertTrue(RichTextFormatEdits.isApplied(heavy, 0, 5, TextFormatToggle.Bold))
        assertEquals(TextPayload(value = RichTextValue.Plain("Hello")), RichTextFormatEdits.applyToBlock(heavy, TextFormat.Bold(false)))
    }

    @Test
    fun `bold replaces a weight axis that the theme role sets`() {
        val role = TextRoleBase(weight = 400, axisWeight = 350.0)
        val text = TextPayload(value = RichTextValue.Plain("Hello"), style = "title")
        assertFalse(RichTextFormatEdits.isApplied(text, 0, 5, TextFormatToggle.Bold, role))
        val bold = RichTextFormatEdits.applyToBlock(text, TextFormat.Bold(true), role)
        assertEquals(text.copy(weight = 700, axes = mapOf("wght" to 700.0)), bold)
        assertTrue(RichTextFormatEdits.isApplied(bold, 0, 5, TextFormatToggle.Bold, role))
        assertEquals(text, RichTextFormatEdits.applyToBlock(bold, TextFormat.Bold(false), role))
    }

    @Test
    fun `whole-block bold on a build step removes the inherited weight axis there only`() {
        val doc = DeckDocument(
            id = "axis-bold",
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(NodeSpec(id = "t", text = light)))),
        )
        val node = RichTextFormatEdits.formatBlockAt(doc, "s1", "t", beat = 1, format = TextFormat.Bold(true)).slides.single().nodes.single()
        assertEquals(light, JsonMergePatch.resolveNodeAtBeat(node, 0).text)
        assertEquals(light.copy(weight = 700, axes = mapOf("wdth" to 90.0)), JsonMergePatch.resolveNodeAtBeat(node, 1).text)
    }
}
