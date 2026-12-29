package dev.sebastiano.ciacola.inspector.element

import kotlin.test.Test
import kotlin.test.assertEquals

/** How text from a spreadsheet becomes cells. */
class PastedCellsTest {
    @Test
    fun `tabs end cells and line breaks end rows`() {
        val cells = listOf(listOf("a", "b"), listOf("c", "d"))
        assertEquals(cells, parsePastedCells("a\tb\nc\td"))
        assertEquals(cells, parsePastedCells("a\tb\r\nc\td"))
        assertEquals(cells, parsePastedCells("a\tb\rc\td"))
    }

    @Test
    fun `one line break at the end adds no row`() {
        assertEquals(listOf(listOf("a", "b")), parsePastedCells("a\tb\n"))
        assertEquals(listOf(listOf("a", "b")), parsePastedCells("a\tb\r\n"))
        assertEquals(listOf(listOf("a"), listOf("")), parsePastedCells("a\n\n"))
    }

    @Test
    fun `empty cells stay`() {
        assertEquals(listOf(listOf("", "b", ""), listOf("", "", "c")), parsePastedCells("\tb\t\n\t\tc"))
    }

    @Test
    fun `quotes hold a cell with a line break, a tab or a quote`() {
        assertEquals(listOf(listOf("one\ntwo", "b")), parsePastedCells("\"one\r\ntwo\"\tb\r\n"))
        assertEquals(listOf(listOf("one\ttwo"), listOf("c")), parsePastedCells("\"one\ttwo\"\nc"))
        assertEquals(listOf(listOf("say \"hi\"", "b")), parsePastedCells("\"say \"\"hi\"\"\"\tb"))
    }

    @Test
    fun `quotes that no spreadsheet writes are text`() {
        assertEquals(listOf(listOf("\"plain\"", "b")), parsePastedCells("\"plain\"\tb"))
        assertEquals(listOf(listOf("\"open", "b"), listOf("c")), parsePastedCells("\"open\tb\nc"))
        assertEquals(listOf(listOf("\"a\"b", "c")), parsePastedCells("\"a\"b\tc"))
        assertEquals(listOf(listOf("5\" pipe", "c")), parsePastedCells("5\" pipe\tc"))
    }

    @Test
    fun `columns have the letters of a spreadsheet`() {
        assertEquals(listOf("A", "Z", "AA", "AZ", "BA", "ZZ", "AAA"), listOf(0, 25, 26, 51, 52, 701, 702).map(::columnLetters))
        assertEquals("B3", GridCell(row = 2, column = 1).name)
    }
}
