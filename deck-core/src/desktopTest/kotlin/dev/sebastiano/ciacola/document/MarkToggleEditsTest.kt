package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Turning a deck mark on and off over part of a text, as the stage text toolbar does. */
class MarkToggleEditsTest {

    private fun deck(vararg marks: NodeSpec): DeckDocument {
        val text = NodeSpec(id = "t", frame = FrameSpec(100.0, 100.0, 1200.0, 200.0), text = TextPayload(RichTextValue.Plain("Draw attention here")))
        return DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "marks",
            slides = listOf(SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(text) + marks)),
        )
    }

    private fun mark(id: String, start: Int, end: Int?, style: String? = null, anchor: String = "t") =
        NodeSpec(id = id, mark = MarkPayload(anchor = anchor, start = start, end = end, style = style))

    private fun marks(d: DeckDocument) = d.slides.single().nodes.mapNotNull { n -> n.mark?.let { n.id to it } }

    @Test
    fun `a mark is found when it covers any selected character, and an empty range is the whole text`() {
        val d = deck(mark("h", 5, 14), mark("u", 0, 4, MarkStyles.UNDERLINE), mark("open", 15, null, MarkStyles.BOX))
        assertEquals(listOf("h"), MarkEdits.marksOver(d, "s", "t", MarkStyles.HIGHLIGHTER, 10, 16))
        assertEquals(emptyList(), MarkEdits.marksOver(d, "s", "t", MarkStyles.HIGHLIGHTER, 0, 5), "the range ends where the mark starts")
        assertEquals(emptyList(), MarkEdits.marksOver(d, "s", "t", MarkStyles.HIGHLIGHTER, 14, 19), "the range starts where the mark ends")
        assertEquals(listOf("u"), MarkEdits.marksOver(d, "s", "t", MarkStyles.UNDERLINE, 3, 3), "a caret stands for the whole text")
        assertEquals(listOf("open"), MarkEdits.marksOver(d, "s", "t", MarkStyles.BOX, 18, 19), "an open end runs to the end of the text")
        assertEquals(emptyList(), MarkEdits.marksOver(d, "s", "t", MarkStyles.STRIKE, 0, 19))
    }

    @Test
    fun `a mark whose words were deleted does not count as on`() {
        val marked = deck(mark("h", 5, 14))
        val (deleted, _) = DeckStructureEdits.applyTextRangeEdit(marked, "s", "t", beat = 0, edit = TextRangeEdit(5, 10, ""))
        assertEquals("Draw here", deleted.slides.single().nodes.first { it.id == "t" }.text!!.value.plainText)
        assertEquals(emptyList(), MarkEdits.marksOver(deleted, "s", "t", MarkStyles.HIGHLIGHTER, 0, 9), "nothing is highlighted")
        assertEquals(emptyList(), MarkEdits.marksOver(deleted, "s", "t", MarkStyles.HIGHLIGHTER, 3, 3), "nor in the whole text")
        assertEquals(emptyList(), MarkEdits.marksOver(deck(mark("past", 30, null)), "s", "t", MarkStyles.HIGHLIGHTER, 0, 0))
    }

    @Test
    fun `turning a style on adds one mark over the selection, or over the whole text at a caret`() {
        val on = assertNotNull(MarkEdits.setMark(deck(), "s", "t", MarkStyles.STRIKE, 5, 14, on = true, beat = 1))
        val (id, added) = marks(on).single()
        assertEquals(MarkPayload(anchor = "t", start = 5, end = 14, style = MarkStyles.STRIKE), added)
        assertEquals(listOf(Build.Enter(beat = 1, effect = MarkStyles.DRAW_EFFECT)), on.slides.single().nodes.first { it.id == id }.builds)

        val whole = assertNotNull(MarkEdits.setMark(deck(), "s", "t", MarkStyles.BOX, 7, 7, on = true))
        assertEquals(MarkPayload(anchor = "t", start = 0, end = null, style = MarkStyles.BOX), marks(whole).single().second)
    }

    @Test
    fun `turning a style off removes every mark of that style over the selection and keeps the others`() {
        val d = deck(mark("a", 0, 4), mark("b", 5, 14), mark("c", 15, null), mark("u", 5, 14, MarkStyles.UNDERLINE), mark("other", 0, 4, anchor = "x"))
        val off = assertNotNull(MarkEdits.setMark(d, "s", "t", MarkStyles.HIGHLIGHTER, 3, 6, on = false))
        assertEquals(listOf("c", "u", "other"), marks(off).map { it.first })
        assertNull(MarkEdits.setMark(d, "s", "t", MarkStyles.STRIKE, 0, 19, on = false), "nothing to remove")
    }

    @Test
    fun `a toggle on then off leaves the document as it was`() {
        val base = deck()
        val on = assertNotNull(MarkEdits.setMark(base, "s", "t", MarkStyles.HIGHLIGHTER, 0, 4, on = true))
        val off = assertNotNull(MarkEdits.setMark(on, "s", "t", MarkStyles.HIGHLIGHTER, 1, 2, on = false))
        assertEquals(base, off)
        assertTrue(MarkEdits.marksOver(on, "s", "t", MarkStyles.HIGHLIGHTER, 1, 2).isNotEmpty())
    }

    @Test
    fun `a mark counts as on only on the steps where it is on the slide`() {
        val late = mark("h", 5, 14).copy(builds = listOf(Build.Enter(beat = 1, effect = MarkStyles.DRAW_EFFECT)))
        val gone = mark("u", 5, 14, MarkStyles.UNDERLINE).copy(builds = listOf(Build.Exit(beat = 1, effect = "dissolve")))
        val group = NodeSpec(
            id = "group",
            stack = ContainerPayload(children = listOf(mark("b", 5, 14, MarkStyles.BOX))),
            builds = listOf(Build.Enter(beat = 1, effect = "dissolve")),
        )
        val d = deck(late, gone, group)
        fun found(style: String) = (0..1).map { MarkEdits.marksOver(d, "s", "t", style, 0, 0, beat = it) }
        assertEquals(listOf(emptyList(), listOf("h")), found(MarkStyles.HIGHLIGHTER))
        assertEquals(listOf(listOf("u"), emptyList()), found(MarkStyles.UNDERLINE))
        assertEquals(listOf(emptyList(), listOf("b")), found(MarkStyles.BOX))
        assertNull(MarkEdits.setMark(d, "s", "t", MarkStyles.HIGHLIGHTER, 0, 0, on = false, beat = 0), "nothing to remove on the first step")
    }
}
