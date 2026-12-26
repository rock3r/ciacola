package dev.sebastiano.ciacola.presenter

import kotlin.test.Test
import kotlin.test.assertEquals

/** The step of a note is found again after the steps of its slide changed. */
class NoteStepTest {
    private val notes = listOf("1", "2", "3", "4")

    @Test
    fun `a step keeps its number when only later steps change`() {
        assertEquals(1, stepOfNote(notes, 1, notes))
        assertEquals(1, stepOfNote(notes, 1, listOf("1", "2", "new", "3", "4")))
        assertEquals(1, stepOfNote(notes, 1, listOf("1", "2")))
    }

    @Test
    fun `a step moves with the steps added or removed before it`() {
        assertEquals(3, stepOfNote(notes, 2, listOf("1", "new", "2", "3", "4")))
        assertEquals(1, stepOfNote(notes, 2, listOf("1", "3", "4")))
        assertEquals(2, stepOfNote(listOf("1", null, "3"), 1, listOf("1", "new", null, "3")), "a step without a note")
        assertEquals(3, stepOfNote(notes, 2, listOf("1", "new", "2", "3", "changed")), "found by its note")
    }

    @Test
    fun `a step whose own note changed keeps its number while the slide has as many steps`() {
        assertEquals(2, stepOfNote(notes, 2, listOf("1", "2", "changed", "4")))
        assertEquals(2, stepOfNote(notes, 2, listOf("1", "changed", "3", "4")))
    }

    @Test
    fun `a step that is gone is not another step`() {
        assertEquals(null, stepOfNote(notes, 1, listOf("1", "3", "4")))
        assertEquals(null, stepOfNote(notes, 3, listOf("1", "2", "3")))
        assertEquals(null, stepOfNote(listOf("1", "same", "same", "4"), 2, listOf("new", "1", "same", "changed", "4", "5")), "two steps had this note")
        assertEquals(null, stepOfNote(notes, 7, notes))
    }
}
