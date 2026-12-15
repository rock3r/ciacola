package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Format edits on text payloads (#162): ranges across runs, whole blocks, toggles and the deck file. */
class RichTextFormatEditsTest {

    private val twoRuns = TextPayload(
        value = RichTextValue.Runs(listOf(TextRun(text = "Hello ", italic = true), TextRun(text = "world", color = "accent"))),
    )

    @Test
    fun `bold on a range that spans two runs splits both and keeps their own styles`() {
        val bolded = RichTextFormatEdits.applyToRange(twoRuns, 3, 8, TextFormat.Bold(true))
        assertEquals(
            RichTextValue.Runs(
                listOf(
                    TextRun(text = "Hel", italic = true),
                    TextRun(text = "lo ", italic = true, weight = 700),
                    TextRun(text = "wo", color = "accent", weight = 700),
                    TextRun(text = "rld", color = "accent"),
                ),
            ),
            bolded.value,
        )
        assertEquals("Hello world", bolded.value.plainText)
    }

    @Test
    fun `removing bold from the same range gives back the original runs`() {
        val bolded = RichTextFormatEdits.applyToRange(twoRuns, 3, 8, TextFormat.Bold(true))
        assertTrue(RichTextFormatEdits.isApplied(bolded, 3, 8, TextFormatToggle.Bold))
        val toggled = RichTextFormatEdits.toggled(bolded, 3, 8, TextFormatToggle.Bold)
        assertEquals(TextFormat.Bold(false), toggled)
        assertEquals(twoRuns, RichTextFormatEdits.applyToRange(bolded, 3, 8, toggled))
    }

    @Test
    fun `a toggle over mixed text turns the format on for all of it`() {
        val partlyBold = RichTextFormatEdits.applyToRange(twoRuns, 0, 3, TextFormat.Bold(true))
        assertFalse(RichTextFormatEdits.isApplied(partlyBold, 0, 8, TextFormatToggle.Bold))
        assertEquals(TextFormat.Bold(true), RichTextFormatEdits.toggled(partlyBold, 0, 8, TextFormatToggle.Bold))
        val all = RichTextFormatEdits.applyToRange(partlyBold, 0, 8, TextFormat.Bold(true))
        val runs = assertIs<RichTextValue.Runs>(all.value).runs
        assertEquals(listOf("Hello ", "wo", "rld"), runs.map { it.text }, "equal neighbours merge")
        assertEquals(listOf(700, 700, null), runs.map { it.weight })
    }

    @Test
    fun `italic underline and strike set and clear on a plain range`() {
        val plain = TextPayload(value = RichTextValue.Plain("one two three"))
        val italic = RichTextFormatEdits.applyToRange(plain, 4, 7, TextFormat.Italic(true))
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "one "), TextRun(text = "two", italic = true), TextRun(text = " three"))),
            italic.value,
        )
        val underlined = RichTextFormatEdits.applyToRange(italic, 0, 7, TextFormat.Underline(true))
        assertEquals(
            RichTextValue.Runs(
                listOf(TextRun(text = "one ", underline = true), TextRun(text = "two", italic = true, underline = true), TextRun(text = " three")),
            ),
            underlined.value,
        )
        val struck = RichTextFormatEdits.applyToRange(underlined, 8, 13, TextFormat.Strike(true))
        assertTrue(RichTextFormatEdits.isApplied(struck, 8, 13, TextFormatToggle.Strike))
        assertFalse(RichTextFormatEdits.isApplied(struck, 7, 13, TextFormatToggle.Strike))

        // Clearing every format turns the text back into plain text.
        val cleared = listOf<Triple<Int, Int, TextFormat>>(
            Triple(4, 7, TextFormat.Italic(false)),
            Triple(0, 7, TextFormat.Underline(false)),
            Triple(8, 13, TextFormat.Strike(false)),
        ).fold(struck) { p, (s, e, f) -> RichTextFormatEdits.applyToRange(p, s, e, f) }
        assertEquals(plain, cleared)
    }

    @Test
    fun `a range that covers the whole text formats the block`() {
        val bold = RichTextFormatEdits.applyToRange(twoRuns, 0, 11, TextFormat.Bold(true))
        assertEquals(700, bold.weight)
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Hello ", italic = true), TextRun(text = "world", color = "accent"))),
            bold.value,
            "the runs keep their other attributes and inherit the block's weight",
        )
        val colored = RichTextFormatEdits.applyToBlock(bold, TextFormat.Color("ink"))
        assertEquals("ink", colored.color)
        assertEquals(listOf(null, null), assertIs<RichTextValue.Runs>(colored.value).runs.map { it.color })
    }

    @Test
    fun `whole-block bold removes the run weights and whole-block underline sets every run`() {
        val partlyBold = RichTextFormatEdits.applyToRange(TextPayload(value = RichTextValue.Plain("ab cd")), 0, 2, TextFormat.Bold(true))
        val block = RichTextFormatEdits.applyToBlock(partlyBold, TextFormat.Bold(true))
        assertEquals(TextPayload(value = RichTextValue.Plain("ab cd"), weight = 700), block)

        val underlined = RichTextFormatEdits.applyToBlock(block, TextFormat.Underline(true))
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "ab cd", underline = true))), underlined.value)
        assertEquals(block, RichTextFormatEdits.applyToBlock(underlined, TextFormat.Underline(false)))
    }

    @Test
    fun `bold and italic follow the weight and slant the theme role gives the block`() {
        val title = TextPayload(value = RichTextValue.Plain("Big title"), style = "title")
        val role = TextRoleBase(weight = 800, italic = false)
        assertTrue(RichTextFormatEdits.isApplied(title, 0, 3, TextFormatToggle.Bold, role))
        val unbolded = RichTextFormatEdits.applyToRange(title, 0, 3, TextFormat.Bold(false), role)
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Big", weight = 400), TextRun(text = " title"))), unbolded.value)
        assertEquals(title, RichTextFormatEdits.applyToRange(unbolded, 0, 3, TextFormat.Bold(true), role))

        // On the whole block, bold off writes a regular weight, and bold on again removes it.
        val regular = RichTextFormatEdits.applyToBlock(title, TextFormat.Bold(false), role)
        assertEquals(400, regular.weight)
        assertEquals(title, RichTextFormatEdits.applyToBlock(regular, TextFormat.Bold(true), role))
    }

    @Test
    fun `colour size and font apply to a range and drop values equal to the block`() {
        val payload = TextPayload(value = RichTextValue.Plain("red text"), color = "ink", size = 40.0)
        val red = RichTextFormatEdits.applyToRange(payload, 0, 3, TextFormat.Color("#FF0000"))
        val sized = RichTextFormatEdits.applyToRange(red, 0, 3, TextFormat.Size(60.0))
        val font = RichTextFormatEdits.applyToRange(sized, 4, 8, TextFormat.Font("Inter"))
        assertEquals(
            RichTextValue.Runs(
                listOf(TextRun(text = "red", color = "#FF0000", size = 60.0), TextRun(text = " "), TextRun(text = "text", font = "Inter")),
            ),
            font.value,
        )
        // Setting the block's own colour on the range is the same as inheriting it.
        val back = RichTextFormatEdits.applyToRange(font, 0, 3, TextFormat.Color("ink"))
        assertEquals(listOf(null, null, null), assertIs<RichTextValue.Runs>(back.value).runs.map { it.color })
    }

    @Test
    fun `an empty range changes nothing and asks about the character before the caret`() {
        val bolded = RichTextFormatEdits.applyToRange(twoRuns, 0, 5, TextFormat.Bold(true))
        assertSame(bolded, RichTextFormatEdits.applyToRange(bolded, 3, 3, TextFormat.Bold(false)))
        assertTrue(RichTextFormatEdits.isApplied(bolded, 5, 5, TextFormatToggle.Bold), "typing after a bold character continues bold")
        assertFalse(RichTextFormatEdits.isApplied(bolded, 6, 6, TextFormatToggle.Bold))
        assertTrue(RichTextFormatEdits.isApplied(bolded, 0, 0, TextFormatToggle.Bold), "at the start, the first character decides")
    }

    @Test
    fun `a format edit on a later build step goes into that step's change and keeps the text`() {
        val doc = deck(TextPayload(value = RichTextValue.Plain("Hello world")), beats = 2)
        val edited = RichTextFormatEdits.formatTextNode(doc, "s1", "t", beat = 1, start = 0, end = 5, format = TextFormat.Bold(true))
        val node = edited.slides.single().nodes.single()
        assertEquals(RichTextValue.Plain("Hello world"), node.text!!.value, "the base node is unchanged")
        val atStep1 = JsonMergePatch.resolveNodeAtBeat(node, 1).text!!
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Hello", weight = 700), TextRun(text = " world"))), atStep1.value)
        assertEquals("Hello world", atStep1.value.plainText)
        assertSame(doc, RichTextFormatEdits.formatTextNode(doc, "s1", "t", beat = 0, start = 2, end = 2, format = TextFormat.Bold(true)))
    }

    @Test
    fun `formatted text survives a save and load of the deck file`() {
        val doc = deck(TextPayload(value = RichTextValue.Plain("Hello world")), beats = 1)
        val edited = listOf<Triple<Int, Int, TextFormat>>(
            Triple(0, 5, TextFormat.Bold(true)),
            Triple(6, 11, TextFormat.Italic(true)),
            Triple(3, 8, TextFormat.Underline(true)),
            Triple(0, 11, TextFormat.Color("accent")),
        ).fold(doc) { d, (s, e, f) -> RichTextFormatEdits.formatTextNode(d, "s1", "t", 0, s, e, f) }
        val printed = CanonicalJson.print(edited)
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed), printed)
        assertEquals(edited, decoded.document)
        assertEquals(printed, CanonicalJson.print(decoded.document))
        val text = decoded.document.slides.single().nodes.single().text!!
        assertEquals("accent", text.color)
        assertEquals("Hello world", text.value.plainText)
        assertTrue("\"weight\": 700" in printed || "\"weight\":700" in printed, printed)
    }

    /** Plain "Hello world" on the base; build step 1 colours "Hello" red for itself. */
    private fun redFirstWordOnBuildOne(): DeckDocument {
        val doc = deck(TextPayload(value = RichTextValue.Plain("Hello world")), beats = 2)
        return RichTextFormatEdits.formatTextNode(doc, "s1", "t", beat = 1, start = 0, end = 5, format = TextFormat.Color(RED))
    }

    private fun DeckDocument.valueAt(beat: Int): RichTextValue =
        JsonMergePatch.resolveNodeAtBeat(slides.single().nodes.single(), beat).text!!.value

    private fun assertAllBuildsFormatKeepsTheRedOnItsOwnStep(format: TextFormat, formatted: TextRun) {
        val doc = redFirstWordOnBuildOne()
        val edited = RichTextFormatEdits.formatTextNodeOnAllBeats(doc, "s1", "t", "Hello world", start = 6, end = 11, format = format) { TextRoleBase() }
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Hello "), formatted)),
            edited.valueAt(0),
            "the first build step gets the format and no red",
        )
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Hello", color = RED), TextRun(text = " "), formatted)),
            edited.valueAt(1),
            "build step 1 gets the format and keeps its own red",
        )
    }

    @Test
    fun `bold with all builds keeps another step's own colour on that step`() =
        assertAllBuildsFormatKeepsTheRedOnItsOwnStep(TextFormat.Bold(true), TextRun(text = "world", weight = 700))

    @Test
    fun `italic with all builds keeps another step's own colour on that step`() =
        assertAllBuildsFormatKeepsTheRedOnItsOwnStep(TextFormat.Italic(true), TextRun(text = "world", italic = true))

    @Test
    fun `underline with all builds keeps another step's own colour on that step`() =
        assertAllBuildsFormatKeepsTheRedOnItsOwnStep(TextFormat.Underline(true), TextRun(text = "world", underline = true))

    @Test
    fun `bold with this build changes only that step`() {
        val doc = redFirstWordOnBuildOne()
        val edited = RichTextFormatEdits.formatTextNode(doc, "s1", "t", beat = 1, start = 6, end = 11, format = TextFormat.Bold(true))
        assertEquals(RichTextValue.Plain("Hello world"), edited.valueAt(0), "the first build step is untouched")
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Hello", color = RED), TextRun(text = " "), TextRun(text = "world", weight = 700))),
            edited.valueAt(1),
        )
    }

    @Test
    fun `a format with all builds skips a step whose text differs`() {
        val doc = deck(TextPayload(value = RichTextValue.Plain("Hello world")), beats = 2)
        val other = DeckStructureEdits.applyWholeTextReplacement(doc, "s1", "t", beat = 1, newText = "Goodbye world").first
        val edited = RichTextFormatEdits.formatTextNodeOnAllBeats(other, "s1", "t", "Hello world", start = 0, end = 5, format = TextFormat.Bold(true)) { TextRoleBase() }
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Hello", weight = 700), TextRun(text = " world"))), edited.valueAt(0))
        assertEquals(RichTextValue.Plain("Goodbye world"), edited.valueAt(1), "other characters there, so no format")
    }

    /** A bold, italic "title" role and a regular "body" role, as a theme would resolve them. */
    private val roles: (TextPayload) -> TextRoleBase = {
        if (it.style == "title") TextRoleBase(weight = 700, italic = true) else TextRoleBase()
    }

    /**
     * Step 0 is a "title" with [titleValue]; build step 1 switches to "body" with [bodyValue].
     * Both hold the text "Hello world".
     */
    private fun titleThenBody(titleValue: RichTextValue, bodyValue: RichTextValue): DeckDocument {
        val doc = deck(TextPayload(value = titleValue, style = "title"), beats = 2)
        val patch = JsonObject(mapOf("text" to JsonObject(mapOf("style" to JsonPrimitive("body"), "value" to RichTextValueEdits.encodeJson(bodyValue)))))
        val slide = doc.slides.single()
        return doc.copy(slides = listOf(slide.copy(nodes = listOf(JsonMergePatch.applyEditAtBeat(slide.nodes.single(), 1, patch)))))
    }

    private fun DeckDocument.formatWorldOnAllBeats(format: TextFormat): DeckDocument =
        RichTextFormatEdits.formatTextNodeOnAllBeats(this, "s1", "t", "Hello world", start = 6, end = 11, format = format, roleAt = roles)

    @Test
    fun `bold off with all builds compares each step against its own role`() {
        val doc = titleThenBody(RichTextValue.Plain("Hello world"), RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", weight = 700))))
        val edited = doc.formatWorldOnAllBeats(TextFormat.Bold(false))
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", weight = 400))),
            edited.valueAt(0),
            "the bold title word turns regular",
        )
        assertEquals(RichTextValue.Plain("Hello world"), edited.valueAt(1), "the body word inherits the regular body weight again")
    }

    @Test
    fun `bold on with all builds compares each step against its own role`() {
        val doc = titleThenBody(RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", weight = 400))), RichTextValue.Plain("Hello world"))
        val edited = doc.formatWorldOnAllBeats(TextFormat.Bold(true))
        assertEquals(RichTextValue.Plain("Hello world"), edited.valueAt(0), "the title word inherits the bold title weight again")
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", weight = 700))), edited.valueAt(1))
    }

    @Test
    fun `italic off with all builds compares each step against its own role`() {
        val doc = titleThenBody(RichTextValue.Plain("Hello world"), RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", italic = true))))
        val edited = doc.formatWorldOnAllBeats(TextFormat.Italic(false))
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", italic = false))), edited.valueAt(0))
        assertEquals(RichTextValue.Plain("Hello world"), edited.valueAt(1))
    }

    @Test
    fun `italic on with all builds compares each step against its own role`() {
        val doc = titleThenBody(RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", italic = false))), RichTextValue.Plain("Hello world"))
        val edited = doc.formatWorldOnAllBeats(TextFormat.Italic(true))
        assertEquals(RichTextValue.Plain("Hello world"), edited.valueAt(0))
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", italic = true))), edited.valueAt(1))
    }

    @Test
    fun `when every step shares one role a per-step role changes nothing`() {
        val doc = redFirstWordOnBuildOne()
        for (format in listOf(TextFormat.Bold(true), TextFormat.Italic(true), TextFormat.Bold(false))) {
            val shared = RichTextFormatEdits.formatTextNodeOnAllBeats(doc, "s1", "t", "Hello world", 6, 11, format) { TextRoleBase() }
            assertEquals(shared, doc.formatWorldOnAllBeats(format), "$format")
        }
    }

    /** "Hello" on step 0, then each later step's text from [texts] (a change only where it differs). */
    private fun helloSteps(vararg texts: String): DeckDocument {
        var doc = deck(TextPayload(value = RichTextValue.Plain("Hello")), beats = texts.size + 1)
        texts.forEachIndexed { i, text ->
            if (text != resolved(doc, i).value.plainText) doc = DeckStructureEdits.applyWholeTextReplacement(doc, "s1", "t", beat = i + 1, newText = text).first
        }
        return doc
    }

    private fun resolved(doc: DeckDocument, beat: Int): TextPayload =
        JsonMergePatch.resolveNodeAtBeat(doc.slides.single().nodes.single(), beat).text!!

    private fun DeckDocument.formatAllOfHello(format: TextFormat): DeckDocument =
        RichTextFormatEdits.formatTextNodeOnAllBeats(this, "s1", "t", "Hello", start = 0, end = 5, format = format) { TextRoleBase() }

    @Test
    fun `whole-text bold with all builds leaves a skipped step as it was`() {
        val doc = helloSteps("Hello", "Goodbye")
        val edited = doc.formatAllOfHello(TextFormat.Bold(true))
        assertEquals(700, resolved(edited, 0).weight, "the edit becomes the block weight")
        assertEquals(700, resolved(edited, 1).weight)
        assertEquals(resolved(doc, 2), resolved(edited, 2), "Goodbye keeps exactly its old formatting")
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(CanonicalJson.print(edited))).document
        assertEquals(resolved(doc, 2), resolved(decoded, 2), "the pinned step survives a save and load")
    }

    @Test
    fun `whole-text italic with all builds leaves a skipped step as it was`() {
        val doc = helloSteps("Hello", "Goodbye")
        val edited = doc.formatAllOfHello(TextFormat.Italic(true))
        assertEquals(true, resolved(edited, 0).italic)
        assertEquals(true, resolved(edited, 1).italic)
        assertEquals(resolved(doc, 2), resolved(edited, 2))
    }

    @Test
    fun `every inherited block field stays off a skipped step`() {
        val doc = helloSteps("Goodbye")
        for (format in listOf(TextFormat.Color(RED), TextFormat.Size(120.0), TextFormat.Font("Inter"), TextFormat.Underline(true))) {
            val edited = doc.formatAllOfHello(format)
            assertTrue(resolved(edited, 0) != resolved(doc, 0), "$format reaches the first step")
            assertEquals(resolved(doc, 1), resolved(edited, 1), "$format stays off the skipped step")
        }
    }

    @Test
    fun `whole-text bold with all builds and no skipped step only sets the block weight`() {
        val doc = helloSteps("Hello")
        val edited = doc.formatAllOfHello(TextFormat.Bold(true))
        assertEquals(TextPayload(value = RichTextValue.Plain("Hello"), weight = 700), resolved(edited, 0))
        assertEquals(resolved(edited, 0), resolved(edited, 1))
        assertEquals(doc.slides.single().nodes.single().builds, edited.slides.single().nodes.single().builds, "no build step gets its own override")
    }

    @Test
    fun `a skipped step in the middle stays as it was and the steps after it still get the format`() {
        val doc = helloSteps("Goodbye", "Hello")
        val edited = doc.formatAllOfHello(TextFormat.Bold(true))
        assertEquals(700, resolved(edited, 0).weight)
        assertEquals(resolved(doc, 1), resolved(edited, 1), "the middle step keeps its old formatting")
        assertEquals(TextPayload(value = RichTextValue.Plain("Hello"), weight = 700), resolved(edited, 2), "the last step is bold again")
    }

    private fun deck(text: TextPayload, beats: Int) = DeckDocument(
        id = "format-edits",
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

    private companion object {
        const val RED = "#FF0000"
    }
}
