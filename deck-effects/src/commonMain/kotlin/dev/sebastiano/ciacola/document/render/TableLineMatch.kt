package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.Immutable
import dev.sebastiano.ciacola.document.TablePayload

/** A row or a column of a table that changes: its index before and after, or `null` where the table does not have it. */
@Immutable
internal data class TableLine(val from: Int?, val to: Int?)

/**
 * The rows of a table that changes, in the order they are drawn. Rows pair up in three steps:
 * 1. Rows with the same cells.
 * 2. Between those, rows with the same first cell, which is usually the name of the row.
 * 3. Between those, rows by position, from the top.
 *
 * What is left is a new row or a row that goes away. Pairs never cross, so a row that moves past
 * another one goes away and comes back. Empty rows and empty first cells pair only by position.
 */
internal fun matchTableRows(from: TablePayload, to: TablePayload): List<TableLine> = matchLines(
    from.rows.indices,
    to.rows.indices,
    listOf(
        LineKeys(from.rows.map(::contentKey), to.rows.map(::contentKey)),
        LineKeys(from.rows.map { labelKey(it.firstOrNull()) }, to.rows.map { labelKey(it.firstOrNull()) }),
    ),
)

/** The columns of a table that changes, paired as [matchTableRows] pairs rows. Only the cells of the paired [rows] count. */
internal fun matchTableColumns(from: TablePayload, to: TablePayload, rows: List<TableLine>): List<TableLine> {
    val pairs = rows.filter { it.from != null && it.to != null }
    val before = List(from.columnCount) { j -> pairs.map { from.cell(it.from!!, j) } }
    val after = List(to.columnCount) { j -> pairs.map { to.cell(it.to!!, j) } }
    return matchLines(
        before.indices,
        after.indices,
        listOf(
            LineKeys(before.map { cells -> cells.takeIf { it.any(String::isNotBlank) } }, after.map { cells -> cells.takeIf { it.any(String::isNotBlank) } }),
            LineKeys(List(before.size) { labelKey(from.cell(0, it)) }, List(after.size) { labelKey(to.cell(0, it)) }),
        ),
    )
}

/** What lines are compared by, before and after. A line with a `null` key pairs with nothing. */
private class LineKeys(val from: List<Any?>, val to: List<Any?>) {
    fun same(i: Int, j: Int): Boolean = from[i] != null && from[i] == to[j]
}

/** The cells of a row without the empty ones at its end, which draw the same as cells that are not there. */
private fun contentKey(row: List<String>): Any? = row.dropLastWhile { it.isEmpty() }.takeIf { cells -> cells.any { it.isNotBlank() } }

private fun labelKey(cell: String?): Any? = cell?.takeIf { it.isNotBlank() }

/** Pairs lines by the first of [keys], and the lines between two pairs by the next ones. Without keys, by position. */
private fun matchLines(from: IntRange, to: IntRange, keys: List<LineKeys>): List<TableLine> {
    val fromCount = from.count()
    val toCount = to.count()
    val key = keys.firstOrNull()
    if (key == null || fromCount == 0 || toCount == 0) {
        return List(maxOf(fromCount, toCount)) { k ->
            TableLine((from.first + k).takeIf { k < fromCount }, (to.first + k).takeIf { k < toCount })
        }
    }
    // The most pairs that keep their order: best[i][j] counts them from line i and line j to the end.
    val best = Array(fromCount + 1) { IntArray(toCount + 1) }
    for (i in fromCount - 1 downTo 0) for (j in toCount - 1 downTo 0) {
        best[i][j] = if (key.same(from.first + i, to.first + j)) best[i + 1][j + 1] + 1 else maxOf(best[i + 1][j], best[i][j + 1])
    }
    val otherKeys = keys.drop(1)
    val lines = ArrayList<TableLine>(maxOf(fromCount, toCount))
    var i = 0
    var j = 0
    var gapFrom = from.first
    var gapTo = to.first
    while (i < fromCount && j < toCount) {
        val a = from.first + i
        val b = to.first + j
        when {
            key.same(a, b) -> {
                lines += matchLines(gapFrom until a, gapTo until b, otherKeys)
                lines += TableLine(a, b)
                gapFrom = a + 1
                gapTo = b + 1
                i++
                j++
            }
            best[i + 1][j] >= best[i][j + 1] -> i++
            else -> j++
        }
    }
    lines += matchLines(gapFrom..from.last, gapTo..to.last, otherKeys)
    return lines
}
