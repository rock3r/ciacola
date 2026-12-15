package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.text.TextRange
import dev.sebastiano.ciacola.document.TextFormat
import dev.sebastiano.ciacola.document.TextFormatToggle
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.document.TextRoleBase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The in-place text session's own history (#162, phase 2): typing bursts, format steps and the pending style. */
class InPlaceTextSessionTest {

    private var now = 0L
    private val session = InPlaceTextSession(clockMs = { now })
    private var text = "Hi"

    private fun type(at: Int, s: String) {
        val before = text
        text = before.substring(0, at) + s + before.substring(at)
        session.recordInput(listOf(TextRangeEdit(at, 0, s)), before, TextRange(at), text) { TextRoleBase() }
    }

    @Test
    fun `contiguous typing is one step and a pause or a jump starts the next`() {
        type(2, " a")
        type(4, "b")
        now += 300
        type(5, "c")
        assertEquals(1, undoCount(), "contiguous keystrokes within the pause are one burst")

        now += 5_000
        type(6, "d")
        type(0, "X")
        assertEquals(3, undoCount(), "a pause and a caret jump each start a burst")
    }

    @Test
    fun `a format edit is its own step and undo restores the text edits and formats it had`() {
        type(2, " there")
        session.format(text, TextRange(3, 8), 3, 8, TextFormat.Bold(true), TextRoleBase())
        assertEquals(1, session.formats.size)
        assertEquals(1, session.formats.single().afterEdits)

        val undone = session.undo(text, TextRange(3, 8))!!
        assertEquals("Hi there", undone.text, "the format step leaves the text as it was")
        assertTrue(session.formats.isEmpty())
        assertEquals(1, session.edits.size)

        val first = session.undo(text, TextRange(8))!!
        assertEquals("Hi", first.text)
        assertTrue(session.edits.isEmpty())
        assertNull(session.undo("Hi", TextRange(2)), "nothing before the session's start")

        session.redo("Hi", TextRange(2))
        session.redo("Hi there", TextRange(8))
        assertEquals(1, session.formats.size, "redo puts the format back")
        assertFalse(session.canRedo)
    }

    @Test
    fun `a pending style formats only the text typed at its caret`() {
        session.togglePending(TextFormatToggle.Italic, caret = 2, applied = false)
        assertEquals(true, session.pendingAt(TextFormatToggle.Italic, 2))
        type(2, "!")
        assertEquals(listOf(InlineFormatStep(1, "Hi!", 2, 3, TextFormat.Italic(true), TextRoleBase())), session.formats)

        session.togglePending(TextFormatToggle.Bold, caret = 0, applied = false)
        type(3, "?")
        assertEquals(1, session.formats.size, "typing somewhere else drops the pending style")
        assertNull(session.pendingAt(TextFormatToggle.Bold, 0))
    }

    @Test
    fun `toggling the pending style twice cancels it`() {
        session.togglePending(TextFormatToggle.Bold, caret = 2, applied = true)
        assertEquals(false, session.pendingAt(TextFormatToggle.Bold, 2))
        session.togglePending(TextFormatToggle.Bold, caret = 2, applied = true)
        assertNull(session.pendingAt(TextFormatToggle.Bold, 2))
    }

    private fun undoCount(): Int {
        var steps = 0
        while (session.undo(text, TextRange(0)) != null) steps++
        repeat(steps) { session.redo(text, TextRange(0)) }
        return steps
    }
}
