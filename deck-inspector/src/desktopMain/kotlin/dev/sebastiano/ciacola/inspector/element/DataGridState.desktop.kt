package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester

/** A place in a [DataGrid], counted from 0. */
@Immutable
internal data class GridCell(val row: Int, val column: Int) {
    /** The name that spreadsheets give the cell, such as `B2`. */
    val name: String get() = "${columnLetters(column)}${row + 1}"
}

/** The letters of a column as in a spreadsheet: `A` to `Z`, then `AA`. */
internal fun columnLetters(column: Int): String {
    var rest = column
    val letters = StringBuilder()
    while (rest >= 0) {
        letters.insert(0, 'A' + rest % 26)
        rest = rest / 26 - 1
    }
    return letters.toString()
}

/**
 * The texts that a [DataGrid] shows. A row can be shorter than the others: its missing cells show empty.
 *
 * With [hasFixedHeaders], the header rows and columns always stay: they cannot be deleted, and nothing goes
 * before them. The corner, where they meet, is then no cell that can be edited.
 */
@Immutable
internal data class DataGridContent(
    val rows: List<List<String>>,
    val headerRows: Int = 0,
    val headerColumns: Int = 0,
    val hasFixedHeaders: Boolean = false,
) {
    val columnCount: Int = rows.maxOfOrNull { it.size } ?: 0

    /** How many rows and columns at the start always stay. */
    val fixedRows: Int get() = if (hasFixedHeaders) headerRows else 0
    val fixedColumns: Int get() = if (hasFixedHeaders) headerColumns else 0

    /** The first cell that can be edited. */
    val firstCell: GridCell get() = if (isCorner(GridCell(0, 0))) GridCell(0, fixedColumns) else GridCell(0, 0)

    fun isCorner(cell: GridCell): Boolean = cell.row < fixedRows && cell.column < fixedColumns

    fun text(cell: GridCell): String = rows.getOrNull(cell.row)?.getOrNull(cell.column).orEmpty()

    fun isHeader(cell: GridCell): Boolean = cell.row < headerRows || cell.column < headerColumns

    operator fun contains(cell: GridCell): Boolean = cell.row in rows.indices && cell.column in 0 until columnCount

    /** The cell of this grid nearest to [cell]. */
    fun nearest(cell: GridCell): GridCell =
        GridCell(cell.row.coerceIn(0, (rows.size - 1).coerceAtLeast(0)), cell.column.coerceIn(0, (columnCount - 1).coerceAtLeast(0)))
}

/** What a [DataGrid] and its [DataGridActionsRow] do to the data behind them. Each edit is one undo step. */
internal interface DataGridActions {
    /**
     * What a screen reader says when [text] cannot be saved in [cell], or `null` when it can. Such text shows
     * as an error, and goes away when the person leaves the cell.
     */
    fun problemWith(cell: GridCell, text: String): String? = null

    /** Saves [text] in [cell]. [typedIn] has the rows from when the person began to type, or is `null` for the rows of now. */
    fun setCell(cell: GridCell, text: String, typedIn: List<List<String>>?)

    /** Writes [cells] from [cell] to the right and down, and grows the data when they do not fit. */
    fun paste(cell: GridCell, cells: List<List<String>>)
    fun insertRow(index: Int)
    fun deleteRow(index: Int)

    /** Inserts a column at [index] that looks like the column [like]. */
    fun insertColumn(index: Int, like: Int)
    fun deleteColumn(index: Int)
    fun undo()
    fun redo()
}

/** The words of a [DataGridActionsRow]. With [hasPlace], a menu also names its row or column, such as `Row 3`. */
@Immutable
internal data class DataGridWords(val row: String, val column: String, val hasPlace: Boolean) {
    companion object {
        val Table = DataGridWords(row = "Row", column = "Column", hasPlace = true)
    }
}

/** Which cell of a [DataGrid] has the keyboard, and what is in view. */
@Stable
internal class DataGridState {
    val rowsScroll = LazyListState()
    val columnsScroll = ScrollState(0)

    /** The cell that has the focus, or had it last: the row and column commands are for it. */
    var active: GridCell? by mutableStateOf(null)
        private set

    /** A cell that takes the focus when the grid has scrolled to it. */
    var requested: GridCell? by mutableStateOf(null)
        private set

    private val composed = HashMap<GridCell, FocusRequester>()
    private var saveActive: (() -> Unit)? = null

    fun onCellComposed(cell: GridCell, requester: FocusRequester) {
        composed[cell] = requester
    }

    fun onCellDisposed(cell: GridCell, requester: FocusRequester) {
        composed.remove(cell, requester)
    }

    fun onCellFocused(cell: GridCell, save: () -> Unit) {
        active = cell
        saveActive = save
    }

    /** Saves what was typed in the cell with the focus. The field also saves by itself when it loses the focus. */
    fun saveTyping() {
        saveActive?.invoke()
    }

    /** Moves the focus to [cell]: at once when it is in view, otherwise after the grid scrolled to it. */
    fun focus(cell: GridCell, metrics: DataGridMetrics) {
        val requester = composed[cell]
        if (requester != null && isInView(cell, metrics) && requester.takeFocus()) requested = null else requested = cell
    }

    /** Moves the focus to [cell] after the content changed, when the cell may be new. */
    fun focusAfterChange(cell: GridCell) {
        requested = cell
    }

    /** Scrolls to the [requested] cell and gives it the focus. */
    suspend fun showRequested(content: DataGridContent, metrics: DataGridMetrics) {
        val cell = requested ?: return
        if (cell in content) {
            withFrameNanos {} // A new row or column has its place only after the next layout.
            scrollTo(cell, metrics)
            for (frame in 0 until FOCUS_FRAMES) {
                if (composed[cell]?.takeFocus() == true) break
                withFrameNanos {}
            }
        }
        requested = null
    }

    private fun isInView(cell: GridCell, metrics: DataGridMetrics): Boolean =
        isRowInView(cell.row) && scrollForColumn(cell.column, metrics) == columnsScroll.value

    private fun isRowInView(row: Int): Boolean {
        val layout = rowsScroll.layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.index == row } ?: return false
        return item.offset >= layout.viewportStartOffset && item.offset + item.size <= layout.viewportEndOffset
    }

    private suspend fun scrollTo(cell: GridCell, metrics: DataGridMetrics) {
        if (!isRowInView(cell.row)) {
            val layout = rowsScroll.layoutInfo
            val height = layout.viewportEndOffset - layout.viewportStartOffset
            // Coming from above, the row stops at the bottom edge.
            val above = cell.row <= rowsScroll.firstVisibleItemIndex
            rowsScroll.scrollToItem(cell.row, if (above) 0 else -(height - metrics.rowHeight).coerceAtLeast(0))
        }
        columnsScroll.scrollTo(scrollForColumn(cell.column, metrics))
    }

    /** The scroll position nearest to the one of now that shows all of [column] next to the row numbers. */
    private fun scrollForColumn(column: Int, metrics: DataGridMetrics): Int {
        val now = columnsScroll.value
        val width = columnsScroll.viewportSize - metrics.numbersWidth
        if (width <= 0) return now
        val start = column * metrics.columnWidth
        return when {
            start < now || metrics.columnWidth > width -> start
            start + metrics.columnWidth > now + width -> start + metrics.columnWidth - width
            else -> now
        }
    }

    /** The columns to draw: the ones in view, one more on each side, and the one that is being edited. */
    fun drawnColumns(count: Int, metrics: DataGridMetrics): List<Int> {
        if (count == 0) return emptyList()
        val width = columnsScroll.viewportSize.takeIf { it > 0 } ?: (metrics.columnWidth * FIRST_COLUMNS)
        val first = (columnsScroll.value / metrics.columnWidth - 1).coerceIn(0, count - 1)
        val last = ((columnsScroll.value + width) / metrics.columnWidth + 1).coerceIn(first, count - 1)
        val edited = active?.column?.takeIf { it in 0 until count && it !in first..last }
        return ((first..last) + listOfNotNull(edited)).sorted()
    }

    private companion object {
        const val FOCUS_FRAMES = 8
        const val FIRST_COLUMNS = 8
    }
}

/** The sizes of a [DataGrid] in pixels. */
@Immutable
internal data class DataGridMetrics(val numbersWidth: Int, val columnWidth: Int, val rowHeight: Int)

/** Asks for the focus. `false` when the field is not laid out yet. */
private fun FocusRequester.takeFocus(): Boolean = runCatching { requestFocus(FocusDirection.Enter) }.getOrDefault(false)
