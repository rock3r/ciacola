package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Code changes on one step play as one, so the deck check asks for one animation. */
class CodeChangeValidationTest {

    private val value = "value" to JsonPrimitive("val b = 2")
    private val lines = "highlightLines" to JsonArray(listOf(JsonPrimitive(0)))

    private fun code(beat: Int, vararg fields: Pair<String, JsonElement>) =
        Build.Change(beat = beat, set = JsonObject(mapOf("code" to JsonObject(mapOf(*fields)))))

    private fun issuesOf(vararg builds: Build): List<Pair<IssueSeverity, String>> {
        val node = NodeSpec(
            id = "code",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 600.0, h = 300.0),
            code = CodePayload(value = "val a = 1", language = "kotlin"),
            builds = builds.toList(),
        )
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()), nodes = listOf(node))
        return DeckDocumentCodec.validate(DeckDocument(id = "d", slides = listOf(slide)))
            .filter { it.code.startsWith("CODE_") && "CHANGES" in it.code }
            .map { it.severity to it.code }
    }

    @Test
    fun `separate changes of the code and of its highlighted lines on one step ask for one animation`() {
        val warning = listOf(IssueSeverity.LintWarning to "CODE_CHANGES_PLAY_TOGETHER")
        assertEquals(warning, issuesOf(code(1, lines), code(1, value)))
        assertEquals(warning, issuesOf(code(1, value), code(1, lines)))

        val language = "language" to JsonPrimitive("java")
        assertEquals(warning, issuesOf(code(1, language), code(1, value)), "the language belongs to the code")

        assertEquals(emptyList(), issuesOf(code(1, lines, value)), "one animation")
        assertEquals(emptyList(), issuesOf(code(1, lines), code(2, value)), "two steps")
        val fade = Build.Change(beat = 1, set = JsonObject(mapOf("opacity" to JsonPrimitive(0.5))))
        assertEquals(emptyList(), issuesOf(code(1, value), fade), "a change of something else")
        assertEquals(
            listOf(IssueSeverity.LoadError to "CODE_MULTIPLE_VALUE_CHANGES_ON_BEAT"),
            issuesOf(code(1, value), code(1, value)),
            "two new codes are already an error",
        )
    }
}
