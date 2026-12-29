package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.TableAlign
import dev.sebastiano.ciacola.document.TablePayload
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/** The edits of a table's cells, rows and columns, without any UI. */
class TableDataOpsTest {
    private val table = TablePayload(
        rows = listOf(listOf("a", "b", "c"), listOf("d", "e", "f"), listOf("g")),
        columnWidths = listOf(2.0, 1.0, 3.0),
        columnAlign = listOf(TableAlign.Start, TableAlign.Center, TableAlign.End),
        headerColumns = 1,
    )

    @Test
    fun `a cell edit changes only its row and fills it up to the cell`() {
        assertEquals(listOf("g", "x"), table.withCell(2, 1, "x").rows[2])
        assertEquals(table.rows.take(2), table.withCell(2, 1, "x").rows.take(2))
        assertEquals(listOf("d", "x", "f"), table.withCell(1, 1, "x").rows[1])
    }

    @Test
    fun `a cell edit with the same text or outside the table changes nothing`() {
        assertSame(table, table.withCell(0, 0, "a"))
        assertSame(table, table.withCell(2, 2, ""))
        assertSame(table, table.withCell(3, 0, "x"))
        assertSame(table, table.withCell(0, 3, "x"))
    }

    @Test
    fun `an empty table gets one cell`() {
        assertEquals(listOf(listOf("")), TablePayload().withFirstCell().rows)
        assertEquals(listOf(listOf(""), emptyList()), TablePayload(rows = listOf(emptyList(), emptyList())).withFirstCell().rows)
        assertSame(table, table.withFirstCell())
    }

    @Test
    fun `a row above a header row is a header too, a row below the headers is not`() {
        val above = table.withRowInserted(0)
        assertEquals(listOf("", "", ""), above.rows[0])
        assertEquals(2, above.headerRows)
        assertEquals(1, table.withRowInserted(1).headerRows)
        assertEquals(4, table.withRowInserted(3).rows.size)
    }

    @Test
    fun `deleting a header row lowers the count, and the last row stays`() {
        assertEquals(0, table.withRowDeleted(0).headerRows)
        assertEquals(1, table.withRowDeleted(1).headerRows)
        assertEquals(2, table.copy(headerRows = 9).withRowDeleted(0).headerRows, "a count past the table comes back to its size")
        val one = TablePayload(rows = listOf(listOf("a")))
        assertSame(one, one.withRowDeleted(0))
        assertSame(one, one.withColumnDeleted(0))
    }

    @Test
    fun `a new column takes the width and the alignment of its neighbour`() {
        val inserted = table.withColumnInserted(2, like = 1)
        assertEquals(listOf(listOf("a", "b", "", "c"), listOf("d", "e", "", "f"), listOf("g")), inserted.rows)
        assertEquals(listOf(2.0, 1.0, 1.0, 3.0), inserted.columnWidths)
        assertEquals(listOf(TableAlign.Start, TableAlign.Center, TableAlign.Center, TableAlign.End), inserted.columnAlign)
        assertEquals(1, inserted.headerColumns)
        assertEquals(2, table.withColumnInserted(0, like = 0).headerColumns)
        assertEquals(listOf("a", "b", "c", ""), table.withColumnInserted(3, like = 2).rows[0])
    }

    @Test
    fun `a new column adds no widths or alignments to a table without them`() {
        val plain = TablePayload(rows = listOf(listOf("a", "b"))).withColumnInserted(1, like = 0)
        assertEquals(emptyList(), plain.columnWidths)
        assertEquals(emptyList(), plain.columnAlign)
    }

    @Test
    fun `deleting a column takes its width, its alignment and its header with it`() {
        val deleted = table.withColumnDeleted(0)
        assertEquals(listOf(listOf("b", "c"), listOf("e", "f"), emptyList()), deleted.rows)
        assertEquals(listOf(1.0, 3.0), deleted.columnWidths)
        assertEquals(listOf(TableAlign.Center, TableAlign.End), deleted.columnAlign)
        assertEquals(0, deleted.headerColumns)
    }

    @Test
    fun `a pasted block grows the table and keeps short rows short`() {
        val pasted = table.withPastedCells(1, 2, listOf(listOf("1", "2"), listOf("3", "4"), listOf("5", "6")))
        assertEquals(
            listOf(listOf("a", "b", "c", ""), listOf("d", "e", "1", "2"), listOf("g", "", "3", "4"), listOf("", "", "5", "6")),
            pasted.rows,
        )
        assertEquals(listOf(2.0, 1.0, 3.0, 3.0), pasted.columnWidths)
        assertEquals(TableAlign.End, pasted.columnAlign.last())
        val small = table.withPastedCells(0, 0, listOf(listOf("1", "2")))
        assertEquals(listOf(listOf("1", "2", "c"), listOf("d", "e", "f"), listOf("g")), small.rows)
    }

    @Test
    fun `a cell is found again after a row or a column moved it`() {
        val was = listOf(listOf("a", "b"), listOf("c", "d"))
        assertEquals(1 to 1, cellAfterChange(was, listOf(listOf("x", "b"), listOf("c", "d")), 1, 1))
        assertEquals(2 to 1, cellAfterChange(was, listOf(listOf("n", "n")) + was, 1, 1))
        assertEquals(1 to 2, cellAfterChange(was, was.map { listOf("n") + it }, 1, 1))
        assertNull(cellAfterChange(was, was.take(1), 1, 1), "its row is gone")
        assertNull(cellAfterChange(listOf(listOf("a"), listOf("a")), listOf(listOf("a")), 1, 0), "two rows are the same")
    }

    @Test
    fun `the patch has only what changed, and an empty list removes the field`() {
        assertNull(tablePatch(table, table))
        assertEquals(setOf("rows"), tablePatch(table, table.withCell(0, 0, "x"))!!["table"]!!.jsonObject.keys)
        val cleared = tablePatch(table, table.copy(columnWidths = emptyList()))!!["table"]!!.jsonObject
        assertEquals(JsonObject(mapOf("columnWidths" to JsonNull)), cleared)
    }

    private fun change(beat: Int, vararg rows: List<String>, headerRows: Int? = null) = Build.Change(
        beat = beat,
        set = buildJsonObject {
            put(
                "table",
                buildJsonObject {
                    if (rows.isNotEmpty()) put("rows", buildJsonArray { rows.forEach { row -> add(buildJsonArray { row.forEach { add(JsonPrimitive(it)) } }) } })
                    if (headerRows != null) put("headerRows", JsonPrimitive(headerRows))
                },
            )
        },
    )

    private fun NodeSpec.tableAt(beat: Int) = JsonMergePatch.resolveNodeAtBeat(this, beat).table!!

    @Test
    fun `an edit on one build leaves the builds before it alone`() {
        val node = NodeSpec(id = "t", table = table)
        val edited = withTableEdit(node, beat = 1, allBuilds = false, anchorBeats = emptySet()) { it.withCell(0, 0, "x") }
        assertEquals("a", edited.tableAt(0).cell(0, 0))
        assertEquals("x", edited.tableAt(1).cell(0, 0))
    }

    @Test
    fun `a later build with its own rows keeps them`() {
        val node = NodeSpec(id = "t", table = table, builds = listOf(change(2, listOf("own"))))
        val edited = withTableEdit(node, beat = 0, allBuilds = false, anchorBeats = emptySet()) { it.withCell(0, 0, "x") }
        assertEquals("x", edited.tableAt(1).cell(0, 0))
        assertEquals(listOf(listOf("own")), edited.tableAt(2).rows)
    }

    @Test
    fun `an edit of all builds goes to the build that has the cells`() {
        val node = NodeSpec(id = "t", table = table, builds = listOf(change(1, listOf("own", "b")), change(3, listOf("last"))))
        val edited = withTableEdit(node, beat = 2, allBuilds = true, anchorBeats = emptySet()) { it.withCell(0, 0, "x") }
        assertEquals(table.rows, edited.tableAt(0).rows)
        assertEquals(listOf(listOf("x", "b")), edited.tableAt(1).rows)
        assertEquals(listOf(listOf("last")), edited.tableAt(3).rows)
    }

    @Test
    fun `a later build that changes only the header count follows a new row`() {
        val node = NodeSpec(id = "t", table = table, builds = listOf(change(1, headerRows = 2)))
        val edited = withTableEdit(node, beat = 0, allBuilds = false, anchorBeats = emptySet()) { it.withRowInserted(0) }
        assertEquals(2, edited.tableAt(0).headerRows)
        assertEquals(3, edited.tableAt(1).headerRows)
        assertEquals(4, edited.tableAt(1).rows.size)
    }
}
