package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextFormatEdits
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextFormat
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.document.TextRoleBase
import dev.sebastiano.ciacola.document.TextRun
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
        // The other step gets the typed text too, and keeps the colour it set for itself.
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Hello", color = RED), TextRun(text = " "), TextRun(text = "world!", weight = 700))),
            edited.valueAt(1),
        )
    }

    /** Types [edit] on build step 1 of [doc] with "All builds", as the stage editor does, and saves it. */
    private fun typedOnStepOne(doc: DeckDocument, edit: TextRangeEdit): DeckDocument {
        val controller = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("s1", 1) }
        assertTrue(controller.editAllBuilds)
        assertTrue(controller.startInlineTextEdit("t"))
        assertTrue(controller.previewInlineTextEdits(listOf(edit), edit.applyTo(controller.inlineOriginalText)))
        controller.saveInlineTextEdit()
        return controller.store.document
    }

    @Test
    fun `typing alone with all builds keeps the step's own colour`() {
        val edited = typedOnStepOne(deck(), TextRangeEdit(11, 0, "!"))
        assertEquals(RichTextValue.Plain("Hello world!"), edited.valueAt(0))
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Hello", color = RED), TextRun(text = " world!"))),
            edited.valueAt(1),
        )
    }

    @Test
    fun `typing with all builds in repeated text lands where it was typed on every step`() {
        val base = deck()
        val slide = base.slides.single()
        val text = NodeSpec(
            id = "t",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 200.0),
            text = TextPayload(value = RichTextValue.Runs(listOf(TextRun(text = "a"), TextRun(text = "a", weight = 700), TextRun(text = "aa")))),
        )
        val mark = NodeSpec(id = "m", mark = MarkPayload(anchor = "t", start = 1, end = 2))
        // Typed after the first "a": the bold and marked letter is now the third one.
        val edited = typedOnStepOne(base.copy(slides = listOf(slide.copy(nodes = listOf(text, mark)))), TextRangeEdit(1, 0, "a"))

        val nodes = edited.slides.single().nodes
        val expected = RichTextValue.Runs(listOf(TextRun(text = "aa"), TextRun(text = "a", weight = 700), TextRun(text = "aa")))
        val editedText = nodes.first { it.id == "t" }
        assertEquals(expected, JsonMergePatch.resolveNodeAtBeat(editedText, 0).text?.value)
        assertEquals(expected, JsonMergePatch.resolveNodeAtBeat(editedText, 1).text?.value)
        assertTrue(editedText.builds.none { it is Build.Change && "text" in it.set }, "a step that inherits the text still inherits it")
        val editedMark = JsonMergePatch.resolveNodeAtBeat(nodes.first { it.id == "m" }, 1).mark
        assertEquals(2, editedMark?.start)
        assertEquals(3, editedMark?.end)
    }

    /** [doc] with [ids] selected on build step 1 and "All builds" on, as the inspector's Text field sees it. */
    private fun inspectorOnStepOne(doc: DeckDocument, vararg ids: String): DocumentElementInspectorController =
        DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply {
            selectLocation("s1", 1)
            selectNodes(ids.toSet(), primaryId = ids.first())
            assertTrue(editAllBuilds)
        }

    @Test
    fun `typing in the inspector with all builds keeps the step's own colour in one undo step`() {
        val doc = deck()
        val controller = inspectorOnStepOne(doc, "t")
        assertTrue(controller.applyWholeTextReplacement("Hello big world", live = true))
        assertTrue(controller.applyWholeTextReplacement("Hello bigger world", live = true))
        controller.commitLiveTextEdit()

        val store = controller.store
        assertEquals(RichTextValue.Plain("Hello bigger world"), store.document.valueAt(0))
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Hello", color = RED), TextRun(text = " bigger world"))),
            store.document.valueAt(1),
        )
        store.undo()
        assertEquals(doc, store.document)
        assertFalse(store.canUndo, "the whole edit is one undo step")
    }

    @Test
    fun `typing back to the same text in the inspector changes nothing`() {
        val doc = deck()
        val controller = inspectorOnStepOne(doc, "t")
        assertTrue(controller.applyWholeTextReplacement("Hello world!", live = true))
        assertTrue(controller.applyWholeTextReplacement("Hello world", live = true))
        controller.commitLiveTextEdit()
        assertEquals(doc, controller.store.document)
        assertFalse(controller.store.canUndo)
    }

    @Test
    fun `typing in the inspector into several elements still replaces every step from the base`() {
        val doc = deck()
        val slide = doc.slides.single()
        val both = doc.copy(slides = listOf(slide.copy(nodes = slide.nodes + slide.nodes.single().copy(id = "u"))))
        val controller = inspectorOnStepOne(both, "t", "u")
        assertTrue(controller.applyWholeTextReplacement("Same", nodeIds = listOf("t", "u")))
        for (node in controller.store.document.slides.single().nodes) {
            for (beat in 0..1) assertEquals(RichTextValue.Plain("Same"), JsonMergePatch.resolveNodeAtBeat(node, beat).text?.value)
        }
    }

    private companion object {
        const val RED = "#FF0000"
    }
}
