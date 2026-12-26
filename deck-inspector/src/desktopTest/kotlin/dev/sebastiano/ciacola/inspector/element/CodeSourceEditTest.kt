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
    fun `a line keeps its highlight when a block is put around it or taken away`() {
        val plain = "f {\n  x()\n  y()\n}"
        val wrapped = "f {\n  if (q) {\n    x()\n    y()\n  }\n}"
        assertEquals(listOf(2, 3), movedLines(listOf(1, 2), plain, wrapped))
        assertEquals(listOf(1, 2), movedLines(listOf(2, 3), wrapped, plain))
        assertEquals(listOf(2, 3), movedLines(listOf(1, 2), "f {\nx\ny\n}", "f {\nif {\n  x\n  y\n}\n}"))
    }

    @Test
    fun `empty lines and lone brackets do not pull a highlight to another line`() {
        // The bracket of the new block looks like the old one of "a", and "b" is between the two.
        val block = "f {\n  a {\n    x()\n  }\n  b()\n}"
        val wrappedBlock = "f {\n  if (q) {\n    a {\n      x()\n    }\n    b()\n  }\n}"
        assertEquals(listOf(2, 3, 4, 5), movedLines(listOf(1, 2, 3, 4), block, wrappedBlock))

        val spaced = "f {\n  a()\n\n  b()\n\n  c()\n}"
        val wrappedSpaced = "f {\n  if (q) {\n    a()\n\n    b()\n\n    c()\n  }\n}"
        assertEquals(listOf(2, 4, 6), movedLines(listOf(1, 3, 5), spaced, wrappedSpaced))
    }

    @Test
    fun `a rewritten line keeps its place next to lines that were indented`() {
        val before = "f {\n  x(1)\n  y()\n}"
        assertEquals(listOf(1, 3), movedLines(listOf(1, 2), before, "f {\n  x(2)\n  if (q) {\n    y()\n  }\n}"))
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

    /** Build 1 shows other code, and build 2 shows the code of the base again. */
    private fun codeThatChangesAndComesBack(vararg more: Build) = NodeSpec(
        id = "code",
        code = CodePayload(value = "a\nb\nc", highlightLines = listOf(0)),
        builds = listOf(source(1, "x\ny\nz"), source(2, "a\nb\nc")) + more,
    )

    private fun NodeSpec.linesOnEachBuild() = (0..2).map { codeAt(it).highlightLines }

    @Test
    fun `lines for all builds reach only the builds with the same code`() {
        val node = codeThatChangesAndComesBack()
        val onOther = withHighlightLines(node, listOf(2), beat = 1, allBuilds = true, anchorBeats = emptySet())
        assertEquals(listOf(listOf(0), listOf(2), listOf(0)), onOther.linesOnEachBuild())
        val onSame = withHighlightLines(node, listOf(2), beat = 2, allBuilds = true, anchorBeats = emptySet())
        assertEquals(listOf(listOf(2), listOf(0), listOf(2)), onSame.linesOnEachBuild(), "build 1 keeps the line it inherited")
        val cleared = withHighlightLines(node, emptyList(), beat = 2, allBuilds = true, anchorBeats = emptySet())
        assertEquals(listOf(emptyList(), listOf(0), emptyList()), cleared.linesOnEachBuild())
    }

    @Test
    fun `lines on one build are not inherited by a later build with other code`() {
        val node = codeThatChangesAndComesBack()
        val onFirst = withHighlightLines(node, listOf(2), beat = 0, allBuilds = false, anchorBeats = emptySet())
        assertEquals(listOf(listOf(2), listOf(0), listOf(2)), onFirst.linesOnEachBuild())
        val onSecond = withHighlightLines(node, listOf(2), beat = 1, allBuilds = false, anchorBeats = emptySet())
        assertEquals(listOf(listOf(0), listOf(2), listOf(0)), onSecond.linesOnEachBuild(), "build 2 shows other code than build 1")
    }

    @Test
    fun `a later build with the same code keeps lines of its own`() {
        val node = codeThatChangesAndComesBack(highlight(2, 1))
        val next = withHighlightLines(node, listOf(2), beat = 0, allBuilds = false, anchorBeats = emptySet())
        assertEquals(listOf(listOf(2), listOf(0), listOf(1)), next.linesOnEachBuild())
    }

    @Test
    fun `with the same code everywhere the lines are written as any other value`() {
        val node = NodeSpec(
            id = "code",
            code = CodePayload(value = "a\nb\nc", highlightLines = listOf(0)),
            builds = listOf(highlight(1, 1), highlight(2, 2)),
        )
        val patch = JsonMergePatch.nestedPatch(listOf("code", "highlightLines"), highlightLinesJson(listOf(0, 1)))
        for (beat in 1..2) {
            assertEquals(
                JsonMergePatch.applyToAllBeats(node, patch),
                withHighlightLines(node, listOf(0, 1), beat, allBuilds = true, anchorBeats = emptySet()),
            )
        }
        for (beat in 0..2) {
            assertEquals(
                JsonMergePatch.applyEditAtBeat(node, beat, patch),
                withHighlightLines(node, listOf(0, 1), beat, allBuilds = false, anchorBeats = emptySet()),
            )
        }
    }

    @Test
    fun `two changes on one build each keep or take the lines by the code they show`() {
        val node = NodeSpec(
            id = "code",
            code = CodePayload(value = "a\nb\nc", highlightLines = listOf(0)),
            builds = listOf(highlight(1, 1), source(1, "x\ny\nz")),
        )
        val next = withHighlightLines(node, listOf(2), beat = 1, allBuilds = true, anchorBeats = emptySet())
        assertEquals(listOf(0), next.codeAt(0).highlightLines)
        assertEquals(listOf(listOf(1), listOf(2)), next.builds.indices.map { JsonMergePatch.resolveNodeAfterBuild(next, it).code?.highlightLines })
    }
}
