package dev.sebastiano.ciacola.document

/**
 * The pieces a `table` node builds in with a table `by` unit (`row`, `column`, `cell`), shared by
 * the planner, the renderer and lint. See `docs/TABLES.md`.
 *
 * Each piece brings its own cells (their fills, rules and text): one piece per row (`r<i>`), per
 * column (`c<j>`) or per cell (`r<i>c<j>`, row by row). A table has no piece that comes first, as a
 * chart's axes do.
 */
object TableDelivery {

    val UNITS: Set<DeliveryBy> = setOf(DeliveryBy.Row, DeliveryBy.Column, DeliveryBy.Cell)

    fun isTableUnit(by: DeliveryBy): Boolean = by in UNITS

    fun rowAddress(row: Int): String = "r$row"

    fun columnAddress(column: Int): String = "c$column"

    fun cellAddress(row: Int, column: Int): String = "r${row}c$column"

    /** The piece the cell at [row], [column] belongs to when the table is split by [unit]. */
    fun pieceOf(row: Int, column: Int, unit: DeliveryBy): String = when (unit) {
        DeliveryBy.Row -> rowAddress(row)
        DeliveryBy.Column -> columnAddress(column)
        else -> cellAddress(row, column)
    }

    /**
     * The pieces of [table] for [by], in delivery order (before any `reverse`): rows top to bottom,
     * columns left to right, or cells row by row and left to right in each row. Empty cells are
     * pieces too, because they bring their fill and rules. Empty when [by] is not a table unit.
     */
    fun dataPieces(table: TablePayload, by: DeliveryBy): List<String> {
        val rows = table.rows.size
        val columns = table.columnCount
        if (rows == 0 || columns == 0) return emptyList()
        return when (by) {
            DeliveryBy.Row -> List(rows, ::rowAddress)
            DeliveryBy.Column -> List(columns, ::columnAddress)
            DeliveryBy.Cell -> List(rows * columns) { k -> cellAddress(k / columns, k % columns) }
            else -> emptyList()
        }
    }
}
