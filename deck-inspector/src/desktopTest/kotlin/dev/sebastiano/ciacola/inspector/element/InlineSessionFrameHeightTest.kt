package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.text.TextRange
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextFormat
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.document.TextRoleBase
import dev.sebastiano.ciacola.document.render.DocumentTextHeightMeasurer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A stage text session saves the frame height that the stage showed, on every build, and not the
 * tallest one of the session. Each undo step still has a frame that fits its own text.
 */
class InlineSessionFrameHeightTest {

    /** Each line is as tall as the biggest text size, 44 when no size is set. */
    private val measurer = DocumentTextHeightMeasurer { payload, _ ->
        val runs = (payload.value as? RichTextValue.Runs)?.runs.orEmpty()
        val size = runs.mapNotNull { it.size }.maxOrNull() ?: payload.size ?: LINE
        size * (payload.value.plainText.count { it == '\n' } + 1)
    }

    private fun deck(height: Double = LINE, ownHeights: Map<Int, Double> = emptyMap()) = DeckDocument(
        id = "session-height",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec()),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = List(3) { BeatSpec() },
                nodes = listOf(
                    NodeSpec(
                        id = "t",
                        frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = height),
                        text = TextPayload(value = RichTextValue.Plain("Hello")),
                        builds = ownHeights.map { (beat, h) ->
                            Build.Change(beat = beat, set = buildJsonObject { put("frame", buildJsonObject { put("h", h) }) })
                        },
                    ),
                ),
            ),
        ),
    )

    private fun controller(doc: DeckDocument, beat: Int = 0, allBuilds: Boolean = true) =
        DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply {
            textHeightMeasurer = measurer
            selectLocation("s1", beat)
            selectNode("t")
            editAllBuilds = allBuilds
        }

    private fun DeckDocument.node() = slides.single().nodes.single()

    private fun DeckDocument.heights() = (0..2).map { JsonMergePatch.resolveNodeAtBeat(node(), it).frame?.h }

    /** One stage session on [controller]. Every action is its own undo step, and [shown] keeps the deck the stage showed after it. */
    private inner class StageSession(private val controller: DocumentElementInspectorController) {
        private var now = 0L
        private val session = InPlaceTextSession(clockMs = { now })
        private var text: String
        private val before = controller.store.document
        val shown = mutableListOf<DeckDocument>()

        init {
            assertTrue(controller.startInlineTextEdit("t"))
            text = controller.inlineOriginalText
            controller.inlineEditFlush = { session.history(text) }
        }

        fun type(edit: TextRangeEdit) {
            now += 5_000 // Longer than a typing burst.
            val old = text
            text = edit.applyTo(old)
            session.recordInput(listOf(edit), old, TextRange(edit.start, edit.oldEnd), text) { TextRoleBase() }
            show()
        }

        fun newLine() = type(TextRangeEdit(text.length, 0, "\n"))

        fun deleteLast() = type(TextRangeEdit(text.length - 1, 1, ""))

        fun format(format: TextFormat) {
            session.format(text, TextRange(0, text.length), 0, text.length, format, TextRoleBase())
            show()
        }

        private fun show() {
            controller.previewInlineTextEdits(session.edits.toList(), text, session.formats.toList())
            shown += controller.store.document
        }

        /** Leaves the editor, then goes back through every step and forward again. The deck ends as it was saved. */
        fun saveAndCheckEveryStep() {
            controller.saveInlineTextEdit()
            assertEquals(shown.last(), controller.store.document, "saved as the stage showed it")
            for (step in shown.dropLast(1).asReversed() + before) {
                controller.performUndo()
                assertEquals(step, controller.store.document, "undo goes back one step")
            }
            for (step in shown) {
                controller.performRedo()
                assertEquals(step, controller.store.document, "redo goes forward one step")
            }
        }
    }

    @Test
    fun `lines added and removed in one session leave the frame as tall as the text left needs`() {
        val controller = controller(deck())
        val session = StageSession(controller)
        session.newLine()
        session.newLine()
        session.deleteLast()
        session.saveAndCheckEveryStep()

        assertEquals(listOf(88.0, 132.0, 88.0), session.shown.map { it.node().frame?.h })
        assertEquals(88.0, controller.store.document.node().frame?.h)
    }

    @Test
    fun `with all builds each build keeps its own height or grows only as far as it needs`() {
        val controller = controller(deck(ownHeights = mapOf(1 to 60.0, 2 to 300.0)), beat = 1)
        val session = StageSession(controller)
        session.newLine()
        session.newLine()
        session.deleteLast()
        session.saveAndCheckEveryStep()

        assertEquals(listOf(listOf(88.0, 88.0, 300.0), listOf(132.0, 132.0, 300.0), listOf(88.0, 88.0, 300.0)), session.shown.map { it.heights() })
    }

    @Test
    fun `with all builds a later build that fits again gets its own height back`() {
        val controller = controller(deck(ownHeights = mapOf(2 to 100.0)), beat = 1)
        val session = StageSession(controller)
        session.newLine()
        session.newLine()
        session.deleteLast()
        session.saveAndCheckEveryStep()

        assertEquals(listOf(88.0, 88.0, 100.0), controller.store.document.heights())
    }

    @Test
    fun `with this build the other builds keep their height`() {
        val controller = controller(deck(ownHeights = mapOf(2 to 60.0)), beat = 1, allBuilds = false)
        val session = StageSession(controller)
        session.newLine()
        session.newLine()
        session.deleteLast()
        session.saveAndCheckEveryStep()

        assertEquals(listOf(LINE, 88.0, 60.0), controller.store.document.heights())
    }

    @Test
    fun `a frame taller than the text needs keeps its height`() {
        val controller = controller(deck(height = 200.0))
        val session = StageSession(controller)
        session.newLine()
        session.newLine()
        session.deleteLast()
        session.saveAndCheckEveryStep()

        assertEquals(listOf<Double?>(200.0, 200.0, 200.0), session.shown.map { it.node().frame?.h })
    }

    @Test
    fun `a frame that was too short grows at the first step and then only as the text needs`() {
        val controller = controller(deck(height = 20.0))
        val session = StageSession(controller)
        session.type(TextRangeEdit(5, 0, "!"))
        session.newLine()
        session.deleteLast()
        session.saveAndCheckEveryStep()

        assertEquals(listOf<Double?>(LINE, 88.0, LINE), session.shown.map { it.node().frame?.h })
    }

    @Test
    fun `a size set up and down again in one session leaves the frame as it was`() {
        val controller = controller(deck())
        val session = StageSession(controller)
        session.format(TextFormat.Size(120.0))
        session.format(TextFormat.Size(30.0))
        session.saveAndCheckEveryStep()

        assertEquals(listOf<Double?>(120.0, LINE), session.shown.map { it.node().frame?.h })
    }

    @Test
    fun `a session that ends with the text it started with keeps the new style and the old height`() {
        val controller = controller(deck())
        val session = StageSession(controller)
        session.newLine()
        session.format(TextFormat.Bold(true))
        session.deleteLast()
        session.saveAndCheckEveryStep()

        val node = controller.store.document.node()
        assertEquals("Hello", node.text?.value?.plainText)
        assertTrue(node != deck().node(), "the bold is saved")
        assertEquals(LINE, node.frame?.h)
    }

    @Test
    fun `a second session never shrinks the frame that the first one left`() {
        val controller = controller(deck())
        StageSession(controller).apply { newLine() }.saveAndCheckEveryStep()
        val second = StageSession(controller)
        second.deleteLast()
        second.saveAndCheckEveryStep()

        assertEquals("Hello", controller.store.document.node().text?.value?.plainText)
        assertEquals(88.0, controller.store.document.node().frame?.h)
    }

    private companion object {
        const val LINE = 44.0
    }
}
