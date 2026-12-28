package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.TablePayload
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which rows and columns belong together when a `change` build replaces a table. */
class TableLineMatchTest {

    private fun table(vararg rows: List<String>) = TablePayload(rows = rows.toList())

    private fun rows(from: TablePayload, to: TablePayload) = matchTableRows(from, to).map { it.from to it.to }

    private fun columns(from: TablePayload, to: TablePayload) =
        matchTableColumns(from, to, matchTableRows(from, to)).map { it.from to it.to }

    private val tools = table(listOf("Tool", "Time"), listOf("Gradle", "41 s"), listOf("Bazel", "55 s"))

    @Test
    fun `a row in the middle keeps the other rows`() {
        val more = table(listOf("Tool", "Time"), listOf("Maven", "63 s"), listOf("Gradle", "41 s"), listOf("Bazel", "55 s"))
        assertEquals(listOf(0 to 0, null to 1, 1 to 2, 2 to 3), rows(tools, more))
        assertEquals(listOf(0 to 0, 1 to null, 2 to 1, 3 to 2), rows(more, tools))
    }

    @Test
    fun `a row with new values is found by its first cell`() {
        val faster = table(listOf("Tool", "Time"), listOf("Maven", "63 s"), listOf("Gradle", "6 s"), listOf("Bazel", "4 s"))
        assertEquals(listOf(0 to 0, null to 1, 1 to 2, 2 to 3), rows(tools, faster))
    }

    @Test
    fun `other rows pair by position, and the rest is new or goes away`() {
        val from = table(listOf("a"), listOf("b"))
        assertEquals(listOf(0 to 0, 1 to 1, null to 2), rows(from, table(listOf("x"), listOf("y"), listOf("z"))))
        assertEquals(listOf(0 to 0, 1 to null), rows(from, table(listOf("x"))))
        assertEquals(listOf(0 to 0, 1 to 1), rows(table(listOf(""), listOf("")), table(listOf(""), listOf(""))), "empty rows")
        assertEquals(listOf(null to 0), rows(TablePayload(), table(listOf("x"))), "a table that was empty")
    }

    @Test
    fun `rows that swap do not cross`() {
        assertEquals(listOf(0 to null, 1 to 0, null to 1), rows(table(listOf("a"), listOf("b")), table(listOf("b"), listOf("a"))))
    }

    @Test
    fun `a new column keeps the other columns, also with new values and a new row`() {
        val wider = table(listOf("Tool", "Cold", "Time"), listOf("Maven", "9 s", "63 s"), listOf("Gradle", "8 s", "40 s"), listOf("Bazel", "7 s", "55 s"))
        assertEquals(listOf(0 to 0, null to 1, 1 to 2, 2 to 3), rows(tools, wider))
        assertEquals(listOf(0 to 0, null to 1, 1 to 2), columns(tools, wider))
        assertEquals(listOf(0 to 0, 1 to null, 2 to 1), columns(wider, tools))
    }
}
