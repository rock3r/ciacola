package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** Sizes shared by [InspectorFieldGrid] cells. */
object InspectorFieldGridDefaults {
    /** Space between two columns. */
    val ColumnGap: Dp = 8.dp

    /** Space between two rows. */
    val RowGap: Dp = 4.dp

    /**
     * A field for a duration such as `28350 ms`: five digits and the unit, with Jewel's text field
     * padding (`InspectorFieldGridTest` and `InspectorNumberFieldNameAndScrubTest` measure it).
     */
    val TimeFieldWidth: Dp = 78.dp

    /** A field for a short decimal such as `-0.25`. */
    val DecimalFieldWidth: Dp = MIN_FIELD_WIDTH

    /** The label column of a cell with a word label, such as `Delay` or `Duration`. */
    val WordLabelWidth: Dp = 52.dp

    /** The label column of a cell with a short label, such as `x1` or `y2`. */
    val ShortLabelWidth: Dp = 16.dp

    /**
     * The width of one cell whose label column is [labelWidth] and whose field is [fieldWidth].
     * An [InspectorNumberField] with `leading = null` and `Modifier.width(cellWidth(...))` fills it
     * exactly, because the field puts [InspectorRowDefaults.Gap] between its label and its box.
     */
    fun cellWidth(labelWidth: Dp, fieldWidth: Dp): Dp = labelWidth + InspectorRowDefaults.Gap + fieldWidth
}

/**
 * How many columns an [InspectorFieldGrid] of [cellCount] cells uses in [availableWidth].
 *
 * Four or more cells use four columns when four cells fit side by side, otherwise two, so pairs
 * such as `x1 y1` / `x2 y2` stay together. The grid never uses three columns, so it never wraps
 * raggedly. Two or three cells use one row when they fit. When even two cells do not fit, the grid
 * uses one column.
 */
fun inspectorFieldGridColumns(
    availableWidth: Dp,
    cellCount: Int,
    cellWidth: Dp,
    gap: Dp = InspectorFieldGridDefaults.ColumnGap,
): Int {
    fun fits(columns: Int) = cellWidth * columns + gap * (columns - 1) <= availableWidth
    return when {
        cellCount <= 1 -> 1
        cellCount >= 4 -> when {
            fits(4) -> 4
            fits(2) -> 2
            else -> 1
        }
        fits(cellCount) -> cellCount
        else -> 1
    }
}

/**
 * A regular grid of small labelled fields, for values that belong together: a delay and a
 * duration, or a curve's four control points.
 *
 * Every column has the same width, and each cell keeps its field at the size of its content
 * ([cellWidth]), so labels and fields line up across rows. The column count follows the width; see
 * [inspectorFieldGridColumns]. The grid starts at [InspectorRowDefaults.LabelInset], so its first
 * label lines up with the labels of the rows around it.
 *
 * [cell] draws one cell, usually an [InspectorNumberField] with `leading = null` and
 * `Modifier.width(cellWidth)`. Its index is the cell's place in reading order.
 *
 * The cells are placed in the layout pass, so a width change does not recompose the grid (#236).
 */
@Composable
fun InspectorFieldGrid(
    cellCount: Int,
    cellWidth: Dp,
    modifier: Modifier = Modifier,
    tag: String = "ciacola-field-grid",
    cell: @Composable (index: Int) -> Unit,
) {
    StudioCompositionProbe.composed(StudioCompositionProbe.InspectorFieldGrid, tag)
    // The column count that the last layout pass chose. Only the test tag reads it, so the grid
    // recomposes when the count changes, not on every width change.
    val columns = remember { mutableIntStateOf(0) }
    val measurePolicy = remember(cellCount, cellWidth, columns) { InspectorFieldGridMeasurePolicy(cellCount, cellWidth, columns) }
    Layout(
        content = {
            // Cells in reading order, so the Tab order is the reading order.
            for (index in 0 until cellCount) {
                Row { cell(index) }
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .padding(start = InspectorRowDefaults.LabelInset)
            .testTag("$tag-${columns.intValue}-columns"),
        measurePolicy = measurePolicy,
    )
}

/**
 * Places the cells of an [InspectorFieldGrid] as rows of [inspectorFieldGridColumns] columns. It
 * measures and places them as a `Column` of `Row`s, both spaced by the grid gaps, with each cell in
 * a `Row` of the column width, would.
 */
private class InspectorFieldGridMeasurePolicy(
    private val cellCount: Int,
    private val cellWidth: Dp,
    private val columnsState: MutableIntState,
) : MeasurePolicy {
    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val gap = InspectorFieldGridDefaults.ColumnGap
        val maxWidth = constraints.maxWidth.toDp()
        val columns = inspectorFieldGridColumns(maxWidth, cellCount, cellWidth, gap)
        // Compare without a read, so this write does not schedule a second measure of the grid.
        if (Snapshot.withoutReadObservation { columnsState.intValue } != columns) columnsState.intValue = columns
        val columnWidth = if (columns <= 1) maxWidth else ((maxWidth - gap * (columns - 1)) / columns).coerceAtLeast(cellWidth)
        val columnWidthPx = columnWidth.roundToPx()
        val gapPx = gap.roundToPx()
        val rowGapPx = InspectorFieldGridDefaults.RowGap.roundToPx()
        val rowArrangement = Arrangement.spacedBy(gap)
        val columnArrangement = Arrangement.spacedBy(InspectorFieldGridDefaults.RowGap)

        val maxRowWidth = constraints.maxWidth
        val maxHeight = constraints.maxHeight
        val placeables = arrayOfNulls<Placeable>(measurables.size)
        val cellX = IntArray(measurables.size)
        val rowCount = (cellCount + columns - 1) / columns
        val rowHeights = IntArray(rowCount)
        val rowLayoutHeights = IntArray(rowCount)
        var gridWidth = 0
        var usedHeight = 0
        var lastRowGap = 0
        for (row in 0 until rowCount) {
            val first = row * columns
            val last = minOf(first + columns, cellCount)
            val remainingHeight = if (maxHeight == Constraints.Infinity) Constraints.Infinity else (maxHeight - usedHeight).coerceAtLeast(0)
            // One row: each cell gets the column width, or what is left of the row if that is less.
            val widths = IntArray(last - first)
            var usedWidth = 0
            var lastGap = 0
            var rowHeight = 0
            for (index in first until last) {
                val remainingWidth = (maxRowWidth - usedWidth).coerceAtLeast(0)
                val width = columnWidthPx.coerceIn(0, remainingWidth)
                val placeable = measurables[index].measure(Constraints(width, width, 0, remainingHeight))
                placeables[index] = placeable
                widths[index - first] = placeable.width
                lastGap = minOf(gapPx, (maxRowWidth - usedWidth - placeable.width).coerceAtLeast(0))
                usedWidth += placeable.width + lastGap
                rowHeight = maxOf(rowHeight, placeable.height)
            }
            usedWidth -= lastGap
            val positions = IntArray(widths.size)
            with(rowArrangement) { arrange(usedWidth, widths, LayoutDirection.Ltr, positions) }
            for (index in first until last) cellX[index] = positions[index - first]
            rowLayoutHeights[row] = rowHeight
            val rowPlacedHeight = rowHeight.coerceIn(0, remainingHeight)
            rowHeights[row] = rowPlacedHeight
            gridWidth = maxOf(gridWidth, usedWidth.coerceIn(0, maxRowWidth))
            lastRowGap = minOf(rowGapPx, (maxHeight - usedHeight - rowPlacedHeight).coerceAtLeast(0))
            usedHeight += rowPlacedHeight + lastRowGap
        }
        usedHeight -= lastRowGap
        val rowTops = IntArray(rowCount)
        with(columnArrangement) { arrange(usedHeight, rowHeights, rowTops) }

        val width = maxOf(constraints.minWidth, gridWidth)
        val height = maxOf(constraints.minHeight, usedHeight.coerceIn(0, maxHeight))
        return layout(width, height) {
            for (index in placeables.indices) {
                val placeable = placeables[index] ?: continue
                val row = index / columns
                val y = rowTops[row] + Alignment.CenterVertically.align(placeable.height, rowLayoutHeights[row])
                placeable.placeRelative(cellX[index], y)
            }
        }
    }
}
