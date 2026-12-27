package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * For each row of [before], its index in [after], or `null` when it is gone. The rows have no id, so equal
 * ones are the same row, first in place and then elsewhere. In a list as long as before, any other row
 * was edited where it is.
 */
fun <T> rowsAfterChange(before: List<T>, after: List<T>): List<Int?> {
    val free = after.indices.toMutableSet()
    val result = arrayOfNulls<Int>(before.size)
    fun place(row: Int, at: Int?) {
        if (result[row] == null && at != null && free.remove(at)) result[row] = at
    }
    for (row in before.indices) if (before[row] == after.getOrNull(row)) place(row, row)
    for (row in before.indices) if (result[row] == null) place(row, free.firstOrNull { after[it] == before[row] })
    if (before.size == after.size) for (row in before.indices) place(row, row)
    return result.asList()
}

/**
 * A key for each of [rows], for `key(…)` around a row. A row keeps its key while others come or go before it
 * and while its own value is edited, so what is typed in it stays with it ([rowsAfterChange]).
 */
@Composable
fun <T> rememberRowKeys(rows: List<T>): List<Any> = remember { RowKeys<T>() }.follow(rows)

private class RowKeys<T> {
    private var rows: List<T> = emptyList()
    private var keys: List<Any> = emptyList()

    fun follow(next: List<T>): List<Any> {
        if (next == rows) return keys
        val moved = rowsAfterChange(rows, next)
        keys = next.indices.map { at -> keys.getOrNull(moved.indexOf(at)) ?: Any() }
        rows = next
        return keys
    }
}
