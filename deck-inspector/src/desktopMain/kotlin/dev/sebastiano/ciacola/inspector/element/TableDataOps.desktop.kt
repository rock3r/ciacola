package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.TableAlign
import dev.sebastiano.ciacola.document.TablePayload
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** This table with [text] in one cell. A shorter row grows up to the cell. A cell outside the table changes nothing. */
internal fun TablePayload.withCell(row: Int, column: Int, text: String): TablePayload {
    if (row !in rows.indices || column !in 0 until columnCount || cell(row, column) == text) return this
    return copy(rows = rows.replacing(row) { cells -> cells.filledTo(column + 1).replacing(column) { text } })
}

/** This table with one empty cell, when it has none. */
internal fun TablePayload.withFirstCell(): TablePayload = when {
    columnCount > 0 -> this
    rows.isEmpty() -> copy(rows = listOf(listOf("")))
    else -> copy(rows = rows.replacing(0) { listOf("") })
}

/**
 * This table with an empty row at [index]. A row that goes above a header row is a header too, so the
 * rows that were headers stay headers.
 */
internal fun TablePayload.withRowInserted(index: Int): TablePayload {
    if (index !in 0..rows.size || columnCount == 0) return this
    return copy(
        rows = rows.inserting(index, List(columnCount) { "" }),
        headerRows = if (index < headerRows) headerRows + 1 else headerRows,
    )
}

/** This table without the row at [index]. The last row stays. */
internal fun TablePayload.withRowDeleted(index: Int): TablePayload {
    if (index !in rows.indices || rows.size == 1) return this
    return copy(
        rows = rows.removing(index),
        headerRows = if (index < headerRows) headerRows.coerceAtMost(rows.size) - 1 else headerRows,
    )
}

/**
 * This table with an empty column at [index], as wide as the column [like] and aligned like it. The
 * columns that were headers stay headers, as in [withRowInserted].
 */
internal fun TablePayload.withColumnInserted(index: Int, like: Int): TablePayload {
    val columns = columnCount
    if (columns == 0 || index !in 0..columns) return this
    return copy(
        // A row that ends before the new column stays short, except where the table grows at its end.
        rows = rows.map { if (it.size > index || it.size == columns) it.inserting(index, "") else it },
        headerColumns = if (index < headerColumns) headerColumns + 1 else headerColumns,
        columnWidths = columnWidths.insertingLike(index, like),
        columnAlign = columnAlign.insertingLike(index, like),
    )
}

/** This table without the column at [index]. The last column stays. */
internal fun TablePayload.withColumnDeleted(index: Int): TablePayload {
    val columns = columnCount
    if (index !in 0 until columns || columns == 1) return this
    return copy(
        rows = rows.map { it.removing(index) },
        headerColumns = if (index < headerColumns) headerColumns.coerceAtMost(columns) - 1 else headerColumns,
        columnWidths = columnWidths.removing(index),
        columnAlign = columnAlign.removing(index),
    )
}

/**
 * This table with [cells] written from [row], [column] to the right and down. It grows when they do not
 * fit. A new column takes the width and the alignment of the last one.
 */
internal fun TablePayload.withPastedCells(row: Int, column: Int, cells: List<List<String>>): TablePayload {
    val columns = columnCount
    if (cells.isEmpty() || row !in rows.indices || column !in 0 until columns) return this
    val newColumns = maxOf(columns, column + cells.maxOf { it.size })
    val newRows = List(maxOf(rows.size, row + cells.size)) { r ->
        val old = rows.getOrNull(r)
        // A row that filled the table still fills it. A row that was short stays short.
        val base = if (old == null || old.size == columns) old.orEmpty().filledTo(newColumns) else old
        val pasted = cells.getOrNull(r - row).orEmpty()
        if (pasted.isEmpty()) {
            base
        } else {
            base.filledTo(column + pasted.size).mapIndexed { c, text -> pasted.getOrNull(c - column) ?: text }
        }
    }
    return copy(
        rows = newRows,
        columnWidths = columnWidths.extendedFrom(columns, newColumns),
        columnAlign = columnAlign.extendedFrom(columns, newColumns),
    )
}

/**
 * Where the cell at [row], [column] of [was] is in [now], as row and column, or `null` when that is not
 * sure. In a table of the same size it keeps its place. In another size, its row or its column must have
 * the same texts as before, and be the only one with them.
 */
internal fun cellAfterChange(was: List<List<String>>, now: List<List<String>>, row: Int, column: Int): Pair<Int, Int>? {
    val oldColumns = was.maxOfOrNull { it.size } ?: 0
    val newColumns = now.maxOfOrNull { it.size } ?: 0
    fun only(old: List<List<String>>, new: List<List<String>>, index: Int): Int? {
        val texts = old.getOrNull(index) ?: return null
        return if (old.count { it == texts } == 1) new.indices.singleOrNull { new[it] == texts } else null
    }
    fun List<List<String>>.columnTexts(count: Int) = List(count) { c -> map { it.getOrNull(c).orEmpty() } }
    val newRow = when {
        was.size == now.size -> row
        oldColumns == newColumns -> only(was, now, row)
        else -> null
    } ?: return null
    val newColumn = when {
        oldColumns == newColumns -> column
        was.size == now.size -> only(was.columnTexts(oldColumns), now.columnTexts(newColumns), column)
        else -> null
    } ?: return null
    return newRow to newColumn
}

/**
 * [node] with [edit] made to its table on [beat], or, with [allBuilds], on every build that shows the
 * same cells. A `rows` list in a `change` replaces all the cells, so a later build that has its own
 * `rows` keeps them. A later build that changes only the headers or the columns gets the edit too.
 */
internal fun withTableEdit(node: NodeSpec, beat: Int, allBuilds: Boolean, anchorBeats: Set<Int>, edit: (TablePayload) -> TablePayload): NodeSpec {
    val firstBeat = if (!allBuilds) {
        beat
    } else {
        node.builds.filter { it.beat <= beat && it.setsTableRows() }.maxOfOrNull { it.beat } ?: 0
    }
    val laterChanges = node.changesAfter(firstBeat).map { node.builds[it] }.iterator()
    var sameCells = true
    return editEachBuild(node, anchorBeats, firstBeat) { was, now, isFirst ->
        if (!isFirst && laterChanges.next().setsTableRows()) sameCells = false
        val before = was.table
        val current = now.table
        if (!sameCells || before == null || current == null) null else tablePatch(current, edit(before))
    }
}

private fun Build.setsTableRows(): Boolean =
    this is Build.Change && jsonPathValue(set, listOf("table", "rows")) != null

/** The merge patch that turns the cells, headers and columns of [from] into those of [to], or `null` when they are the same. */
internal fun tablePatch(from: TablePayload, to: TablePayload): JsonObject? {
    val changes = buildJsonObject {
        if (from.rows != to.rows) put("rows", JsonArray(to.rows.map { cells -> JsonArray(cells.map(::JsonPrimitive)) }))
        if (from.headerRows != to.headerRows) put("headerRows", JsonPrimitive(to.headerRows))
        if (from.headerColumns != to.headerColumns) put("headerColumns", JsonPrimitive(to.headerColumns))
        if (from.columnWidths != to.columnWidths) put("columnWidths", listOrNull(to.columnWidths) { JsonArray(it.map(::JsonPrimitive)) })
        if (from.columnAlign != to.columnAlign) {
            put("columnAlign", listOrNull(to.columnAlign) { Json.encodeToJsonElement(ListSerializer(TableAlign.serializer()), it) })
        }
    }
    return if (changes.isEmpty()) null else JsonObject(mapOf("table" to changes))
}

/** An empty list is the default, so it removes the field. */
private fun <T> listOrNull(list: List<T>, encode: (List<T>) -> JsonElement): JsonElement = if (list.isEmpty()) JsonNull else encode(list)

private fun List<String>.filledTo(size: Int): List<String> = if (this.size >= size) this else this + List(size - this.size) { "" }

internal fun <T> List<T>.replacing(index: Int, change: (T) -> T): List<T> = mapIndexed { i, item -> if (i == index) change(item) else item }

internal fun <T> List<T>.inserting(index: Int, item: T): List<T> = subList(0, index) + listOf(item) + subList(index, size)

internal fun <T> List<T>.removing(index: Int): List<T> = filterIndexed { i, _ -> i != index }

/** Inserts a copy of the entry at [like]. A list that is empty, or that ends before the new column, stays as it is. */
private fun <T> List<T>.insertingLike(index: Int, like: Int): List<T> =
    if (index > size) this else getOrNull(like)?.let { inserting(index, it) } ?: this

/** Repeats the last entry for the new columns, when the list had an entry for each of the [columns]. */
private fun <T> List<T>.extendedFrom(columns: Int, newColumns: Int): List<T> =
    if (isEmpty() || size != columns || newColumns <= columns) this else this + List(newColumns - columns) { last() }
