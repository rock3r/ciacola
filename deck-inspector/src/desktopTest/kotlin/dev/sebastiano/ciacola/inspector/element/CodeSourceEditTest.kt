package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

/** Highlighted lines stay on their code when the source changes around them. */
class CodeSourceEditTest {

    private fun highlight(beat: Int, vararg lines: Int) =
        Build.Change(beat = beat, set = JsonMergePatch.nestedPatch(listOf("code", "highlightLines"), highlightLinesJson(lines.toList())))

    private fun source(beat: Int, text: String) =
        Build.Change(beat = beat, set = JsonMergePatch.nestedPatch(listOf("code", "value"), JsonPrimitive(text)))

    private fun NodeSpec.codeAt(beat: Int): CodePayload = checkNotNull(JsonMergePatch.resolveNodeAtBeat(this, beat).code)

    @Test
    fun `a line keeps its highlight when lines are added or removed above it`() {
        assertEquals(listOf(2, 3), movedLines(listOf(1, 2), "a\nb\nc", "import x\na\nb\nc"))
        assertEquals(listOf(0), movedLines(listOf(1), "a\nb\nc", "b\nc"))
        assertEquals(listOf(1), movedLines(listOf(1), "a\nb\nc", "a\nb\nc\nd"), "a line added below moves nothing")
        // Added at the top and rewritten at the bottom before the field is left: one save, two changes.
        assertEquals(listOf(2), movedLines(listOf(1), "a\nb\nc\nd", "import x\na\nb\nc\nD"))
    }

    @Test
    fun `a rewritten line keeps its highlight and a deleted line loses it`() {
        assertEquals(listOf(1), movedLines(listOf(1), "a\nb\nc", "a\nB\nc"))
        assertEquals(listOf(1), movedLines(listOf(1, 2), "a\nb\nc", "a\nb"))
        assertEquals(listOf(9), movedLines(listOf(9), "a\nb", "x\na\nb"), "a line past the end marks nothing, so it stays")
    }

    @Test
    fun `an edit on the base moves the lines that each build highlights`() {
        val node = NodeSpec(
            id = "code",
            code = CodePayload(value = "a\nb\nc", highlightLines = listOf(0)),
            builds = listOf(highlight(1, 1), highlight(2, 2)),
        )
        val next = withCodeSource(node, "import x\na\nb\nc", onlyBeat = 0, anchorBeats = emptySet())
        assertEquals(listOf(1), next.codeAt(0).highlightLines)
        assertEquals(listOf(2), next.codeAt(1).highlightLines)
        assertEquals(listOf(3), next.codeAt(2).highlightLines)
    }

    @Test
    fun `an edit on one build leaves the lines of the builds with other code`() {
        val node = NodeSpec(
            id = "code",
            code = CodePayload(value = "a\nb", highlightLines = listOf(1)),
            builds = listOf(source(2, "c\nd")),
        )
        val next = withCodeSource(node, "import x\na\nb", onlyBeat = 1, anchorBeats = emptySet())
        assertEquals(listOf(1), next.codeAt(0).highlightLines, "the base keeps its code and its line")
        assertEquals(listOf(2), next.codeAt(1).highlightLines)
        assertEquals("c\nd", next.codeAt(2).value)
        assertEquals(listOf(1), next.codeAt(2).highlightLines, "build 2 shows its own code, so its line does not move")
    }
}
