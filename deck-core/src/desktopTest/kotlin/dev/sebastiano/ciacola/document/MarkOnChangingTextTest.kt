package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A mark added to a text whose words are different on later steps. */
class MarkOnChangingTextTest {

    private val steps = 4

    private fun deck(text: String, vararg builds: Build) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "marks",
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = List(steps) { BeatSpec() },
                nodes = listOf(
                    NodeSpec(
                        id = "t",
                        frame = FrameSpec(100.0, 100.0, 1200.0, 200.0),
                        text = TextPayload(RichTextValue.Plain(text)),
                        builds = builds.toList(),
                    ),
                ),
            ),
        ),
    )

    private fun words(beat: Int, text: String) =
        Build.Change(beat = beat, set = buildJsonObject { putJsonObject("text") { put("value", text) } })

    /** Types [text] on [beat], as the Studio does with "This build". */
    private fun DeckDocument.typed(beat: Int, text: String): DeckDocument =
        DeckStructureEdits.applyWholeTextReplacement(this, "s", "t", beat, text).first

    private fun DeckDocument.marked(start: Int, end: Int?, beat: Int = 0): DeckDocument =
        assertNotNull(MarkEdits.addMark(this, "s", "t", MarkStyles.HIGHLIGHTER, start, end, beat)).first

    private val DeckDocument.mark: NodeSpec get() = slides.single().nodes.single { it.mark != null }

    private val DeckDocument.markChanges: List<Build.Change> get() = mark.builds.filterIsInstance<Build.Change>()

    /** The marked words on each step. */
    private fun DeckDocument.markedWords(): List<String> = List(steps) { beat ->
        val text = JsonMergePatch.resolveNodeAtBeat(slides.single().nodes.single { it.id == "t" }, beat).text!!.value.plainText
        JsonMergePatch.resolveNodeAtBeat(mark, beat).mark!!.clampedRange(text.length)?.let { text.substring(it) }.orEmpty()
    }

    @Test
    fun `a new mark stays on the same words when a later step changes the text`() {
        val d = deck("fast builds", words(1, "Really fast builds"), words(2, "Really very fast builds")).marked(0, 4)
        assertEquals(List(steps) { "fast" }, d.markedWords())
        assertEquals(listOf(1, 2), d.markChanges.map { it.beat }, "the last step inherits the range")
    }

    @Test
    fun `adding a mark before or after the text edits gives the same deck`() {
        val base = deck("fast builds")
        val edits = listOf(
            "typed in front" to listOf(1 to "Really fast builds"),
            "typed step by step" to listOf(1 to "Really fast builds", 2 to "Really fast builds today", 3 to "Really very fast builds today"),
            "typed inside" to listOf(1 to "faster builds", 2 to "fa--st builds"),
            "deleted" to listOf(2 to " builds"),
            "other words" to listOf(1 to "slow cars", 3 to "nothing alike"),
        )
        for ((what, texts) in edits) for ((start, end) in listOf(0 to 4, 2 to 8, 5 to 11)) {
            val markFirst = texts.fold(base.marked(start, end)) { d, (beat, text) -> d.typed(beat, text) }
            val textFirst = texts.fold(base) { d, (beat, text) -> d.typed(beat, text) }.marked(start, end)
            assertEquals(markFirst, textFirst, "$what, $start..$end")
        }
    }

    @Test
    fun `a mark does not grow over words added before and after it on one step`() {
        val texts = listOf(
            "Really fast builds today" to "fast",
            "Really very fast, clean builds today" to "fast",
            "Not slow: fast" to "fast",
            // Other words in place of the marked one take the mark.
            "Really slow builds today" to "Really slow",
            "builds today" to "",
        )
        for ((text, marked) in texts) {
            val textFirst = deck("fast builds", words(1, text)).marked(0, 4)
            assertEquals(listOf("fast", marked), textFirst.markedWords().take(2), text)
            val markFirst = deck("fast builds").marked(0, 4).typed(1, text)
            assertEquals(listOf("fast", marked), markFirst.markedWords().take(2), "$text, typed after the mark was added")
        }
        val both = deck("My fast builds win", words(1, "Now my big fast new builds always win")).marked(3, 14)
        assertEquals("fast new builds", both.markedWords()[1], "a word added inside the range is marked too")
    }

    @Test
    fun `a mark on the last word does not take in words added after it`() {
        val textFirst = deck("fast builds", words(1, "fast builds win"), words(2, "Our fast builds win")).marked(5, 11)
        assertEquals(List(steps) { "builds" }, textFirst.markedWords(), "a later step already has more words")
        val markFirst = deck("fast builds").marked(5, 11).typed(1, "fast builds win")
        assertEquals(List(steps) { "builds" }, markFirst.markedWords(), "typed on a later step after the mark was added")
    }

    @Test
    fun `a mark is back on its words when the text comes back`() {
        val d = deck("fast builds", words(1, "builds"), words(2, "fast builds")).marked(0, 4)
        assertEquals(listOf("fast", "", "fast", "fast"), d.markedWords())
    }

    @Test
    fun `only the steps after the new mark get a range`() {
        val d = deck("Hi", words(1, "fast builds"), words(3, "Really fast builds")).marked(0, 4, beat = 1)
        assertEquals(listOf("fast", "fast", "fast"), d.markedWords().drop(1))
        assertEquals(0, d.mark.mark!!.start)
        assertEquals(listOf(3), d.markChanges.map { it.beat })
    }

    @Test
    fun `several text changes on one step give one range`() {
        val d = deck("fast builds", words(1, "So fast builds"), words(1, "Really fast builds")).marked(0, 4)
        assertEquals(List(steps) { "fast" }, d.markedWords())
        assertEquals(1, d.markChanges.size)
    }

    @Test
    fun `a mark that needs no other range gets no change`() {
        val after = deck("fast builds", words(1, "fast builds today")).marked(0, 4)
        assertEquals(emptyList(), after.markChanges)
        assertEquals(List(steps) { "fast" }, after.markedWords())

        val whole = deck("fast builds", words(1, "Really fast builds")).marked(0, null)
        assertEquals(emptyList(), whole.markChanges)
        assertEquals(listOf("fast builds", "Really fast builds"), whole.markedWords().take(2))
    }
}
