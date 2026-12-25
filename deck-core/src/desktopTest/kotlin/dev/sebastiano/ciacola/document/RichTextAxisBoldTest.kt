package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Bold on text whose role, block or run sets a `wght` font axis: the closest level that sets a weight decides. */
class RichTextAxisBoldTest {

    private val light = TextPayload(value = RichTextValue.Plain("Hello world"), axes = mapOf("wght" to 300.0, "wdth" to 90.0))

    @Test
    fun `bold on a word replaces the block's weight axis on that word only`() {
        val bold = RichTextFormatEdits.applyToRange(light, 6, 11, TextFormat.Bold(true))
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", weight = 700))),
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
        assertEquals(text.copy(weight = 700), bold)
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

    @Test
    fun `a bold word stays bold when the block or the role sets a light weight axis`() {
        val word = TextPayload(value = RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", weight = 700))))
        val cases = listOf(word.copy(axes = mapOf("wght" to 300.0)) to TextRoleBase(), word to TextRoleBase(axisWeight = 300.0))
        for ((text, role) in cases) {
            assertTrue(RichTextFormatEdits.isApplied(text, 6, 11, TextFormatToggle.Bold, role))
            assertFalse(RichTextFormatEdits.isApplied(text, 0, 6, TextFormatToggle.Bold, role), "text without a weight follows the axis")
            assertEquals(FormatState.Mixed, RichTextFormatEdits.stateOf(text, 0, 11, TextFormatToggle.Bold, role))
        }
    }

    @Test
    fun `a bold block stays bold when the role sets a light weight axis`() {
        val role = TextRoleBase(axisWeight = 300.0)
        val text = TextPayload(value = RichTextValue.Plain("Hello world"), weight = 700)
        assertTrue(RichTextFormatEdits.isApplied(text, 0, 11, TextFormatToggle.Bold, role))
        assertEquals(text.copy(weight = null), RichTextFormatEdits.applyToBlock(text, TextFormat.Bold(false), role))
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", weight = 400))),
            RichTextFormatEdits.applyToRange(text, 6, 11, TextFormat.Bold(false), role).value,
        )
    }

    @Test
    fun `a weight axis decides over a weight at the same level`() {
        val block = TextPayload(value = RichTextValue.Plain("Hello"), weight = 700, axes = mapOf("wght" to 300.0))
        assertFalse(RichTextFormatEdits.isApplied(block, 0, 5, TextFormatToggle.Bold))
        val run = TextPayload(value = RichTextValue.Runs(listOf(TextRun(text = "Hello", weight = 700, axes = mapOf("wght" to 300.0)))))
        assertFalse(RichTextFormatEdits.isApplied(run, 0, 5, TextFormatToggle.Bold))
    }

    @Test
    fun `bold off on a word in text with a heavy weight axis gives the word a regular weight`() {
        val heavy = TextPayload(value = RichTextValue.Plain("Hello world"), axes = mapOf("wght" to 800.0))
        val edited = RichTextFormatEdits.applyToRange(heavy, 6, 11, TextFormat.Bold(false))
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", weight = 400))), edited.value)
        assertFalse(RichTextFormatEdits.isApplied(edited, 6, 11, TextFormatToggle.Bold))
        assertTrue(RichTextFormatEdits.isApplied(edited, 0, 6, TextFormatToggle.Bold))
    }
}
