package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextFormatEdits
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextFormat
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRoleBase
import dev.sebastiano.ciacola.document.TextRun
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A stage text session with "All builds" on a later build step (#162): each format edit is replayed
 * on every build step's own formatting, so a value that one step sets for itself never spreads.
 */
class InlineSessionAllBuildsTest {

    /** Plain "Hello world" on the base; build step 1 colours "Hello" red for itself. */
    private fun deck(): DeckDocument {
        val doc = DeckDocument(
            id = "all-builds-session",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec()),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = List(2) { BeatSpec() },
                    nodes = listOf(
                        NodeSpec(
                            id = "t",
                            frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 200.0),
                            text = TextPayload(value = RichTextValue.Plain("Hello world")),
                        ),
                    ),
                ),
            ),
        )
        return RichTextFormatEdits.formatTextNode(doc, "s1", "t", beat = 1, start = 0, end = 5, format = TextFormat.Color(RED))
    }

    private fun DeckDocument.valueAt(beat: Int): RichTextValue =
        JsonMergePatch.resolveNodeAtBeat(slides.single().nodes.single(), beat).text!!.value

    private fun boldWorld(afterEdits: Int = 0) =
        InlineFormatStep(afterEdits, "Hello world", start = 6, end = 11, format = TextFormat.Bold(true), role = TextRoleBase())

    @Test
    fun `a format with all builds keeps another step's own colour on that step`() {
        val (edited, _) = applyInlineSessionToDocument(
            deck(), "s1", "t", beat = 1, oldText = "Hello world", finalText = "Hello world",
            edits = emptyList(), formats = listOf(boldWorld()), allBuilds = true,
        )
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", weight = 700))), edited.valueAt(0))
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Hello", color = RED), TextRun(text = " "), TextRun(text = "world", weight = 700))),
            edited.valueAt(1),
        )
    }

    @Test
    fun `a format with this build leaves the other steps alone`() {
        val (edited, _) = applyInlineSessionToDocument(
            deck(), "s1", "t", beat = 1, oldText = "Hello world", finalText = "Hello world",
            edits = emptyList(), formats = listOf(boldWorld()), allBuilds = false,
        )
        assertEquals(RichTextValue.Plain("Hello world"), edited.valueAt(0))
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Hello", color = RED), TextRun(text = " "), TextRun(text = "world", weight = 700))),
            edited.valueAt(1),
        )
    }

    @Test
    fun `typing with all builds after a format never moves one step's colour to another`() {
        val (edited, _) = applyInlineSessionToDocument(
            deck(), "s1", "t", beat = 1, oldText = "Hello world", finalText = "Hello world!",
            edits = emptyList(), formats = listOf(boldWorld()), allBuilds = true,
        )
        val first = edited.valueAt(0)
        assertEquals("Hello world!", first.plainText)
        assertTrue(first is RichTextValue.Runs && first.runs.none { it.color == RED }, "no red reaches the first build step: $first")
        assertTrue(first is RichTextValue.Runs && first.runs.any { it.weight == 700 && "world" in it.text }, "the bold stays: $first")
        // Typing with "All builds" replaces the text on every step from the base, as it did before.
        assertEquals(first, edited.valueAt(1))
    }

    private companion object {
        const val RED = "#FF0000"
    }
}
