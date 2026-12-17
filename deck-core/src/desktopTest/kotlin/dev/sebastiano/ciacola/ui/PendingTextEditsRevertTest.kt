package dev.sebastiano.ciacola.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** [PendingTextEdits.revertTyping] asks every field, and reports whether one put its text back. */
class PendingTextEditsRevertTest {

    @Test
    fun revertTypingAsksEveryFieldAndReportsWhetherOneReverted() {
        val edits = PendingTextEdits()
        val asked = mutableListOf<String>()
        edits.register(flush = {}, revert = { asked += "idle"; false })
        val unregister = edits.register(flush = {}, revert = { asked += "typing"; true })

        assertTrue(edits.revertTyping())
        assertEquals(listOf("idle", "typing"), asked)

        unregister()
        assertFalse(edits.revertTyping(), "no field holds typed text")
    }

    @Test
    fun aFieldRegisteredWithOnlyAFlushNeverReverts() {
        val edits = PendingTextEdits()
        var flushed = 0
        edits.register(flush = { flushed++ })
        assertFalse(edits.revertTyping())
        edits.flushAll()
        assertEquals(1, flushed)
    }
}
