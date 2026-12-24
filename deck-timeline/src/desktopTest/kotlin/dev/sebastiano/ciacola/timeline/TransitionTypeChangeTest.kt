package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveElementSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.WipeShape
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A new transition type does not keep the options that only the old type plays. */
class TransitionTypeChangeTest {

    private fun controller(transition: TransitionSpec): DocumentTimelineController {
        val title = NodeSpec(id = "title", frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 120.0), text = TextPayload(value = RichTextValue.Plain("Title")))
        val doc = DeckDocument(
            id = "transitions",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "a", transition = transition, nodes = listOf(title)), SlideSpec(id = "b", nodes = listOf(title))),
        )
        return DocumentTimelineController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
    }

    private fun changed(from: TransitionSpec, to: TransitionType): TransitionSpec {
        val controller = controller(from)
        assertEquals(emptyList(), warnings(controller), "before the change")
        assertTrue(controller.updateTransitionType("a", to))
        assertEquals(emptyList(), warnings(controller), "from $from to $to")
        return controller.store.document.slides[0].transition!!
    }

    private fun warnings(controller: DocumentTimelineController): List<String> =
        DeckDocumentCodec.validate(controller.store.document).map { it.code }.filter { it.startsWith("TRANSITION_") }

    @Test
    fun `a wipe's shape and bars go away`() {
        val wipe = TransitionSpec(type = TransitionType.Wipe, shape = WipeShape.Bars, count = 6, durationMs = 700)
        assertEquals(TransitionSpec(type = TransitionType.Dissolve, durationMs = 700), changed(wipe, TransitionType.Dissolve))
    }

    @Test
    fun `the options of a magic move go away`() {
        val move = TransitionSpec(
            type = TransitionType.MagicMove,
            durationMs = 900,
            unmatchedEnter = "flip",
            elements = mapOf("title" to MagicMoveElementSpec(durationMs = 300)),
        )
        assertEquals(TransitionSpec(type = TransitionType.Push, durationMs = 900), changed(move, TransitionType.Push))
        val cuts = TransitionSpec(type = TransitionType.MagicMove, fadeUnmatched = false)
        assertEquals(TransitionSpec(type = TransitionType.Push), changed(cuts, TransitionType.Push))
    }

    @Test
    fun `a direction stays only when the new type plays it`() {
        fun direction(from: TransitionType, direction: String, to: TransitionType) =
            changed(TransitionSpec(type = from, direction = direction), to).direction

        assertEquals("up", direction(TransitionType.Push, "up", TransitionType.Cube))
        assertEquals("left", direction(TransitionType.Push, "left", TransitionType.Wipe), "not the default of a wipe")
        assertEquals("out", direction(TransitionType.Iris, "out", TransitionType.Scale))
        assertEquals("topLeftToBottomRight", direction(TransitionType.Wipe, "topLeftToBottomRight", TransitionType.Push))
        assertEquals(null, direction(TransitionType.Wipe, "topLeftToBottomRight", TransitionType.Flip))
        assertEquals(null, direction(TransitionType.Push, "up", TransitionType.Split))
        assertEquals(null, direction(TransitionType.Push, "up", TransitionType.Scale))
        assertEquals(null, direction(TransitionType.Split, "horizontalIn", TransitionType.Cube))
        // It would steer the objects that enter and leave, and the inspector shows no direction there.
        assertEquals(null, direction(TransitionType.Push, "up", TransitionType.MagicMove))
    }

    @Test
    fun `undo brings the options back`() {
        val wipe = TransitionSpec(type = TransitionType.Wipe, shape = WipeShape.Circle, direction = "up")
        val controller = controller(wipe)
        assertTrue(controller.updateTransitionType("a", TransitionType.MagicMove))
        controller.store.undo()
        assertEquals(wipe, controller.store.document.slides[0].transition)
    }
}
