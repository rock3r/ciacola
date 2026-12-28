package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * A grid of text cells, drawn inside the node's frame with equal row heights. [rows] holds the
 * cells row by row; a row shorter than the widest one has empty cells at its end. The first
 * [headerRows] rows and [headerColumns] columns are headers: bold, on [headerFill]. Every colour
 * defaults to a theme role, so the table reads in light and dark themes. See `docs/TABLES.md`.
 */
@Immutable
@Serializable
data class TablePayload(
    val rows: List<List<String>> = emptyList(),
    /** Rows at the top drawn as headers; 1 when omitted. */
    val headerRows: Int = 1,
    /** Columns at the start drawn as headers; none when omitted. */
    val headerColumns: Int = 0,
    /** Relative column widths, in order; equal widths when empty. */
    val columnWidths: List<Double> = emptyList(),
    /** Text alignment per column, in order; `start` for a column without one. */
    val columnAlign: List<TableAlign> = emptyList(),
    /** Cell text size in slide units; [DEFAULT_TEXT_SIZE] when omitted. */
    val textSize: Double? = null,
    /** Fills every second body row with [bandFill]. */
    val banded: Boolean = false,
    /** Cell text colour (theme token or hex); the theme's `foreground` when omitted. */
    val textColor: String? = null,
    /** Fill behind header cells; the theme's `surface` when omitted. */
    val headerFill: String? = null,
    /** Fill behind banded rows; the theme's `surface` at half opacity when omitted. */
    val bandFill: String? = null,
    /** Colour of the rules between rows and after the headers; the theme's `border` when omitted. */
    val lineColor: String? = null,
    /** Set only while a `change` build animates the table. The renderer sets it; it is not part of the document. */
    @Transient val blend: TableBlend? = null,
) {
    /** The number of columns: the length of the widest row. */
    val columnCount: Int get() = rows.maxOfOrNull { it.size } ?: 0

    /** The text of the cell at [row], [column], or empty when the row is shorter. */
    fun cell(row: Int, column: Int): String = rows.getOrNull(row)?.getOrNull(column).orEmpty()

    /** True when the cell at [row], [column] is a header cell. */
    fun isHeader(row: Int, column: Int): Boolean = row < headerRows || column < headerColumns

    companion object {
        const val DEFAULT_TEXT_SIZE: Double = 28.0

        /** One line of cell text is this many times the text size, in slide units. */
        const val LINE_HEIGHT_FACTOR: Double = 1.2
    }
}

@Serializable
enum class TableAlign {
    @SerialName("start") Start,
    @SerialName("center") Center,
    @SerialName("end") End,
}
