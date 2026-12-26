package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The stage leaves out a highlighted line that the code does not have, so the deck check says so. */
class CodeHighlightLineValidationTest {

    private fun lines(vararg lines: Int) = "highlightLines" to JsonArray(lines.map(::JsonPrimitive))

    private fun change(beat: Int, vararg fields: Pair<String, JsonElement>) =
        Build.Change(beat = beat, set = JsonObject(mapOf("code" to JsonObject(mapOf(*fields)))))

    private fun found(highlighted: List<Int>, vararg builds: Build): List<String> {
        val node = NodeSpec(
            id = "code",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 600.0, h = 300.0),
            code = CodePayload(value = "a\nb\nc", language = "kotlin", highlightLines = highlighted),
            builds = builds.toList(),
        )
        val slide = SlideSpec(id = "s1", beats = List(3) { BeatSpec() }, nodes = listOf(node))
        return DeckDocumentCodec.validate(DeckDocument(id = "d", slides = listOf(slide)))
            .filter { it.code == "CODE_HIGHLIGHT_LINE_MISSING" }
            .onEach { assertEquals(IssueSeverity.LintWarning, it.severity) }
            .map { it.address }
    }

    @Test
    fun `a highlighted line that the code does not have is reported`() {
        assertEquals(emptyList(), found(listOf(0, 2)))
        assertEquals(listOf("s1/code"), found(listOf(0, 3)), "lines count from 0")
        assertEquals(listOf("s1/code"), found(listOf(-1)))
    }

    @Test
    fun `changes that play on one step are checked together`() {
        val longer = "value" to JsonPrimitive("a\nb\nc\nd")
        assertEquals(emptyList(), found(emptyList(), change(1, lines(3)), change(1, longer)), "the step has the line")
        assertEquals(listOf("s1/code#builds[0]"), found(emptyList(), change(1, lines(3)), change(2, longer)), "only the next step has it")
    }

    @Test
    fun `a later step is checked with the code that it has`() {
        assertEquals(listOf("s1/code#builds[0]"), found(emptyList(), change(1, lines(5))))
        assertEquals(emptyList(), found(emptyList(), change(1, "value" to JsonPrimitive("a\nb\nc\nd"), lines(3))), "the new code has it")
        assertEquals(listOf("s1/code#builds[0]"), found(listOf(2), change(1, "value" to JsonPrimitive("a"))), "the new code lost it")
        assertEquals(listOf("s1/code"), found(listOf(5), change(1, "value" to JsonPrimitive("d\ne\nf"))), "the same line is reported once")
    }
}
